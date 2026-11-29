package com.wrmndfzzy.atomize.engine;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import com.wrmndfzzy.atomize.model.PngTaskItem;
import com.wrmndfzzy.atomize.storage.HistoryStore;
import com.wrmndfzzy.atomize.storage.PngStorageManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-scoped compression coordinator supporting single & batch queues, target-size binary
 * search, transparent trimming, max-edge resize, multi-filter ultra PNG squeeze, WebP export,
 * palette telemetry, and offline history logging.
 */
public final class CompressionSession {

    public interface Listener {
        void onSessionChanged();
        void onBatchFinished(RunSummary summary);
    }

    public static final class RunSummary {
        public final int totalCount;
        public final int doneCount;
        public final int skippedCount;
        public final int failedCount;
        public final boolean cancelled;
        public final long totalOriginalBytes;
        public final long totalCompressedBytes;
        public final long totalDurationMs;
        public final boolean hasTargetUnreachable;
        @Nullable
        public final String lastLocationLabel;

        public RunSummary(
                int totalCount,
                int doneCount,
                int skippedCount,
                int failedCount,
                boolean cancelled,
                long totalOriginalBytes,
                long totalCompressedBytes,
                long totalDurationMs,
                boolean hasTargetUnreachable,
                @Nullable String lastLocationLabel
        ) {
            this.totalCount = totalCount;
            this.doneCount = doneCount;
            this.skippedCount = skippedCount;
            this.failedCount = failedCount;
            this.cancelled = cancelled;
            this.totalOriginalBytes = totalOriginalBytes;
            this.totalCompressedBytes = totalCompressedBytes;
            this.totalDurationMs = totalDurationMs;
            this.hasTargetUnreachable = hasTargetUnreachable;
            this.lastLocationLabel = lastLocationLabel;
        }
    }

    /** Ordered highest-quality -> smallest-size ladder for deterministic PNG target-size binary search */
    private static final int[][] PNG_TARGET_LADDER = new int[][]{
            {95, 256},
            {88, 256},
            {80, 256},
            {70, 192},
            {58, 128},
            {46, 96},
            {34, 64},
            {20, 32}
    };

    private static final CompressionSession INSTANCE = new CompressionSession();

