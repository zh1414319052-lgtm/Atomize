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
import com.wrmndfzzy.atomize.storage.QueueDatabase;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Industrial-grade coordinator supporting single images through 100,000–200,000+ image batches:
 * - SQLite WAL persistent queue (O(1) RAM regardless of batch size)
 * - Foreground keep-alive service + wake lock + crash/reboot resume
 * - Bounded 2–3 worker concurrent compression with per-worker reusable temp files
 * - Automatic 1,000-file subfolder bucketing for large batches (>1,000 items)
 * - Per-item OOM/exception isolation and throttled UI progress updates
 */
public final class CompressionSession {

    public static final int MAX_QUEUE_ITEMS = 200_000;
    private static final int CACHE_RETAIN_THRESHOLD = 30;
    private static final int IMPORT_CHUNK_SIZE = 500;
    private static final int CLAIM_BATCH_SIZE = 24;
    private static final int DB_FLUSH_BATCH = 16;
    private static final int HISTORY_FLUSH_BATCH = 50;
    private static final long PROGRESS_THROTTLE_MS = 120L;

    public interface Listener {
        void onSessionChanged();
        default void onProgressUpdated() {
            onSessionChanged();
        }
        default void onImportFinished(ImportSummary summary) {
        }
        void onBatchFinished(RunSummary summary);
    }

    public static final class ImportSummary {
        public final int addedCount;
        public final int skippedUnsupported;
        public final int skippedDuplicate;
        public final boolean hitLimit;
        public final boolean cancelled;
        public final boolean fromFolder;

        public ImportSummary(
                int addedCount,
                int skippedUnsupported,
                int skippedDuplicate,
                boolean hitLimit,
                boolean cancelled,
                boolean fromFolder
        ) {
            this.addedCount = addedCount;
            this.skippedUnsupported = skippedUnsupported;
            this.skippedDuplicate = skippedDuplicate;
            this.hitLimit = hitLimit;
            this.cancelled = cancelled;
            this.fromFolder = fromFolder;
        }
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

    private static final PngTaskItem POISON_PILL = PngTaskItem.createLazy(
            -1L, Uri.EMPTY, "", PngFormatUtils.SourceFormat.UNKNOWN, 0L);

    private static final CompressionSession INSTANCE = new CompressionSession();

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService coordinatorExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService importExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private final AtomicBoolean importing = new AtomicBoolean(false);
    private final AtomicBoolean importCancelRequested = new AtomicBoolean(false);
    private final AtomicBoolean progressPostPending = new AtomicBoolean(false);

    private volatile QueueDatabase.QueueStats cachedStats = new QueueDatabase.QueueStats(
            0, 0L, 0, 0, 0, 0, 0, 0, 0L, 0L, false, null);
    @Nullable
    private volatile PngTaskItem cachedSingleItem = null;
    @Nullable
    private volatile PngTaskItem cachedFirstDoneItem = null;
    @Nullable
    private volatile PngTaskItem cachedFirstFailedItem = null;
    @Nullable
    private volatile QueueDatabase.SavedBatchMeta savedBatchMeta = null;

    private volatile long queueVersion = 0L;
    private volatile int liveProcessedCount = 0;
    private volatile int liveTotalCount = 0;
    private volatile int liveSingleItemPercent = 0;
    private volatile int liveWorkerCount = 1;
    private volatile String liveCurrentName = "";
    private volatile long lastProgressDispatchMs = 0L;

    private volatile boolean importScanningFolder = false;
    private volatile int importProcessedCount = 0;
    private volatile int importTotalCount = 0;

    @Nullable
    private volatile RunSummary lastSummary = null;

    private CompressionSession() {
    }

    public static CompressionSession getInstance() {
        return INSTANCE;
    }

    public static int computeWorkerCount(int itemCount, int availableCpus, long maxHeapBytes) {
        return PngFormatUtils.computeBatchWorkerCount(itemCount, availableCpus, maxHeapBytes);
    }

