package com.wrmndfzzy.atomize.storage;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;

import androidx.annotation.Nullable;

import com.wrmndfzzy.atomize.engine.CompressionConfig;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.model.PngTaskItem;

import java.util.ArrayList;
import java.util.List;

/**
 * WAL-backed SQLite queue store engineered for 100,000–200,000+ image batches:
 * - Zero in-memory full-list retention (O(1) RAM regardless of queue size)
 * - Database-enforced URI uniqueness (replaces 30MB+ in-memory HashSet)
 * - Fast LIMIT/OFFSET sliding-window paging for virtualized RecyclerView
 * - Transactional batch inserts & status updates with full crash/reboot resume state
 */
public final class QueueDatabase extends SQLiteOpenHelper {

    private static final String DB_NAME = "atomize_queue_v1.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE_ITEMS = "queue_items";
    private static final String TABLE_STATE = "batch_state";

    private static volatile QueueDatabase INSTANCE;

    public static final class QueueStats {
        public final int totalCount;
        public final long totalOriginalBytes;
        public final int pendingCount;
        public final int runningCount;
        public final int doneCount;
        public final int skippedCount;
        public final int cancelledCount;
        public final int failedCount;
        public final long doneOriginalBytes;
        public final long doneCompressedBytes;
        public final boolean anyTargetUnreachable;
        @Nullable
        public final String lastLocationLabel;

        public QueueStats(
                int totalCount,
                long totalOriginalBytes,
                int pendingCount,
                int runningCount,
                int doneCount,
                int skippedCount,
                int cancelledCount,
                int failedCount,
                long doneOriginalBytes,
                long doneCompressedBytes,
                boolean anyTargetUnreachable,
                @Nullable String lastLocationLabel
        ) {
            this.totalCount = totalCount;
            this.totalOriginalBytes = totalOriginalBytes;
            this.pendingCount = pendingCount;
            this.runningCount = runningCount;
            this.doneCount = doneCount;
            this.skippedCount = skippedCount;
            this.cancelledCount = cancelledCount;
            this.failedCount = failedCount;
            this.doneOriginalBytes = doneOriginalBytes;
            this.doneCompressedBytes = doneCompressedBytes;
            this.anyTargetUnreachable = anyTargetUnreachable;
            this.lastLocationLabel = lastLocationLabel;
        }

        public int getCompletedOrTerminalCount() {
            return doneCount + skippedCount + failedCount;
        }

        public int getRemainingCount() {
            return pendingCount + runningCount + cancelledCount;
        }

        public boolean hasResumableWork() {
            return totalCount > 0 && getRemainingCount() > 0 && getCompletedOrTerminalCount() > 0;
        }
    }

    public static final class SavedBatchMeta {
        public final boolean wasRunning;
        @Nullable
        public final String configJson;
        @Nullable
        public final String customTreeUri;
        @Nullable
        public final String singleOverrideName;
        @Nullable
        public final String batchFolderStamp;
        public final long elapsedMs;

        public SavedBatchMeta(
                boolean wasRunning,
                @Nullable String configJson,
                @Nullable String customTreeUri,
                @Nullable String singleOverrideName,
                @Nullable String batchFolderStamp,
                long elapsedMs
        ) {
            this.wasRunning = wasRunning;
            this.configJson = configJson;
            this.customTreeUri = customTreeUri;
            this.singleOverrideName = singleOverrideName;
            this.batchFolderStamp = batchFolderStamp;
            this.elapsedMs = elapsedMs;
        }
    }

    public static final class InsertBatchResult {
        public final int addedCount;
        public final int duplicateCount;
        public final boolean hitLimit;

        public InsertBatchResult(int addedCount, int duplicateCount, boolean hitLimit) {
            this.addedCount = addedCount;
            this.duplicateCount = duplicateCount;
            this.hitLimit = hitLimit;
        }
    }

