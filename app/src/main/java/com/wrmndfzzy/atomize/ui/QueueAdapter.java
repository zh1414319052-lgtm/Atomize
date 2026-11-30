package com.wrmndfzzy.atomize.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.wrmndfzzy.atomize.R;
import com.wrmndfzzy.atomize.engine.CompressionSession;
import com.wrmndfzzy.atomize.engine.NativePngQuant;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.locale.AppLocaleHelper;
import com.wrmndfzzy.atomize.model.PngTaskItem;
import com.wrmndfzzy.atomize.storage.PngStorageManager;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sliding-window SQLite-backed RecyclerView adapter engineered for 100,000–200,000+ images:
 * - Retains at most 400 PngTaskItem objects in memory regardless of total queue count
 * - Loads 100-item pages asynchronously from SQLite on demand with stale-request guards
 * - Decodes thumbnails off the UI thread with LIFO discard + 4 MB byte-capped LruCache
 */
public class QueueAdapter extends RecyclerView.Adapter<QueueAdapter.Holder> {

    private static final String PAYLOAD_STATE_ONLY = "state_only";
    private static final int PAGE_SIZE = 100;
    private static final int WINDOW_CACHE_MAX_ITEMS = 400;
    private static final int THUMB_CACHE_MAX_BYTES = 4 * 1024 * 1024; // 4 MB
    private static final int THUMB_DECODE_PX = 96;

    public interface Callbacks {
        void onRemoveItem(PngTaskItem item);
        void onCompareItem(PngTaskItem item);
    }

    private final Context appContext;
    private final Callbacks callbacks;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<Integer, PngTaskItem> windowCache = new LruCache<>(WINDOW_CACHE_MAX_ITEMS);
    private final Set<Integer> loadingPages = new HashSet<>();
    private final LruCache<Long, Bitmap> thumbCache = new LruCache<Long, Bitmap>(THUMB_CACHE_MAX_BYTES) {
        @Override
        protected int sizeOf(Long key, Bitmap value) {
            return value == null ? 0 : Math.max(1, value.getAllocationByteCount());
        }
    };
    private final ExecutorService pageExecutor;
    private final ExecutorService thumbExecutor;

    private int totalCount = 0;
    private long dataGeneration = 0L;
    private boolean locked = false;
    private volatile boolean released = false;

