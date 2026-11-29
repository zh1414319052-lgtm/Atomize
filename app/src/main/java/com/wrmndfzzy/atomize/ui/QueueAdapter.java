package com.wrmndfzzy.atomize.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.wrmndfzzy.atomize.R;
import com.wrmndfzzy.atomize.engine.NativePngQuant;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.locale.AppLocaleHelper;
import com.wrmndfzzy.atomize.model.PngTaskItem;
import com.wrmndfzzy.atomize.storage.PngStorageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class QueueAdapter extends RecyclerView.Adapter<QueueAdapter.Holder> {

    public interface Callbacks {
        void onRemoveItem(PngTaskItem item);
        void onCompareItem(PngTaskItem item);
    }

    private final Callbacks callbacks;
    private final List<PngTaskItem> data = new ArrayList<>();
    private final LruCache<Long, Bitmap> thumbCache = new LruCache<>(32);
    private boolean locked = false;

    public QueueAdapter(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public void submit(List<PngTaskItem> items, boolean isRunning) {
        this.data.clear();
        if (items != null) {
            this.data.addAll(items);
        }
        this.locked = isRunning;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_png_queue, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        PngTaskItem item = data.get(position);
        Context ctx = holder.itemView.getContext();
        Locale loc = AppLocaleHelper.getSystemResolvedLocale();

        holder.tvName.setText(item.originalName);

        int light = ContextCompat.getColor(ctx, R.color.atom_checker_light);
        int dark = ContextCompat.getColor(ctx, R.color.atom_checker_dark);
        int cellPx = Math.max(8, Math.round(6 * ctx.getResources().getDisplayMetrics().density));
        holder.ivThumb.setBackground(new CheckerboardDrawable(cellPx, light, dark));

        Bitmap thumb = thumbCache.get(item.id);
        if (thumb == null || thumb.isRecycled()) {
            thumb = PngStorageManager.decodePreviewBitmap(item.cachedInputPath, 144, 144);
            if (thumb != null) {
                thumbCache.put(item.id, thumb);
            }
        }
        holder.ivThumb.setImageBitmap(thumb);

        String origStr = PngFormatUtils.formatFileSize(item.originalBytes, loc);
        switch (item.status) {
            case RUNNING:
                holder.tvStatus.setText(ctx.getString(R.string.status_running, item.progress));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_accent));
                break;
            case DONE:
                String compStr = PngFormatUtils.formatFileSize(item.compressedBytes, loc);
                double pct = PngFormatUtils.calculateSavingsPercent(item.originalBytes, item.compressedBytes);
                holder.tvStatus.setText(ctx.getString(R.string.status_done, origStr, compStr, pct));
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_success));
                break;
            case SKIPPED_LARGER:
                holder.tvStatus.setText(ctx.getString(R.string.status_skipped, origStr));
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
                String meta = ctx.getString(
                        R.string.selected_single_meta,
                        item.width,
                        item.height,
                        origStr,
                        ctx.getString(R.string.status_pending)
                );
                holder.tvStatus.setText(meta);
                holder.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.atom_text_secondary));
                break;
        }

        boolean canCompare = item.status == PngTaskItem.Status.DONE && item.cachedOutputPath != null;
        holder.btnCompare.setVisibility(canCompare ? View.VISIBLE : View.GONE);
        holder.btnCompare.setOnClickListener(v -> callbacks.onCompareItem(item));

        holder.btnRemove.setVisibility(locked ? View.GONE : View.VISIBLE);
        holder.btnRemove.setOnClickListener(v -> callbacks.onRemoveItem(item));
    }

    @Override
    public int getItemCount() {
        return data.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView ivThumb;
        final TextView tvName;
        final TextView tvStatus;
        final ImageButton btnCompare;
        final ImageButton btnRemove;

        Holder(@NonNull View itemView) {
            super(itemView);
            ivThumb = itemView.findViewById(R.id.ivQueueThumb);
            tvName = itemView.findViewById(R.id.tvQueueName);
            tvStatus = itemView.findViewById(R.id.tvQueueStatus);
            btnCompare = itemView.findViewById(R.id.btnQueueCompare);
            btnRemove = itemView.findViewById(R.id.btnQueueRemove);
        }
    }
}