    /**
     * Loads any persisted queue from SQLite on cold start and recovers interrupted RUNNING items
     * so 100,000-image batches can cleanly resume after process death or device reboot.
     */
    public void ensureInitialized(Context appContext) {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        final Context ctx = appContext.getApplicationContext();
        importExecutor.execute(() -> {
            QueueDatabase db = QueueDatabase.getInstance(ctx);
            int recovered = db.resetInterruptedToPending();
            QueueDatabase.SavedBatchMeta meta = db.loadBatchMeta();
            if (meta != null && meta.wasRunning) {
                db.saveBatchMeta(false, meta.configJson, meta.customTreeUri,
                        meta.singleOverrideName, meta.batchFolderStamp, meta.elapsedMs);
                meta = db.loadBatchMeta();
            }
            savedBatchMeta = meta;
            refreshCachedStateFromDb(db);
            if (cachedStats.doneCount > 0 && cachedStats.totalCount > 0 && (recovered > 0 || cachedStats.hasResumableWork())) {
                lastSummary = new RunSummary(
                        cachedStats.totalCount,
                        cachedStats.doneCount,
                        cachedStats.skippedCount,
                        cachedStats.failedCount,
                        true,
                        cachedStats.doneOriginalBytes,
                        cachedStats.doneCompressedBytes,
                        meta != null ? Math.max(1L, meta.elapsedMs) : 1L,
                        cachedStats.anyTargetUnreachable,
                        cachedStats.lastLocationLabel
                );
            }
            queueVersion++;
            notifyChanged();
        });
    }