    public QueueAdapter(Context context, Callbacks callbacks) {
        this.appContext = context.getApplicationContext();
        this.callbacks = callbacks;

        ThreadFactory pageFactory = r -> {
            Thread t = new Thread(r, "AtomizePageQuery");
            t.setDaemon(true);
            return t;
        };
        this.pageExecutor = Executors.newSingleThreadExecutor(pageFactory);

        ThreadFactory thumbFactory = r -> {
            Thread t = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                r.run();
            }, "AtomizeThumbDecode");
            t.setDaemon(true);
            return t;
        };
        LinkedBlockingDeque<Runnable> lifoQueue = new LinkedBlockingDeque<Runnable>(64) {
            @Override
            public boolean offer(Runnable r) {
                while (remainingCapacity() == 0) {
                    pollLast();
                }
                return offerFirst(r);
            }
        };
        this.thumbExecutor = new ThreadPoolExecutor(
                2,
                2,
                30L,
                TimeUnit.SECONDS,
                lifoQueue,
                thumbFactory,
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );
    }

    /**
     * Updates the virtualized count and invalidates cached pages so visible rows re-query SQLite.
     */
    public void updateVirtualList(int newTotalCount, boolean isLocked, boolean structureChanged) {
        int clamped = Math.max(0, newTotalCount);
        boolean countChanged = (this.totalCount != clamped);
        this.totalCount = clamped;
        this.locked = isLocked;
        if (structureChanged || countChanged) {
            this.dataGeneration++;
            windowCache.evictAll();
            loadingPages.clear();
            notifyDataSetChanged();
            if (clamped > 0) {
                requestPageLoad(0, dataGeneration);
            }
        }
    }

    /**
     * Reloads only the SQLite page(s) currently visible on screen during live compression so rows
     * update smoothly without touching the other 99,900 items.
     */
    public void refreshVisiblePages(int firstVisible, int lastVisible, boolean isLocked) {
        this.locked = isLocked;
        if (totalCount <= 0 || firstVisible < 0 || lastVisible < firstVisible || released) {
            return;
        }
        int startPage = Math.max(0, firstVisible / PAGE_SIZE);
        int endPage = Math.min((totalCount - 1) / PAGE_SIZE, lastVisible / PAGE_SIZE);
        final long gen = this.dataGeneration;
        for (int p = startPage; p <= endPage; p++) {
            final int pageIndex = p;
            final int offset = pageIndex * PAGE_SIZE;
            pageExecutor.execute(() -> {
                if (released || gen != dataGeneration) {
                    return;
                }
                List<PngTaskItem> rows = CompressionSession.getInstance().queryWindow(appContext, offset, PAGE_SIZE);
                mainHandler.post(() -> {
                    if (released || gen != dataGeneration) {
                        return;
                    }
                    for (int i = 0; i < rows.size(); i++) {
                        windowCache.put(offset + i, rows.get(i));
                    }
                    int rangeCount = Math.min(rows.size(), Math.max(0, totalCount - offset));
                    if (rangeCount > 0) {
                        notifyItemRangeChanged(offset, rangeCount, PAYLOAD_STATE_ONLY);
                    }
                });
            });
        }
    }

    public void setLocked(boolean isLocked) {
        if (this.locked != isLocked) {
            this.locked = isLocked;
            notifyItemRangeChanged(0, Math.min(totalCount, PAGE_SIZE), PAYLOAD_STATE_ONLY);
        }
    }

    public void clearCache() {
        dataGeneration++;
        windowCache.evictAll();
        loadingPages.clear();
        thumbCache.evictAll();
    }

    public void release() {
        released = true;
        pageExecutor.shutdownNow();
        thumbExecutor.shutdownNow();
        windowCache.evictAll();
        thumbCache.evictAll();
    }

    private void requestPageLoad(int pageIndex, long expectedGen) {
        if (released || pageIndex < 0 || totalCount <= 0) {
            return;
        }
        int offset = pageIndex * PAGE_SIZE;
        if (offset >= totalCount || !loadingPages.add(pageIndex)) {
            return;
        }
        pageExecutor.execute(() -> {
            if (released || expectedGen != dataGeneration) {
                return;
            }
            List<PngTaskItem> rows = CompressionSession.getInstance().queryWindow(appContext, offset, PAGE_SIZE);
            mainHandler.post(() -> {
                loadingPages.remove(pageIndex);
                if (released || expectedGen != dataGeneration) {
                    return;
                }
                for (int i = 0; i < rows.size(); i++) {
                    windowCache.put(offset + i, rows.get(i));
                }
                int count = Math.min(rows.size(), Math.max(0, totalCount - offset));
                if (count > 0) {
                    notifyItemRangeChanged(offset, count);
                }
            });
        });
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_png_queue, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_STATE_ONLY)) {
            PngTaskItem item = windowCache.get(position);
            if (item != null && holder.boundItemId == item.id) {
                bindStateAndActions(holder, item);
                return;
            }
        }
        onBindViewHolder(holder, position);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        PngTaskItem item = windowCache.get(position);
        if (item == null) {
            holder.boundItemId = -1L;
            holder.tvName.setText("#" + (position + 1));
            holder.tvStatus.setText(R.string.status_loading_page);
            holder.tvStatus.setTextColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.atom_text_muted));
            holder.ivThumb.setImageDrawable(null);
            holder.btnCompare.setVisibility(View.GONE);
            holder.btnRemove.setVisibility(View.GONE);
            requestPageLoad(position / PAGE_SIZE, dataGeneration);
            return;
        }

        // Prefetch next page quietly when scrolling near boundary
        int pageIdx = position / PAGE_SIZE;
        if ((position % PAGE_SIZE) >= (PAGE_SIZE - 20)) {
            int nextOffset = (pageIdx + 1) * PAGE_SIZE;
            if (nextOffset < totalCount && windowCache.get(nextOffset) == null) {
                requestPageLoad(pageIdx + 1, dataGeneration);
            }
        }

        holder.boundItemId = item.id;
        holder.tvName.setText(item.originalName);

        Bitmap cached = thumbCache.get(item.id);
        if (cached != null && !cached.isRecycled()) {
            holder.ivThumb.setImageBitmap(cached);
        } else {
            holder.ivThumb.setImageDrawable(null);
            if (!released) {
                final long targetId = item.id;
                final String cachedPath = item.cachedInputPath;
                final Uri sourceUri = item.sourceUri;
                thumbExecutor.execute(() -> {
                    if (released || holder.boundItemId != targetId) {
                        return;
                    }
                    Bitmap decoded = PngStorageManager.decodePreviewBitmap(
                            appContext,
                            cachedPath,
                            sourceUri,
                            THUMB_DECODE_PX,
                            THUMB_DECODE_PX
                    );
                    if (decoded != null) {
                        thumbCache.put(targetId, decoded);
                        mainHandler.post(() -> {
                            if (!released && holder.boundItemId == targetId && !decoded.isRecycled()) {
                                holder.ivThumb.setImageBitmap(decoded);
                            }
                        });
                    }
                });
            }
        }

        bindStateAndActions(holder, item);
    }

    private void bindStateAndActions(@NonNull Holder holder, @NonNull PngTaskItem item) {
        Context ctx = holder.itemView.getContext();
        Locale loc = AppLocaleHelper.getSystemResolvedLocale();

        String origStr = item.originalBytes > 0L
                ? PngFormatUtils.formatFileSize(item.originalBytes, loc)
                : null;

        switch (item.status) {
            case RUNNING:
                holder.tvStatus.setText(ctx.getString(R.string.status_running, item.progress));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_accent));
                break;
            case DONE:
                String compStr = PngFormatUtils.formatFileSize(item.compressedBytes, loc);
                double pct = PngFormatUtils.calculateSavingsPercent(item.originalBytes, item.compressedBytes);
                holder.tvStatus.setText(ctx.getString(R.string.status_done,
                        origStr != null ? origStr : "0 B", compStr, pct));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_success));
                break;
            case SKIPPED_LARGER:
                holder.tvStatus.setText(ctx.getString(R.string.status_skipped, origStr != null ? origStr : "0 B"));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_warning));
                break;
            case CANCELLED:
                holder.tvStatus.setText(ctx.getString(R.string.status_cancelled));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_text_muted));
                break;
            case FAILED:
                String detail = item.errorCode == NativePngQuant.ERR_QUALITY_TOO_LOW
                        ? ctx.getString(R.string.msg_quality_too_low, 0)
                        : (item.errorDetail != null ? item.errorDetail : String.valueOf(item.errorCode));
                holder.tvStatus.setText(ctx.getString(R.string.status_failed, detail));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_error));
                break;
            case PENDING:
            default:
                String pendingText = ctx.getString(R.string.status_pending);
                if (item.metadataLoaded && item.width > 0 && item.height > 0) {
                    String meta = ctx.getString(
                            R.string.selected_single_meta,
                            item.width,
                            item.height,
                            origStr != null ? origStr : "0 B",
                            pendingText
                    );
                    holder.tvStatus.setText(meta);
                } else if (origStr != null) {
                    String fmtBadge = item.sourceFormat != null && item.sourceFormat != PngFormatUtils.SourceFormat.UNKNOWN
                            ? item.sourceFormat.badge + " · "
                            : "";
                    holder.tvStatus.setText(fmtBadge + origStr + " · " + pendingText);
                } else {
                    String fmtBadge = item.sourceFormat != null && item.sourceFormat != PngFormatUtils.SourceFormat.UNKNOWN
                            ? item.sourceFormat.badge + " · "
                            : "";
                    holder.tvStatus.setText(fmtBadge + pendingText);
                }
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_text_secondary));
                break;
        }

        boolean canCompare = item.canCompare();
        holder.btnCompare.setVisibility(canCompare ? View.VISIBLE : View.GONE);
        holder.btnCompare.setOnClickListener(v -> callbacks.onCompareItem(item));

        holder.btnRemove.setVisibility(locked ? View.GONE : View.VISIBLE);
        holder.btnRemove.setOnClickListener(v -> callbacks.onRemoveItem(item));
    }

    @Override
    public int getItemCount() {
        return totalCount;
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView ivThumb;
        final TextView tvName;
        final TextView tvStatus;
        final ImageButton btnCompare;
        final ImageButton btnRemove;
        volatile long boundItemId = -1L;

        Holder(@NonNull View itemView) {
            super(itemView);
            ivThumb = itemView.findViewById(R.id.ivQueueThumb);
            tvName = itemView.findViewById(R.id.tvQueueName);
            tvStatus = itemView.findViewById(R.id.tvQueueStatus);
            btnCompare = itemView.findViewById(R.id.btnQueueCompare);
            btnRemove = itemView.findViewById(R.id.btnQueueRemove);

            Context ctx = itemView.getContext();
            int light = ContextCompat.getColor(ctx, R.color.atom_checker_light);
            int dark = ContextCompat.getColor(ctx, R.color.atom_checker_dark);
            int cellPx = Math.max(8, Math.round(6 * ctx.getResources().getDisplayMetrics().density));
            ivThumb.setBackground(new CheckerboardDrawable(cellPx, light, dark));
        }
    }
}