    private final List<PngTaskItem> items = new ArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);

    private volatile int currentIndex = -1;
    private volatile int currentItemPercent = 0;
    @Nullable
    private volatile RunSummary lastSummary = null;

    private CompressionSession() {
    }

    public static CompressionSession getInstance() {
        return INSTANCE;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized List<PngTaskItem> getItemsSnapshot() {
        return Collections.unmodifiableList(new ArrayList<>(items));
    }

    public synchronized int getItemCount() {
        return items.size();
    }

    public synchronized void addItems(List<PngTaskItem> newItems) {
        if (newItems == null || newItems.isEmpty()) {
            return;
        }
        items.addAll(newItems);
        lastSummary = null;
        notifyChanged();
    }

    public synchronized void removeItem(long id) {
        if (running.get()) {
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id == id) {
                items.remove(i);
                break;
            }
        }
        if (items.isEmpty()) {
            lastSummary = null;
        }
        notifyChanged();
    }

    public synchronized void clear(Context context) {
        if (running.get()) {
            return;
        }
        items.clear();
        lastSummary = null;
        currentIndex = -1;
        currentItemPercent = 0;
        PngStorageManager.clearStagedCache(context);
        notifyChanged();
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isCancelRequested() {
        return cancelRequested.get();
    }

    public int getCurrentIndex() {
        return currentIndex;
    }

    public int getCurrentItemPercent() {
        return currentItemPercent;
    }

    @Nullable
    public RunSummary getLastSummary() {
        return lastSummary;
    }

    public void requestCancel() {
        if (running.get()) {
            cancelRequested.set(true);
            notifyChanged();
        }
    }

    public void startCompression(
            Context appContext,
            CompressionConfig config,
            @Nullable String singleOverrideFileName,
            @Nullable Uri customTreeUri
    ) {
        final Context ctx = appContext.getApplicationContext();
        final List<PngTaskItem> snapshot;
        synchronized (this) {
            if (items.isEmpty() || !running.compareAndSet(false, true)) {
                return;
            }
            for (PngTaskItem item : items) {
                item.resetForRun();
            }
            snapshot = new ArrayList<>(items);
            lastSummary = null;
            currentIndex = 0;
            currentItemPercent = 0;
            cancelRequested.set(false);
        }
        notifyChanged();

        executor.execute(() -> {
            int doneCount = 0;
            int skippedCount = 0;
            int failedCount = 0;
            long totalOrig = 0L;
            long totalComp = 0L;
            long batchStart = SystemClock.elapsedRealtime();
            boolean anyUnreachable = false;
            String lastLocation = null;

            File outDir = PngStorageManager.getWorkOutputDir(ctx);
            HistoryStore historyStore = HistoryStore.fromContext(ctx);

            for (int idx = 0; idx < snapshot.size(); idx++) {
                PngTaskItem item = snapshot.get(idx);
                if (cancelRequested.get()) {
                    item.status = PngTaskItem.Status.CANCELLED;
                    continue;
                }
                currentIndex = idx;
                currentItemPercent = 0;
                item.status = PngTaskItem.Status.RUNNING;
                item.progress = 0;
                item.outputFormat = config.outputFormat;
                notifyChanged();

                long itemStart = SystemClock.elapsedRealtime();
                File inFile = new File(item.cachedInputPath);
                File outCacheFile = new File(outDir, "out_" + item.id + config.outputFormat.extension);
                File tempPrepFile = new File(outDir, "prep_" + item.id + ".png");
                if (outCacheFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    outCacheFile.delete();
                }

                int statusCode;
                try {
                    if (config.outputFormat == CompressionConfig.OutputFormat.PNG) {
                        statusCode = runPngPipeline(item, inFile, tempPrepFile, outCacheFile, config);
                    } else {
                        PngPreProcessor.WebpEncodeResult webpRes = PngPreProcessor.encodeToWebp(
                                inFile,
                                item.sourceFormat,
                                item.originalBytes,
                                config,
                                outCacheFile,
                                percent -> {
                                    item.progress = percent;
                                    currentItemPercent = percent;
                                    notifyChanged();
                                    return !cancelRequested.get();
                                }
                        );
                        statusCode = webpRes.statusCode;
                        if (webpRes.width > 0 && webpRes.height > 0) {
                            item.outputWidth = webpRes.width;
                            item.outputHeight = webpRes.height;
                        }
                        item.trimmedNormalizedRect = webpRes.trimmedNormalizedRect;
                        item.quantizationQuality = webpRes.qualityUsed;
                        item.topSwatchColors = webpRes.topSwatches;
                        item.targetUnreachable = webpRes.targetUnreachable;
                    }
                } catch (IOException e) {
                    statusCode = NativePngQuant.ERR_DECODE_PNG;
                    item.errorDetail = e.getMessage();
                } finally {
                    if (tempPrepFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        tempPrepFile.delete();
                    }
                }

                item.durationMs = Math.max(1L, SystemClock.elapsedRealtime() - itemStart);

                if (statusCode == NativePngQuant.CANCELLED || cancelRequested.get()) {
                    //noinspection ResultOfMethodCallIgnored
                    outCacheFile.delete();
                    item.status = PngTaskItem.Status.CANCELLED;
                } else if (statusCode == NativePngQuant.SKIPPED_LARGER) {
                    //noinspection ResultOfMethodCallIgnored
                    outCacheFile.delete();
                    item.status = PngTaskItem.Status.SKIPPED_LARGER;
                    skippedCount++;
                } else if (statusCode == NativePngQuant.OK) {
                    String desiredName = (snapshot.size() == 1 && singleOverrideFileName != null && !singleOverrideFileName.trim().isEmpty())
                            ? singleOverrideFileName
                            : item.originalName;
                    try {
                        PngStorageManager.SavedResult saved = PngStorageManager.saveCompressedOutput(
                                ctx,
                                outCacheFile,
                                desiredName,
                                config.outputFormat,
                                customTreeUri
                        );
                        item.cachedOutputPath = outCacheFile.getAbsolutePath();
                        item.compressedBytes = outCacheFile.length();
                        item.savedUri = saved.uri;
                        item.savedDisplayName = saved.displayName;
                        item.savedLocationLabel = saved.locationLabel;
                        item.progress = 100;
                        item.status = PngTaskItem.Status.DONE;
                        doneCount++;
                        totalOrig += item.originalBytes;
                        totalComp += item.compressedBytes;
                        if (item.targetUnreachable) {
                            anyUnreachable = true;
                        }
                        lastLocation = saved.locationLabel;

                        historyStore.record(new HistoryStore.HistoryEntry(
                                System.currentTimeMillis(),
                                saved.displayName,
                                item.sourceFormat.badge,
                                config.outputFormat == CompressionConfig.OutputFormat.PNG ? "PNG" : "WebP",
                                item.originalBytes,
                                item.compressedBytes,
                                item.width,
                                item.height,
                                item.outputWidth,
                                item.outputHeight,
                                item.actualColorCount,
                                item.durationMs,
                                saved.uri != null ? saved.uri.toString() : null,
                                saved.locationLabel,
                                item.topSwatchColors
                        ));
                    } catch (IOException e) {
                        //noinspection ResultOfMethodCallIgnored
                        outCacheFile.delete();
                        item.status = PngTaskItem.Status.FAILED;
                        item.errorCode = NativePngQuant.ERR_IO_WRITE;
                        item.errorDetail = e.getMessage();
                        failedCount++;
                    }
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    outCacheFile.delete();
                    item.status = PngTaskItem.Status.FAILED;
                    item.errorCode = statusCode;
                    if (item.errorDetail == null) {
                        item.errorDetail = "native:" + statusCode;
                    }
                    failedCount++;
                }
                notifyChanged();
            }

            long totalDurationMs = Math.max(1L, SystemClock.elapsedRealtime() - batchStart);
            RunSummary summary = new RunSummary(
                    snapshot.size(),
                    doneCount,
                    skippedCount,
                    failedCount,
                    cancelRequested.get(),
                    totalOrig,
                    totalComp,
                    totalDurationMs,
                    anyUnreachable,
                    lastLocation
            );
            lastSummary = summary;
            running.set(false);
            currentIndex = -1;
            currentItemPercent = 0;

            mainHandler.post(() -> {
                for (Listener l : listeners) {
                    l.onSessionChanged();
                    l.onBatchFinished(summary);
                }
            });
        });
    }

    private int runPngPipeline(
            PngTaskItem item,
            File inFile,
            File tempPrepFile,
            File outCacheFile,
            CompressionConfig config
    ) throws IOException {
        PngPreProcessor.PreparedImage prepared = PngPreProcessor.prepareForPngQuant(
                inFile,
                item.sourceFormat,
                item.width,
                item.height,
                config,
                tempPrepFile
        );
        item.outputWidth = prepared.width;
        item.outputHeight = prepared.height;
        item.trimmedNormalizedRect = prepared.trimmedNormalizedRect;

        // If user explicitly requested format conversion / resize / trim, do not skip even if PNG is bigger than a JPEG
        boolean effectiveSkipIfLarger = config.skipIfLarger && !prepared.transformed && config.targetMaxBytes <= 0;
        long referenceSize = prepared.transformed ? 0L : item.originalBytes;

        if (config.targetMaxBytes <= 0) {
            CompressionConfig runCfg = config.withQuantParams(
                    config.minQuality,
                    config.maxQuality,
                    config.maxColors,
                    effectiveSkipIfLarger,
                    config.ultraCompress
            );
            NativePngQuant.QuantResult res = NativePngQuant.quantizeFile(
                    prepared.pngInputFile,
                    outCacheFile,
                    runCfg,
                    referenceSize,
                    percent -> {
                        item.progress = percent;
                        currentItemPercent = percent;
                        notifyChanged();
                        return !cancelRequested.get();
                    }
            );
            applyTelemetry(item, res.telemetry);
            return res.statusCode;
        }

        // Deterministic binary search over PNG_TARGET_LADDER (highest quality fitting <= targetMaxBytes)
        File bestFile = new File(outCacheFile.getParentFile(), outCacheFile.getName() + ".best");
        File trialFile = new File(outCacheFile.getParentFile(), outCacheFile.getName() + ".trial");
        if (bestFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            bestFile.delete();
        }
        if (trialFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            trialFile.delete();
        }

        int low = 0; // highest quality
        int high = PNG_TARGET_LADDER.length - 1; // smallest size
        int bestIdx = -1;
        NativePngQuant.QuantTelemetry bestTelemetry = null;
        int step = 0;

        try {
            while (low <= high) {
                if (cancelRequested.get()) {
                    return NativePngQuant.CANCELLED;
                }
                int mid = (low + high) / 2;
                int maxQ = PNG_TARGET_LADDER[mid][0];
                int colors = PNG_TARGET_LADDER[mid][1];
                boolean ultra = config.ultraCompress || (mid >= PNG_TARGET_LADDER.length - 2);
                CompressionConfig stepCfg = config.withQuantParams(0, maxQ, colors, false, ultra);

                final int basePct = Math.min(80, step * 22);
                NativePngQuant.QuantResult res = NativePngQuant.quantizeFile(
                        prepared.pngInputFile,
                        trialFile,
                        stepCfg,
                        0L,
                        p -> {
                            int overall = Math.min(96, basePct + (p * 20) / 100);
                            item.progress = overall;
                            currentItemPercent = overall;
                            notifyChanged();
                            return !cancelRequested.get();
                        }
                );
                step++;

                if (res.statusCode == NativePngQuant.CANCELLED || cancelRequested.get()) {
                    return NativePngQuant.CANCELLED;
                }
                if (res.statusCode != NativePngQuant.OK) {
                    return res.statusCode;
                }

                long sz = trialFile.length();
                if (sz <= config.targetMaxBytes) {
                    bestIdx = mid;
                    bestTelemetry = res.telemetry;
                    moveFile(trialFile, bestFile);
                    high = mid - 1; // Try even higher quality!
                } else {
                    low = mid + 1; // Need stronger compression
                }
            }

            if (bestIdx >= 0 && bestFile.isFile()) {
                moveFile(bestFile, outCacheFile);
                applyTelemetry(item, bestTelemetry);
                item.targetUnreachable = false;
                return NativePngQuant.OK;
            }

            // Even the most aggressive ladder tier exceeded targetMaxBytes: emit smallest achievable PNG & flag honestly
            CompressionConfig floorCfg = config.withQuantParams(0, 18, 32, false, true);
            NativePngQuant.QuantResult floorRes = NativePngQuant.quantizeFile(
                    prepared.pngInputFile,
                    outCacheFile,
                    floorCfg,
                    0L,
                    p -> !cancelRequested.get()
            );
            if (floorRes.statusCode != NativePngQuant.OK) {
                return floorRes.statusCode;
            }
            applyTelemetry(item, floorRes.telemetry);
            item.targetUnreachable = outCacheFile.length() > config.targetMaxBytes;
            return NativePngQuant.OK;
        } finally {
            if (bestFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                bestFile.delete();
            }
            if (trialFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                trialFile.delete();
            }
        }
    }

    private void applyTelemetry(PngTaskItem item, @Nullable NativePngQuant.QuantTelemetry telemetry) {
        if (telemetry != null) {
            item.actualColorCount = telemetry.actualColorCount;
            item.quantizationQuality = telemetry.quantizationQuality;
            item.topSwatchColors = telemetry.topSwatchColors;
        }
    }

    private static void moveFile(File src, File dst) throws IOException {
        if (dst.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
        }
        if (!src.renameTo(dst)) {
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
            //noinspection ResultOfMethodCallIgnored
            src.delete();
        }
    }

    private void notifyChanged() {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                l.onSessionChanged();
            }
        });
    }
}