    public static QueueDatabase getInstance(Context context) {
        if (INSTANCE == null) {
            synchronized (QueueDatabase.class) {
                if (INSTANCE == null) {
                    INSTANCE = new QueueDatabase(context.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private QueueDatabase(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
        try {
            db.execSQL("PRAGMA synchronous = NORMAL");
            db.execSQL("PRAGMA temp_store = MEMORY");
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_ITEMS + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "uri TEXT NOT NULL UNIQUE,"
                + "original_name TEXT NOT NULL,"
                + "source_format TEXT NOT NULL,"
                + "original_bytes INTEGER NOT NULL DEFAULT 0,"
                + "width INTEGER NOT NULL DEFAULT 0,"
                + "height INTEGER NOT NULL DEFAULT 0,"
                + "has_alpha INTEGER NOT NULL DEFAULT 0,"
                + "metadata_loaded INTEGER NOT NULL DEFAULT 0,"
                + "cached_input_path TEXT,"
                + "status INTEGER NOT NULL DEFAULT 0,"
                + "progress INTEGER NOT NULL DEFAULT 0,"
                + "compressed_bytes INTEGER NOT NULL DEFAULT 0,"
                + "output_width INTEGER NOT NULL DEFAULT 0,"
                + "output_height INTEGER NOT NULL DEFAULT 0,"
                + "actual_colors INTEGER NOT NULL DEFAULT 0,"
                + "quant_quality INTEGER NOT NULL DEFAULT 0,"
                + "duration_ms INTEGER NOT NULL DEFAULT 0,"
                + "target_unreachable INTEGER NOT NULL DEFAULT 0,"
                + "output_format TEXT NOT NULL DEFAULT 'PNG',"
                + "cached_output_path TEXT,"
                + "saved_uri TEXT,"
                + "saved_display_name TEXT,"
                + "saved_location_label TEXT,"
                + "error_code INTEGER NOT NULL DEFAULT 0,"
                + "error_detail TEXT,"
                + "swatches TEXT,"
                + "trimmed_rect TEXT"
                + ")");
        db.execSQL("CREATE INDEX idx_queue_status_id ON " + TABLE_ITEMS + " (status, id)");

        db.execSQL("CREATE TABLE " + TABLE_STATE + " ("
                + "id INTEGER PRIMARY KEY CHECK (id = 1),"
                + "was_running INTEGER NOT NULL DEFAULT 0,"
                + "config_json TEXT,"
                + "custom_tree_uri TEXT,"
                + "single_override_name TEXT,"
                + "batch_folder_stamp TEXT,"
                + "elapsed_ms INTEGER NOT NULL DEFAULT 0"
                + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_ITEMS);
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_STATE);
        onCreate(db);
    }

    public InsertBatchResult insertBatchIgnoreDuplicates(List<PngTaskItem> candidates, int maxQueueItems) {
        if (candidates == null || candidates.isEmpty()) {
            return new InsertBatchResult(0, 0, false);
        }
        SQLiteDatabase db = getWritableDatabase();
        int currentCount = getTotalCountInternal(db);
        if (currentCount >= maxQueueItems) {
            return new InsertBatchResult(0, 0, true);
        }

        int added = 0;
        int dupes = 0;
        boolean hitLimit = false;

        String sql = "INSERT OR IGNORE INTO " + TABLE_ITEMS
                + " (uri, original_name, source_format, original_bytes, width, height, has_alpha, metadata_loaded, cached_input_path, status, output_width, output_height)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        SQLiteStatement stmt = db.compileStatement(sql);

        db.beginTransactionNonExclusive();
        try {
            for (PngTaskItem item : candidates) {
                if (item == null || item.sourceUri == null) continue;
                if (currentCount + added >= maxQueueItems) {
                    hitLimit = true;
                    break;
                }
                stmt.clearBindings();
                stmt.bindString(1, item.sourceUri.toString());
                stmt.bindString(2, item.originalName != null ? item.originalName : "image.png");
                stmt.bindString(3, item.sourceFormat != null ? item.sourceFormat.name() : PngFormatUtils.SourceFormat.UNKNOWN.name());
                stmt.bindLong(4, Math.max(0L, item.originalBytes));
                stmt.bindLong(5, Math.max(0, item.width));
                stmt.bindLong(6, Math.max(0, item.height));
                stmt.bindLong(7, item.hasAlpha ? 1L : 0L);
                stmt.bindLong(8, item.metadataLoaded ? 1L : 0L);
                if (item.cachedInputPath != null) {
                    stmt.bindString(9, item.cachedInputPath);
                } else {
                    stmt.bindNull(9);
                }
                stmt.bindLong(10, statusToInt(item.status));
                stmt.bindLong(11, Math.max(0, item.outputWidth));
                stmt.bindLong(12, Math.max(0, item.outputHeight));

                long rowId = stmt.executeInsert();
                if (rowId != -1L) {
                    added++;
                } else {
                    dupes++;
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            stmt.close();
        }
        return new InsertBatchResult(added, dupes, hitLimit);
    }

    private static int getTotalCountInternal(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + TABLE_ITEMS, null)) {
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        }
        return 0;
    }

    public QueueStats queryStats() {
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT "
                + "COUNT(*),"
                + "COALESCE(SUM(original_bytes), 0),"
                + "COALESCE(SUM(CASE WHEN status = 0 THEN 1 ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 1 THEN 1 ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 2 THEN 1 ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 3 THEN 1 ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 4 THEN 1 ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 5 THEN 1 ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 2 THEN original_bytes ELSE 0 END), 0),"
                + "COALESCE(SUM(CASE WHEN status = 2 THEN compressed_bytes ELSE 0 END), 0),"
                + "COALESCE(MAX(CASE WHEN status = 2 THEN target_unreachable ELSE 0 END), 0)"
                + " FROM " + TABLE_ITEMS;

        int total = 0, pending = 0, running = 0, done = 0, skipped = 0, cancelled = 0, failed = 0;
        long totalOrig = 0L, doneOrig = 0L, doneComp = 0L;
        boolean anyUnreachable = false;
        try (Cursor c = db.rawQuery(sql, null)) {
            if (c.moveToFirst()) {
                total = c.getInt(0);
                totalOrig = c.getLong(1);
                pending = c.getInt(2);
                running = c.getInt(3);
                done = c.getInt(4);
                skipped = c.getInt(5);
                cancelled = c.getInt(6);
                failed = c.getInt(7);
                doneOrig = c.getLong(8);
                doneComp = c.getLong(9);
                anyUnreachable = c.getInt(10) != 0;
            }
        }

        String lastLocation = null;
        if (done > 0) {
            try (Cursor c = db.rawQuery(
                    "SELECT saved_location_label FROM " + TABLE_ITEMS
                            + " WHERE status = 2 AND saved_location_label IS NOT NULL ORDER BY id DESC LIMIT 1",
                    null
            )) {
                if (c.moveToFirst()) {
                    lastLocation = c.getString(0);
                }
            }
        }

        return new QueueStats(
                total, totalOrig, pending, running, done, skipped, cancelled, failed,
                doneOrig, doneComp, anyUnreachable, lastLocation
        );
    }

    public List<PngTaskItem> queryWindow(int offset, int limit) {
        List<PngTaskItem> out = new ArrayList<>(Math.max(0, limit));
        if (offset < 0 || limit <= 0) {
            return out;
        }
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT * FROM " + TABLE_ITEMS + " ORDER BY id ASC LIMIT ? OFFSET ?",
                new String[]{String.valueOf(limit), String.valueOf(offset)}
        )) {
            while (c.moveToNext()) {
                out.add(readItemFromCursor(c));
            }
        }
        return out;
    }

    @Nullable
    public PngTaskItem queryItemAtOffset(int offset) {
        if (offset < 0) return null;
        List<PngTaskItem> page = queryWindow(offset, 1);
        return page.isEmpty() ? null : page.get(0);
    }

    @Nullable
    public PngTaskItem queryFirstByStatus(PngTaskItem.Status status) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT * FROM " + TABLE_ITEMS + " WHERE status = ? ORDER BY id ASC LIMIT 1",
                new String[]{String.valueOf(statusToInt(status))}
        )) {
            if (c.moveToFirst()) {
                return readItemFromCursor(c);
            }
        }
        return null;
    }

    /**
     * Fetches the next batch of PENDING items with id > afterId for worker threads.
     */
    public List<PngTaskItem> queryPendingBatchAfterId(long afterId, int limit) {
        List<PngTaskItem> out = new ArrayList<>(limit);
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT * FROM " + TABLE_ITEMS + " WHERE status = 0 AND id > ? ORDER BY id ASC LIMIT ?",
                new String[]{String.valueOf(afterId), String.valueOf(limit)}
        )) {
            while (c.moveToNext()) {
                out.add(readItemFromCursor(c));
            }
        }
        return out;
    }

    public List<PngTaskItem> queryDoneItems(int limit) {
        List<PngTaskItem> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT * FROM " + TABLE_ITEMS + " WHERE status = 2 ORDER BY id ASC LIMIT ?",
                new String[]{String.valueOf(Math.max(1, limit))}
        )) {
            while (c.moveToNext()) {
                out.add(readItemFromCursor(c));
            }
        }
        return out;
    }

    public void updateSingleItemMetadata(PngTaskItem item) {
        if (item == null) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("source_format", item.sourceFormat != null ? item.sourceFormat.name() : PngFormatUtils.SourceFormat.PNG.name());
        cv.put("original_bytes", Math.max(0L, item.originalBytes));
        cv.put("width", Math.max(0, item.width));
        cv.put("height", Math.max(0, item.height));
        cv.put("has_alpha", item.hasAlpha ? 1 : 0);
        cv.put("metadata_loaded", item.metadataLoaded ? 1 : 0);
        cv.put("output_width", Math.max(0, item.outputWidth));
        cv.put("output_height", Math.max(0, item.outputHeight));
        if (item.cachedInputPath != null) {
            cv.put("cached_input_path", item.cachedInputPath);
        }
        db.update(TABLE_ITEMS, cv, "id = ?", new String[]{String.valueOf(item.id)});
    }

    public void updateItemResultsBatch(List<PngTaskItem> items) {
        if (items == null || items.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            for (PngTaskItem item : items) {
                if (item == null) continue;
                ContentValues cv = new ContentValues();
                cv.put("source_format", item.sourceFormat != null ? item.sourceFormat.name() : PngFormatUtils.SourceFormat.PNG.name());
                cv.put("original_bytes", Math.max(0L, item.originalBytes));
                cv.put("width", Math.max(0, item.width));
                cv.put("height", Math.max(0, item.height));
                cv.put("metadata_loaded", item.metadataLoaded ? 1 : 0);
                cv.put("cached_input_path", item.cachedInputPath);
                cv.put("status", statusToInt(item.status));
                cv.put("progress", item.progress);
                cv.put("compressed_bytes", Math.max(0L, item.compressedBytes));
                cv.put("output_width", Math.max(0, item.outputWidth));
                cv.put("output_height", Math.max(0, item.outputHeight));
                cv.put("actual_colors", item.actualColorCount);
                cv.put("quant_quality", item.quantizationQuality);
                cv.put("duration_ms", Math.max(0L, item.durationMs));
                cv.put("target_unreachable", item.targetUnreachable ? 1 : 0);
                cv.put("output_format", item.outputFormat != null ? item.outputFormat.name() : CompressionConfig.OutputFormat.PNG.name());
                cv.put("cached_output_path", item.cachedOutputPath);
                cv.put("saved_uri", item.savedUri != null ? item.savedUri.toString() : null);
                cv.put("saved_display_name", item.savedDisplayName);
                cv.put("saved_location_label", item.savedLocationLabel);
                cv.put("error_code", item.errorCode);
                cv.put("error_detail", item.errorDetail);
                cv.put("swatches", encodeIntArray(item.topSwatchColors));
                cv.put("trimmed_rect", encodeFloatArray(item.trimmedNormalizedRect));
                db.update(TABLE_ITEMS, cv, "id = ?", new String[]{String.valueOf(item.id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void deleteItemById(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE_ITEMS, "id = ?", new String[]{String.valueOf(id)});
    }

    public void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            db.delete(TABLE_ITEMS, null, null);
            db.delete(TABLE_STATE, null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /**
     * Resets every queue item to PENDING for a brand-new full batch run.
     */
    public void resetAllForFreshRun() {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("status", statusToInt(PngTaskItem.Status.PENDING));
        cv.put("progress", 0);
        cv.put("compressed_bytes", 0L);
        cv.put("actual_colors", 0);
        cv.put("quant_quality", 0);
        cv.put("duration_ms", 0L);
        cv.put("target_unreachable", 0);
        cv.putNull("cached_output_path");
        cv.putNull("saved_uri");
        cv.putNull("saved_display_name");
        cv.putNull("saved_location_label");
        cv.put("error_code", 0);
        cv.putNull("error_detail");
        cv.putNull("swatches");
        cv.putNull("trimmed_rect");
        db.update(TABLE_ITEMS, cv, null, null);
    }

    /**
     * Resets only RUNNING or CANCELLED items back to PENDING so a resumed batch skips already
     * completed / skipped / failed items cleanly.
     */
    public int resetInterruptedToPending() {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("status", statusToInt(PngTaskItem.Status.PENDING));
        cv.put("progress", 0);
        return db.update(TABLE_ITEMS, cv, "status IN (1, 4)", null);
    }

    public void markRemainingPendingCancelled() {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("status", statusToInt(PngTaskItem.Status.CANCELLED));
        db.update(TABLE_ITEMS, cv, "status IN (0, 1)", null);
    }

    public void saveBatchMeta(
            boolean wasRunning,
            @Nullable String configJson,
            @Nullable String customTreeUri,
            @Nullable String singleOverrideName,
            @Nullable String batchFolderStamp,
            long elapsedMs
    ) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("id", 1);
        cv.put("was_running", wasRunning ? 1 : 0);
        cv.put("config_json", configJson);
        cv.put("custom_tree_uri", customTreeUri);
        cv.put("single_override_name", singleOverrideName);
        cv.put("batch_folder_stamp", batchFolderStamp);
        cv.put("elapsed_ms", Math.max(0L, elapsedMs));
        db.insertWithOnConflict(TABLE_STATE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Nullable
    public SavedBatchMeta loadBatchMeta() {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT was_running, config_json, custom_tree_uri, single_override_name, batch_folder_stamp, elapsed_ms FROM " + TABLE_STATE + " WHERE id = 1", null)) {
            if (c.moveToFirst()) {
                return new SavedBatchMeta(
                        c.getInt(0) != 0,
                        c.isNull(1) ? null : c.getString(1),
                        c.isNull(2) ? null : c.getString(2),
                        c.isNull(3) ? null : c.getString(3),
                        c.isNull(4) ? null : c.getString(4),
                        c.getLong(5)
                );
            }
        }
        return null;
    }

    private static PngTaskItem readItemFromCursor(Cursor c) {
        long id = c.getLong(c.getColumnIndexOrThrow("id"));
        Uri uri = Uri.parse(c.getString(c.getColumnIndexOrThrow("uri")));
        String name = c.getString(c.getColumnIndexOrThrow("original_name"));
        PngFormatUtils.SourceFormat fmt = parseSourceFormat(c.getString(c.getColumnIndexOrThrow("source_format")));
        long origBytes = c.getLong(c.getColumnIndexOrThrow("original_bytes"));
        int width = c.getInt(c.getColumnIndexOrThrow("width"));
        int height = c.getInt(c.getColumnIndexOrThrow("height"));
        boolean hasAlpha = c.getInt(c.getColumnIndexOrThrow("has_alpha")) != 0;
        boolean metaLoaded = c.getInt(c.getColumnIndexOrThrow("metadata_loaded")) != 0;
        String cachedIn = c.isNull(c.getColumnIndexOrThrow("cached_input_path"))
                ? null : c.getString(c.getColumnIndexOrThrow("cached_input_path"));

        PngTaskItem item = metaLoaded
                ? new PngTaskItem(id, uri, name, fmt, origBytes, width, height, hasAlpha, cachedIn)
                : PngTaskItem.createLazy(id, uri, name, fmt, origBytes);
        item.cachedInputPath = cachedIn;
        item.metadataLoaded = metaLoaded;
        item.hasAlpha = hasAlpha;
        item.width = width;
        item.height = height;
        item.status = intToStatus(c.getInt(c.getColumnIndexOrThrow("status")));
        item.progress = c.getInt(c.getColumnIndexOrThrow("progress"));
        item.compressedBytes = c.getLong(c.getColumnIndexOrThrow("compressed_bytes"));
        item.outputWidth = c.getInt(c.getColumnIndexOrThrow("output_width"));
        item.outputHeight = c.getInt(c.getColumnIndexOrThrow("output_height"));
        item.actualColorCount = c.getInt(c.getColumnIndexOrThrow("actual_colors"));
        item.quantizationQuality = c.getInt(c.getColumnIndexOrThrow("quant_quality"));
        item.durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms"));
        item.targetUnreachable = c.getInt(c.getColumnIndexOrThrow("target_unreachable")) != 0;
        item.outputFormat = parseOutputFormat(c.getString(c.getColumnIndexOrThrow("output_format")));
        item.cachedOutputPath = c.isNull(c.getColumnIndexOrThrow("cached_output_path"))
                ? null : c.getString(c.getColumnIndexOrThrow("cached_output_path"));
        String savedUriStr = c.isNull(c.getColumnIndexOrThrow("saved_uri"))
                ? null : c.getString(c.getColumnIndexOrThrow("saved_uri"));
        item.savedUri = (savedUriStr != null && !savedUriStr.isEmpty()) ? Uri.parse(savedUriStr) : null;
        item.savedDisplayName = c.isNull(c.getColumnIndexOrThrow("saved_display_name"))
                ? null : c.getString(c.getColumnIndexOrThrow("saved_display_name"));
        item.savedLocationLabel = c.isNull(c.getColumnIndexOrThrow("saved_location_label"))
                ? null : c.getString(c.getColumnIndexOrThrow("saved_location_label"));
        item.errorCode = c.getInt(c.getColumnIndexOrThrow("error_code"));
        item.errorDetail = c.isNull(c.getColumnIndexOrThrow("error_detail"))
                ? null : c.getString(c.getColumnIndexOrThrow("error_detail"));
        item.topSwatchColors = decodeIntArray(c.isNull(c.getColumnIndexOrThrow("swatches"))
                ? null : c.getString(c.getColumnIndexOrThrow("swatches")));
        item.trimmedNormalizedRect = decodeFloatArray(c.isNull(c.getColumnIndexOrThrow("trimmed_rect"))
                ? null : c.getString(c.getColumnIndexOrThrow("trimmed_rect")));
        return item;
    }

    private static int statusToInt(PngTaskItem.Status status) {
        if (status == null) return 0;
        switch (status) {
            case RUNNING: return 1;
            case DONE: return 2;
            case SKIPPED_LARGER: return 3;
            case CANCELLED: return 4;
            case FAILED: return 5;
            case PENDING:
            default: return 0;
        }
    }

    private static PngTaskItem.Status intToStatus(int code) {
        switch (code) {
            case 1: return PngTaskItem.Status.RUNNING;
            case 2: return PngTaskItem.Status.DONE;
            case 3: return PngTaskItem.Status.SKIPPED_LARGER;
            case 4: return PngTaskItem.Status.CANCELLED;
            case 5: return PngTaskItem.Status.FAILED;
            case 0:
            default: return PngTaskItem.Status.PENDING;
        }
    }

    private static PngFormatUtils.SourceFormat parseSourceFormat(@Nullable String raw) {
        if (raw == null) return PngFormatUtils.SourceFormat.UNKNOWN;
        try {
            return PngFormatUtils.SourceFormat.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return PngFormatUtils.SourceFormat.UNKNOWN;
        }
    }

    private static CompressionConfig.OutputFormat parseOutputFormat(@Nullable String raw) {
        if (raw == null) return CompressionConfig.OutputFormat.PNG;
        try {
            return CompressionConfig.OutputFormat.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return CompressionConfig.OutputFormat.PNG;
        }
    }

    @Nullable
    private static String encodeIntArray(@Nullable int[] arr) {
        if (arr == null || arr.length == 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(arr[i]);
        }
        return sb.toString();
    }

    @Nullable
    private static int[] decodeIntArray(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String[] parts = raw.split(",");
        int[] out = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                out[i] = Integer.parseInt(parts[i]);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Nullable
    private static String encodeFloatArray(@Nullable float[] arr) {
        if (arr == null || arr.length == 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(arr[i]);
        }
        return sb.toString();
    }

    @Nullable
    private static float[] decodeFloatArray(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String[] parts = raw.split(",");
        float[] out = new float[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                out[i] = Float.parseFloat(parts[i]);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