    private void refreshCachedStateFromDb(QueueDatabase db) {
        QueueDatabase.QueueStats stats = db.queryStats();
        cachedStats = stats;
        if (stats.totalCount == 1) {
            cachedSingleItem = db.queryItemAtOffset(0);
        } else {
            cachedSingleItem = null;
        }
        cachedFirstDoneItem = stats.doneCount > 0 ? db.queryFirstByStatus(PngTaskItem.Status.DONE) : null;
        cachedFirstFailedItem = stats.failedCount > 0 ? db.queryFirstByStatus(PngTaskItem.Status.FAILED) : null;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public QueueDatabase.QueueStats getStats() {
        return cachedStats;
    }

    public int getItemCount() {
        return cachedStats.totalCount;
    }

    public long getTotalOriginalBytes() {
        return cachedStats.totalOriginalBytes;
    }

    public long getQueueVersion() {
        return queueVersion;
    }

    public boolean hasResumableWork() {
        return !running.get() && !importing.get() && cachedStats.hasResumableWork();
    }

    public int getRemainingCount() {
        return cachedStats.getRemainingCount();
    }

    @Nullable
    public PngTaskItem getSingleItem() {
        return cachedSingleItem;
    }

    @Nullable
    public PngTaskItem getFirstDoneItem() {
        return cachedFirstDoneItem;
    }

    @Nullable
    public PngTaskItem getFirstFailedItem() {
        return cachedFirstFailedItem;
    }

    public List<PngTaskItem> queryWindow(Context context, int offset, int limit) {
        return QueueDatabase.getInstance(context).queryWindow(offset, limit);
    }

    public List<PngTaskItem> queryDoneItems(Context context, int limit) {
        return QueueDatabase.getInstance(context).queryDoneItems(limit);
    }

    public void removeItem(Context context, long id) {
        if (running.get() || importing.get()) {
            return;
        }
        final Context ctx = context.getApplicationContext();
        importExecutor.execute(() -> {
            QueueDatabase db = QueueDatabase.getInstance(ctx);
            db.deleteItemById(id);
            refreshCachedStateFromDb(db);
            if (cachedStats.totalCount == 0) {
                lastSummary = null;
                savedBatchMeta = null;
            }
            queueVersion++;
            notifyChanged();
        });
    }

    public void clear(Context context) {
        if (running.get() || importing.get()) {
            return;
        }
        final Context ctx = context.getApplicationContext();
        cachedStats = new QueueDatabase.QueueStats(0, 0L, 0, 0, 0, 0, 0, 0, 0L, 0L, false, null);
        cachedSingleItem = null;
        cachedFirstDoneItem = null;
        cachedFirstFailedItem = null;
        savedBatchMeta = null;
        lastSummary = null;
        liveProcessedCount = 0;
        liveTotalCount = 0;
        liveSingleItemPercent = 0;
        liveCurrentName = "";
        queueVersion++;
        notifyChanged();

        importExecutor.execute(() -> {
            QueueDatabase.getInstance(ctx).clearAll();
            PngStorageManager.clearStagedCache(ctx);
            queueVersion++;
            notifyChanged();
        });
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isCancelRequested() {
        return cancelRequested.get();
    }

    public boolean isImporting() {
        return importing.get();
    }

    public boolean isImportCancelRequested() {
        return importCancelRequested.get();
    }

    public boolean isImportScanningFolder() {
        return importScanningFolder;
    }

    public int getImportProcessedCount() {
        return importProcessedCount;
    }

    public int getImportTotalCount() {
        return importTotalCount;
    }

    public boolean isBusy() {
        return running.get() || importing.get();
    }

    public int getLiveProcessedCount() {
        return liveProcessedCount;
    }

    public int getLiveTotalCount() {
        return liveTotalCount;
    }

    public int getLiveSingleItemPercent() {
        return liveSingleItemPercent;
    }

    public int getLiveWorkerCount() {
        return liveWorkerCount;
    }

    public String getLiveCurrentName() {
        return liveCurrentName;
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

    public void requestCancelImport() {
        if (importing.get()) {
            importCancelRequested.set(true);
            notifyChanged();
        }
    }

    /**
     * Streams user-selected URIs into SQLite in chunks with zero full-file cache copy.
     */
    public void startImportUris(Context appContext, List<Uri> uris) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        if (running.get() || !importing.compareAndSet(false, true)) {
            return;
        }
        final Context ctx = appContext.getApplicationContext();
        final List<Uri> uriSnapshot = new ArrayList<>(uris);
        importCancelRequested.set(false);
        importScanningFolder = false;
        importProcessedCount = 0;
        importTotalCount = uriSnapshot.size();
        notifyChanged();

        importExecutor.execute(() -> {
            QueueDatabase db = QueueDatabase.getInstance(ctx);
            int totalAdded = 0;
            int totalRejected = 0;
            int totalDupes = 0;
            boolean hitLimit = false;
            boolean cancelled = false;

            try {
                List<PngTaskItem> chunk = new ArrayList<>(IMPORT_CHUNK_SIZE);
                long lastUiUpdate = 0L;

                for (int i = 0; i < uriSnapshot.size(); i++) {
                    if (importCancelRequested.get()) {
                        cancelled = true;
                        break;
                    }
                    Uri uri = uriSnapshot.get(i);
                    PngTaskItem item = PngStorageManager.inspectInputUriLightweight(ctx, uri);
                    if (item != null) {
                        chunk.add(item);
                    } else {
                        totalRejected++;
                    }
                    importProcessedCount = i + 1;

                    if (chunk.size() >= IMPORT_CHUNK_SIZE) {
                        QueueDatabase.InsertBatchResult res = db.insertBatchIgnoreDuplicates(chunk, MAX_QUEUE_ITEMS);
                        totalAdded += res.addedCount;
                        totalDupes += res.duplicateCount;
                        if (res.hitLimit) hitLimit = true;
                        chunk.clear();

                        long now = SystemClock.elapsedRealtime();
                        if (now - lastUiUpdate >= 200L) {
                            lastUiUpdate = now;
                            cachedStats = db.queryStats();
                            queueVersion++;
                            notifyChanged();
                        }
                    } else {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastUiUpdate >= 180L) {
                            lastUiUpdate = now;
                            notifyProgressThrottled();
                        }
                    }

                    if (hitLimit) {
                        break;
                    }
                }

                if (!chunk.isEmpty()) {
                    QueueDatabase.InsertBatchResult res = db.insertBatchIgnoreDuplicates(chunk, MAX_QUEUE_ITEMS);
                    totalAdded += res.addedCount;
                    totalDupes += res.duplicateCount;
                    if (res.hitLimit) hitLimit = true;
                    chunk.clear();
                }

                refreshCachedStateFromDb(db);
                enrichIfSingleItemQueue(ctx, db);
                if (totalAdded > 0) {
                    lastSummary = null;
                    queueVersion++;
                }
            } finally {
                importing.set(false);
                importScanningFolder = false;
                final ImportSummary summary = new ImportSummary(
                        totalAdded,
                        totalRejected,
                        totalDupes,
                        hitLimit,
                        cancelled,
                        false
                );
                mainHandler.post(() -> {
                    for (Listener l : listeners) {
                        l.onSessionChanged();
                        l.onImportFinished(summary);
                    }
                });
            }
        });
    }

    /**
     * Scans an entire SAF directory tree up to MAX_QUEUE_ITEMS (200,000) and persists items
     * directly into SQLite in 500-item transactions so RAM remains flat even at 100,000+ files.
     */
    public void startImportFolder(Context appContext, Uri treeUri) {
        if (treeUri == null) {
            return;
        }
        if (running.get() || !importing.compareAndSet(false, true)) {
            return;
        }
        final Context ctx = appContext.getApplicationContext();
        importCancelRequested.set(false);
        importScanningFolder = true;
        importProcessedCount = 0;
        importTotalCount = -1;
        notifyChanged();

        importExecutor.execute(() -> {
            QueueDatabase db = QueueDatabase.getInstance(ctx);
            final int[] counters = new int[]{0, 0}; // [added, dupes]
            final boolean[] hitLimitFlag = new boolean[]{false};
            boolean cancelled = false;

            try {
                int currentTotal = db.queryStats().totalCount;
                int remaining = Math.max(0, MAX_QUEUE_ITEMS - currentTotal);
                if (remaining <= 0) {
                    hitLimitFlag[0] = true;
                } else {
                    final long[] lastUiUpdate = new long[]{0L};
                    PngStorageManager.FolderScanResult scanRes = PngStorageManager.scanFolderImageItems(
                            ctx,
                            treeUri,
                            remaining,
                            importCancelRequested,
                            (chunk, totalScanned) -> {
                                QueueDatabase.InsertBatchResult res = db.insertBatchIgnoreDuplicates(chunk, MAX_QUEUE_ITEMS);
                                counters[0] += res.addedCount;
                                counters[1] += res.duplicateCount;
                                if (res.hitLimit) {
                                    hitLimitFlag[0] = true;
                                }
                                importProcessedCount = totalScanned;
                                long now = SystemClock.elapsedRealtime();
                                if (now - lastUiUpdate[0] >= 250L) {
                                    lastUiUpdate[0] = now;
                                    cachedStats = db.queryStats();
                                    queueVersion++;
                                    notifyChanged();
                                }
                            }
                    );
                    if (scanRes.hitLimit) {
                        hitLimitFlag[0] = true;
                    }
                    cancelled = scanRes.cancelled;
                }

                refreshCachedStateFromDb(db);
                enrichIfSingleItemQueue(ctx, db);
                if (counters[0] > 0) {
                    lastSummary = null;
                    queueVersion++;
                }
            } finally {
                importing.set(false);
                importScanningFolder = false;
                final ImportSummary summary = new ImportSummary(
                        counters[0],
                        0,
                        counters[1],
                        hitLimitFlag[0],
                        cancelled,
                        true
                );
                mainHandler.post(() -> {
                    for (Listener l : listeners) {
                        l.onSessionChanged();
                        l.onImportFinished(summary);
                    }
                });
            }
        });
    }

    private void enrichIfSingleItemQueue(Context ctx, QueueDatabase db) {
        PngTaskItem only = cachedSingleItem;
        if (only != null && !only.metadataLoaded) {
            if (PngStorageManager.enrichSingleItemMetadata(ctx, only)) {
                db.updateSingleItemMetadata(only);
                refreshCachedStateFromDb(db);
            }
        }
    }

    public void startCompression(
            Context appContext,
            CompressionConfig config,
            @Nullable String singleOverrideFileName,
            @Nullable Uri customTreeUri
    ) {
        startCompression(appContext, config, singleOverrideFileName, customTreeUri, false);
    }

    /**
     * Runs compression either fresh from the start or resuming only unfinished items from SQLite,
     * backed by a ForegroundService + 2-3 bounded worker threads + subfolder bucketing (>1,000).
     */
    public void startCompression(
            Context appContext,
            CompressionConfig config,
            @Nullable String singleOverrideFileName,
            @Nullable Uri customTreeUri,
            boolean resumeUnfinished
    ) {
        final Context ctx = appContext.getApplicationContext();
        if (importing.get() || cachedStats.totalCount == 0 || !running.compareAndSet(false, true)) {
            return;
        }
        cancelRequested.set(false);
        lastSummary = null;
        liveSingleItemPercent = 0;
        liveCurrentName = "";
        notifyChanged();

        coordinatorExecutor.execute(() -> {
            QueueDatabase db = QueueDatabase.getInstance(ctx);
            long batchWallStart = SystemClock.elapsedRealtime();

            QueueDatabase.SavedBatchMeta prevMeta = db.loadBatchMeta();
            String batchStamp;
            long priorElapsedMs = 0L;

            if (resumeUnfinished) {
                db.resetInterruptedToPending();
                batchStamp = (prevMeta != null && prevMeta.batchFolderStamp != null && !prevMeta.batchFolderStamp.isEmpty())
                        ? prevMeta.batchFolderStamp
                        : ("Batch_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(new Date()));
                priorElapsedMs = prevMeta != null ? prevMeta.elapsedMs : 0L;
            } else {
                db.resetAllForFreshRun();
                batchStamp = "Batch_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(new Date());
            }

            QueueDatabase.QueueStats initialStats = db.queryStats();
            final int totalItems = initialStats.totalCount;
            final int remainingToProcess = initialStats.pendingCount;
            final boolean retainCaches = totalItems <= CACHE_RETAIN_THRESHOLD;
            final boolean useBuckets = totalItems > PngStorageManager.SUBFOLDER_BUCKET_THRESHOLD;
            final int workerCount = computeWorkerCount(
                    remainingToProcess,
                    Runtime.getRuntime().availableProcessors(),
                    Runtime.getRuntime().maxMemory()
            );

            liveWorkerCount = workerCount;
            liveTotalCount = totalItems;
            liveProcessedCount = initialStats.getCompletedOrTerminalCount();

            db.saveBatchMeta(
                    true,
                    config.toJsonString(),
                    customTreeUri != null ? customTreeUri.toString() : null,
                    singleOverrideFileName,
                    batchStamp,
                    priorElapsedMs
            );
            savedBatchMeta = db.loadBatchMeta();
            refreshCachedStateFromDb(db);
            queueVersion++;
            notifyChanged();

            if (totalItems >= 2) {
                CompressionForegroundService.startForBatch(ctx, liveProcessedCount, totalItems);
            }

            final AtomicInteger doneCounter = new AtomicInteger(initialStats.doneCount);
            final AtomicInteger skippedCounter = new AtomicInteger(initialStats.skippedCount);
            final AtomicInteger failedCounter = new AtomicInteger(initialStats.failedCount);
            final AtomicLong doneOrigBytes = new AtomicLong(initialStats.doneOriginalBytes);
            final AtomicLong doneCompBytes = new AtomicLong(initialStats.doneCompressedBytes);
            final AtomicBoolean anyUnreachable = new AtomicBoolean(initialStats.anyTargetUnreachable);
            final AtomicInteger swatchKeepBudget = new AtomicInteger(retainCaches ? totalItems : 10);

            final Object flushLock = new Object();
            final List<PngTaskItem> pendingDbUpdates = new ArrayList<>(DB_FLUSH_BATCH * 2);
            final List<HistoryStore.HistoryEntry> pendingHistory = new ArrayList<>(HISTORY_FLUSH_BATCH * 2);
            final HistoryStore historyStore = HistoryStore.fromContext(ctx);
            final File inDir = PngStorageManager.getWorkInputDir(ctx);
            final File outDir = PngStorageManager.getWorkOutputDir(ctx);
            final long[] lastDbFlushMs = new long[]{SystemClock.elapsedRealtime()};
            final long[] lastMetaCheckpointMs = new long[]{SystemClock.elapsedRealtime()};
            final String configJsonSnapshot = config.toJsonString();
            final String customTreeStr = customTreeUri != null ? customTreeUri.toString() : null;
            final long basePriorElapsedMs = priorElapsedMs;

            PngStorageManager.BatchSaveSession saveSession = null;
            String saveInitError = null;
            try {
                saveSession = PngStorageManager.openBatchSaveSession(
                        ctx,
                        customTreeUri,
                        useBuckets,
                        batchStamp,
                        initialStats.doneCount
                );
            } catch (IOException e) {
                saveInitError = e.getMessage();
            }

            final PngStorageManager.BatchSaveSession activeSaveSession = saveSession;
            final String activeSaveInitError = saveInitError;
            final ArrayBlockingQueue<PngTaskItem> workQueue = new ArrayBlockingQueue<>(32);
            final ExecutorService workers = Executors.newFixedThreadPool(workerCount);
            final CountDownLatch workersDone = new CountDownLatch(workerCount);

            for (int w = 0; w < workerCount; w++) {
                final int workerId = w;
                workers.execute(() -> {
                    try {
                        while (true) {
                            PngTaskItem item = workQueue.take();
                            if (item == POISON_PILL) {
                                break;
                            }
                            if (cancelRequested.get()) {
                                item.status = PngTaskItem.Status.CANCELLED;
                                enqueueResultFlush(db, historyStore, flushLock, pendingDbUpdates, pendingHistory,
                                        item, null, lastDbFlushMs);
                                continue;
                            }

                            liveCurrentName = item.originalName;
                            if (totalItems == 1) {
                                liveSingleItemPercent = 0;
                            }
                            notifyProgressThrottled();

                            if (activeSaveSession == null) {
                                item.status = PngTaskItem.Status.FAILED;
                                item.errorCode = NativePngQuant.ERR_IO_WRITE;
                                item.errorDetail = activeSaveInitError != null ? activeSaveInitError : "Output directory unavailable";
                                failedCounter.incrementAndGet();
                                liveProcessedCount = doneCounter.get() + skippedCounter.get() + failedCounter.get();
                                enqueueResultFlush(db, historyStore, flushLock, pendingDbUpdates, pendingHistory,
                                        item, null, lastDbFlushMs);
                                continue;
                            }

                            HistoryStore.HistoryEntry histEntry = processOneItem(
                                    ctx,
                                    item,
                                    workerId,
                                    totalItems,
                                    retainCaches,
                                    config,
                                    singleOverrideFileName,
                                    inDir,
                                    outDir,
                                    activeSaveSession,
                                    swatchKeepBudget,
                                    doneCounter,
                                    skippedCounter,
                                    failedCounter,
                                    doneOrigBytes,
                                    doneCompBytes,
                                    anyUnreachable
                            );

                            int completedNow = doneCounter.get() + skippedCounter.get() + failedCounter.get();
                            liveProcessedCount = completedNow;
                            enqueueResultFlush(db, historyStore, flushLock, pendingDbUpdates, pendingHistory,
                                    item, histEntry, lastDbFlushMs);
                            long nowCheckpoint = SystemClock.elapsedRealtime();
                            if (nowCheckpoint - lastMetaCheckpointMs[0] >= 3000L) {
                                synchronized (flushLock) {
                                    if (nowCheckpoint - lastMetaCheckpointMs[0] >= 3000L) {
                                        lastMetaCheckpointMs[0] = nowCheckpoint;
                                        db.saveBatchMeta(
                                                true,
                                                configJsonSnapshot,
                                                customTreeStr,
                                                singleOverrideFileName,
                                                batchStamp,
                                                basePriorElapsedMs + Math.max(1L, nowCheckpoint - batchWallStart)
                                        );
                                    }
                                }
                            }
                            notifyProgressThrottled();

                            if (totalItems >= 2) {
                                long savedNow = Math.max(0L, doneOrigBytes.get() - doneCompBytes.get());
                                CompressionForegroundService.updateProgressThrottled(
                                        ctx, completedNow, totalItems, failedCounter.get(),
                                        savedNow, cancelRequested.get(), false
                                );
                            }
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    } finally {
                        if (!retainCaches) {
                            deleteFileQuietly(new File(inDir, "active_in_w" + workerId + ".tmp").getAbsolutePath());
                            deleteFileQuietly(new File(outDir, "active_out_w" + workerId + config.outputFormat.extension).getAbsolutePath());
                            deleteFileQuietly(new File(outDir, "active_prep_w" + workerId + ".png").getAbsolutePath());
                        }
                        workersDone.countDown();
                    }
                });
            }

            try {
                long lastClaimedId = 0L;
                while (!cancelRequested.get()) {
                    List<PngTaskItem> batch = db.queryPendingBatchAfterId(lastClaimedId, CLAIM_BATCH_SIZE);
                    if (batch.isEmpty()) {
                        break;
                    }
                    for (PngTaskItem it : batch) {
                        lastClaimedId = it.id;
                        if (cancelRequested.get()) {
                            break;
                        }
                        workQueue.put(it);
                    }
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                for (int w = 0; w < workerCount; w++) {
                    try {
                        workQueue.put(POISON_PILL);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                try {
                    workersDone.await();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                workers.shutdownNow();
                try {
                    workers.awaitTermination(3L, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }

                synchronized (flushLock) {
                    if (!pendingDbUpdates.isEmpty()) {
                        db.updateItemResultsBatch(pendingDbUpdates);
                        pendingDbUpdates.clear();
                    }
                    if (!pendingHistory.isEmpty()) {
                        historyStore.recordBatch(pendingHistory);
                        pendingHistory.clear();
                    }
                }

                if (cancelRequested.get()) {
                    db.markRemainingPendingCancelled();
                }
                if (activeSaveSession != null) {
                    activeSaveSession.close();
                }
                CompressionForegroundService.stopServiceSafe(ctx);
            }

            long totalDurationMs = priorElapsedMs + Math.max(1L, SystemClock.elapsedRealtime() - batchWallStart);
            db.saveBatchMeta(
                    false,
                    config.toJsonString(),
                    customTreeUri != null ? customTreeUri.toString() : null,
                    singleOverrideFileName,
                    batchStamp,
                    totalDurationMs
            );
            savedBatchMeta = db.loadBatchMeta();
            refreshCachedStateFromDb(db);

            QueueDatabase.QueueStats finalStats = cachedStats;
            RunSummary summary = new RunSummary(
                    finalStats.totalCount,
                    finalStats.doneCount,
                    finalStats.skippedCount,
                    finalStats.failedCount,
                    cancelRequested.get(),
                    finalStats.doneOriginalBytes,
                    finalStats.doneCompressedBytes,
                    totalDurationMs,
                    finalStats.anyTargetUnreachable,
                    finalStats.lastLocationLabel
            );
            lastSummary = summary;
            running.set(false);
            liveSingleItemPercent = 0;
            liveCurrentName = "";
            queueVersion++;

            mainHandler.post(() -> {
                for (Listener l : listeners) {
                    l.onSessionChanged();
                    l.onBatchFinished(summary);
                }
            });
        });
    }

    @Nullable
    private HistoryStore.HistoryEntry processOneItem(
            Context ctx,
            PngTaskItem item,
            int workerId,
            int totalItems,
            boolean retainCaches,
            CompressionConfig config,
            @Nullable String singleOverrideFileName,
            File inDir,
            File outDir,
            PngStorageManager.BatchSaveSession saveSession,
            AtomicInteger swatchKeepBudget,
            AtomicInteger doneCounter,
            AtomicInteger skippedCounter,
            AtomicInteger failedCounter,
            AtomicLong doneOrigBytes,
            AtomicLong doneCompBytes,
            AtomicBoolean anyUnreachable
    ) {
        long itemStart = SystemClock.elapsedRealtime();
        item.status = PngTaskItem.Status.RUNNING;
        item.progress = 0;
        item.outputFormat = config.outputFormat;

        File tempInputFile = retainCaches
                ? new File(inDir, "in_" + item.id + ".tmp")
                : new File(inDir, "active_in_w" + workerId + ".tmp");
        File outCacheFile = retainCaches
                ? new File(outDir, "out_" + item.id + config.outputFormat.extension)
                : new File(outDir, "active_out_w" + workerId + config.outputFormat.extension);
        File tempPrepFile = retainCaches
                ? new File(outDir, "prep_" + item.id + ".png")
                : new File(outDir, "active_prep_w" + workerId + ".png");

        if (outCacheFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outCacheFile.delete();
        }

        int statusCode;
        boolean createdEphemeralInput = false;

        try {
            File materializedIn = PngStorageManager.materializeInputForCompression(ctx, item, tempInputFile);
            if (materializedIn == null) {
                statusCode = NativePngQuant.ERR_NOT_PNG;
                item.errorDetail = "Unsupported or unreadable image";
            } else {
                createdEphemeralInput = materializedIn.equals(tempInputFile);
                if (retainCaches && createdEphemeralInput) {
                    item.cachedInputPath = materializedIn.getAbsolutePath();
                }

                if (config.outputFormat == CompressionConfig.OutputFormat.PNG) {
                    statusCode = runPngPipeline(item, materializedIn, tempPrepFile, outCacheFile, config, totalItems == 1);
                } else {
                    PngPreProcessor.WebpEncodeResult webpRes = PngPreProcessor.encodeToWebp(
                            materializedIn,
                            item.sourceFormat,
                            item.originalBytes,
                            config,
                            outCacheFile,
                            percent -> {
                                item.progress = percent;
                                if (totalItems == 1) {
                                    liveSingleItemPercent = percent;
                                    notifyProgressThrottled();
                                }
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
            }
        } catch (OutOfMemoryError oom) {
            statusCode = NativePngQuant.ERR_OOM;
            item.errorDetail = "Out of memory decoding image";
            System.gc();
        } catch (IOException | RuntimeException e) {
            statusCode = NativePngQuant.ERR_DECODE_PNG;
            item.errorDetail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
            if (tempPrepFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempPrepFile.delete();
            }
            if (!retainCaches && createdEphemeralInput && tempInputFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempInputFile.delete();
            }
        }

        item.durationMs = Math.max(1L, SystemClock.elapsedRealtime() - itemStart);

        if (statusCode == NativePngQuant.CANCELLED || cancelRequested.get()) {
            //noinspection ResultOfMethodCallIgnored
            outCacheFile.delete();
            item.status = PngTaskItem.Status.CANCELLED;
            return null;
        }
        if (statusCode == NativePngQuant.SKIPPED_LARGER) {
            //noinspection ResultOfMethodCallIgnored
            outCacheFile.delete();
            item.status = PngTaskItem.Status.SKIPPED_LARGER;
            skippedCounter.incrementAndGet();
            return null;
        }
        if (statusCode != NativePngQuant.OK) {
            //noinspection ResultOfMethodCallIgnored
            outCacheFile.delete();
            item.status = PngTaskItem.Status.FAILED;
            item.errorCode = statusCode;
            if (item.errorDetail == null) {
                item.errorDetail = "native:" + statusCode;
            }
            failedCounter.incrementAndGet();
            return null;
        }

        String desiredName = (totalItems == 1 && singleOverrideFileName != null && !singleOverrideFileName.trim().isEmpty())
                ? singleOverrideFileName
                : item.originalName;
        try {
            long compressedSize = outCacheFile.length();
            PngStorageManager.SavedResult saved = saveSession.save(
                    outCacheFile,
                    desiredName,
                    config.outputFormat
            );
            if (retainCaches) {
                item.cachedOutputPath = outCacheFile.getAbsolutePath();
            } else {
                item.cachedOutputPath = null;
                //noinspection ResultOfMethodCallIgnored
                outCacheFile.delete();
                if (swatchKeepBudget.getAndDecrement() <= 0) {
                    item.topSwatchColors = null;
                }
            }
            item.compressedBytes = compressedSize;
            item.savedUri = saved.uri;
            item.savedDisplayName = saved.displayName;
            item.savedLocationLabel = saved.locationLabel;
            item.progress = 100;
            item.status = PngTaskItem.Status.DONE;
            doneCounter.incrementAndGet();
            doneOrigBytes.addAndGet(item.originalBytes);
            doneCompBytes.addAndGet(compressedSize);
            if (item.targetUnreachable) {
                anyUnreachable.set(true);
            }
            return new HistoryStore.HistoryEntry(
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
            );
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            outCacheFile.delete();
            item.status = PngTaskItem.Status.FAILED;
            item.errorCode = NativePngQuant.ERR_IO_WRITE;
            item.errorDetail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            failedCounter.incrementAndGet();
            return null;
        }
    }

    private void enqueueResultFlush(
            QueueDatabase db,
            HistoryStore historyStore,
            Object flushLock,
            List<PngTaskItem> pendingDbUpdates,
            List<HistoryStore.HistoryEntry> pendingHistory,
            PngTaskItem item,
            @Nullable HistoryStore.HistoryEntry histEntry,
            long[] lastDbFlushMs
    ) {
        List<PngTaskItem> dbFlushNow = null;
        List<HistoryStore.HistoryEntry> histFlushNow = null;
        synchronized (flushLock) {
            pendingDbUpdates.add(item);
            if (histEntry != null) {
                pendingHistory.add(histEntry);
            }
            long now = SystemClock.elapsedRealtime();
            if (pendingDbUpdates.size() >= DB_FLUSH_BATCH || (now - lastDbFlushMs[0]) >= 500L) {
                dbFlushNow = new ArrayList<>(pendingDbUpdates);
                pendingDbUpdates.clear();
                lastDbFlushMs[0] = now;
            }
            if (pendingHistory.size() >= HISTORY_FLUSH_BATCH) {
                histFlushNow = new ArrayList<>(pendingHistory);
                pendingHistory.clear();
            }
        }
        if (dbFlushNow != null) {
            db.updateItemResultsBatch(dbFlushNow);
            queueVersion++;
        }
        if (histFlushNow != null) {
            historyStore.recordBatch(histFlushNow);
        }
    }

    private int runPngPipeline(
            PngTaskItem item,
            File inFile,
            File tempPrepFile,
            File outCacheFile,
            CompressionConfig config,
            boolean reportFineProgress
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
                        if (reportFineProgress) {
                            liveSingleItemPercent = percent;
                            notifyProgressThrottled();
                        }
                        return !cancelRequested.get();
                    }
            );
            applyTelemetry(item, res.telemetry);
            return res.statusCode;
        }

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

        int low = 0;
        int high = PNG_TARGET_LADDER.length - 1;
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
                            if (reportFineProgress) {
                                liveSingleItemPercent = overall;
                                notifyProgressThrottled();
                            }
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
                    high = mid - 1;
                } else {
                    low = mid + 1;
                }
            }

            if (bestIdx >= 0 && bestFile.isFile()) {
                moveFile(bestFile, outCacheFile);
                applyTelemetry(item, bestTelemetry);
                item.targetUnreachable = false;
                return NativePngQuant.OK;
            }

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

    private static void deleteFileQuietly(@Nullable String path) {
        if (path != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(path).delete();
        }
    }

    private void notifyChanged() {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                l.onSessionChanged();
            }
        });
    }

    private void notifyProgressThrottled() {
        long now = SystemClock.elapsedRealtime();
        long elapsed = now - lastProgressDispatchMs;
        if (!progressPostPending.compareAndSet(false, true)) {
            return;
        }
        long delay = elapsed >= PROGRESS_THROTTLE_MS ? 0L : (PROGRESS_THROTTLE_MS - elapsed);
        mainHandler.postDelayed(() -> {
            progressPostPending.set(false);
            lastProgressDispatchMs = SystemClock.elapsedRealtime();
            for (Listener l : listeners) {
                l.onProgressUpdated();
            }
        }, delay);
    }
}
