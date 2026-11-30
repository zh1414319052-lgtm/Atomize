package com.wrmndfzzy.atomize.storage;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.documentfile.provider.DocumentFile;

import com.wrmndfzzy.atomize.engine.CompressionConfig;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.engine.PngPreProcessor;
import com.wrmndfzzy.atomize.model.PngTaskItem;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Handles high-throughput content-URI metadata inspection, zero-copy lazy staging for 1,000–50,000
 * image queues, fast DocumentsContract SAF folder scanning, O(N) collision-free MediaStore/SAF
 * batch saving, streaming ZIP packing, and OOM-safe preview decoding directly from File or Uri.
 */
public final class PngStorageManager {

    private static final String DEFAULT_SUBFOLDER = "Atomize";
    private static final int MAX_FOLDER_DEPTH = 6;
    private static final int FOLDER_SCAN_CHUNK_SIZE = 500;
    public static final int SUBFOLDER_BUCKET_THRESHOLD = 1_000;
    public static final int SUBFOLDER_BUCKET_SIZE = 1_000;
    public static final int MAX_ZIP_ITEMS = 2_000;
    private static final AtomicLong ITEM_ID_SEQ = new AtomicLong(1L);

    private PngStorageManager() {
    }

    public static final class SavedResult {
        public final Uri uri;
        public final String displayName;
        public final String locationLabel;

        public SavedResult(Uri uri, String displayName, String locationLabel) {
            this.uri = uri;
            this.displayName = displayName;
            this.locationLabel = locationLabel;
        }
    }

    public interface FolderScanCallback {
        void onChunk(List<PngTaskItem> chunk, int totalScanned);
    }

    public interface ZipProgressCallback {
        void onProgress(int packed, int total);
    }

    public static final class FolderScanResult {
        public final int totalFound;
        public final boolean hitLimit;
        public final boolean cancelled;

        public FolderScanResult(int totalFound, boolean hitLimit, boolean cancelled) {
            this.totalFound = totalFound;
            this.hitLimit = hitLimit;
            this.cancelled = cancelled;
        }
    }

    public static long nextItemId() {
        return ITEM_ID_SEQ.getAndIncrement();
    }

    public static File getWorkInputDir(Context context) {
        File dir = new File(context.getCacheDir(), "work_inputs");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static File getWorkOutputDir(Context context) {
        File dir = new File(context.getCacheDir(), "work_outputs");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static void clearStagedCache(Context context) {
        deleteChildren(getWorkInputDir(context));
        deleteChildren(getWorkOutputDir(context));
    }

    private static void deleteChildren(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static final class DirCursorNode {
        final String docId;
        final int depth;

        DirCursorNode(String docId, int depth) {
            this.docId = docId;
            this.depth = depth;
        }
    }

    /**
     * Scans a SAF folder tree at high speed using DocumentsContract child queries (single IPC per
     * directory instead of 6 IPCs per file), streaming lightweight lazy PngTaskItems in chunks so
     * 10,000+ images import in seconds with near-zero memory/disk overhead.
     */
    public static FolderScanResult scanFolderImageItems(
            Context context,
            Uri treeUri,
            int maxFiles,
            @Nullable AtomicBoolean cancelFlag,
            @Nullable FolderScanCallback callback
    ) {
        if (context == null || treeUri == null || maxFiles <= 0) {
            return new FolderScanResult(0, false, false);
        }
        ContentResolver resolver = context.getContentResolver();
        int cap = Math.max(1, maxFiles);

        // Fast path: DocumentsContract direct child projection
        try {
            String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
            if (rootDocId != null && !rootDocId.isEmpty()) {
                FolderScanResult fastResult = scanViaDocumentsContract(resolver, treeUri, rootDocId, cap, cancelFlag, callback);
                if (fastResult != null) {
                    return fastResult;
                }
            }
        } catch (Exception ignored) {
            // Fall back to DocumentFile traversal for non-standard providers
        }

        return scanViaDocumentFileFallback(context, treeUri, cap, cancelFlag, callback);
    }

    @Nullable
    private static FolderScanResult scanViaDocumentsContract(
            ContentResolver resolver,
            Uri treeUri,
            String rootDocId,
            int maxFiles,
            @Nullable AtomicBoolean cancelFlag,
            @Nullable FolderScanCallback callback
    ) {
        ArrayDeque<DirCursorNode> queue = new ArrayDeque<>();
        Set<String> visitedDirs = new HashSet<>();
        queue.add(new DirCursorNode(rootDocId, 0));
        visitedDirs.add(rootDocId);

        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };

        List<PngTaskItem> chunk = new ArrayList<>(FOLDER_SCAN_CHUNK_SIZE);
        int totalFound = 0;
        boolean hitLimit = false;
        boolean cancelled = false;
        boolean anyCursorOpened = false;

        while (!queue.isEmpty()) {
            if (cancelFlag != null && cancelFlag.get()) {
                cancelled = true;
                break;
            }
            DirCursorNode node = queue.poll();
            if (node == null || node.depth > MAX_FOLDER_DEPTH) {
                continue;
            }

            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, node.docId);
            try (Cursor c = resolver.query(childrenUri, projection, null, null, null)) {
                if (c == null) {
                    if (!anyCursorOpened) {
                        return null;
                    }
                    continue;
                }
                anyCursorOpened = true;
                int idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);

                while (c.moveToNext()) {
                    if (cancelFlag != null && cancelFlag.get()) {
                        cancelled = true;
                        break;
                    }
                    if (idIdx < 0) continue;
                    String docId = c.getString(idIdx);
                    if (docId == null || docId.isEmpty()) continue;

                    String mime = mimeIdx >= 0 ? c.getString(mimeIdx) : null;
                    String name = nameIdx >= 0 ? c.getString(nameIdx) : null;

                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        if (node.depth < MAX_FOLDER_DEPTH && visitedDirs.add(docId)) {
                            queue.add(new DirCursorNode(docId, node.depth + 1));
                        }
                        continue;
                    }

                    PngFormatUtils.SourceFormat guessed = PngFormatUtils.guessFormatFromNameOrMime(name, mime);
                    boolean likelyImage = guessed != PngFormatUtils.SourceFormat.UNKNOWN
                            || (mime != null && mime.startsWith("image/") && isLikelySupportedImageMime(mime));
                    if (!likelyImage) {
                        continue;
                    }

                    if (totalFound >= maxFiles) {
                        hitLimit = true;
                        break;
                    }

                    long size = (sizeIdx >= 0 && !c.isNull(sizeIdx)) ? Math.max(0L, c.getLong(sizeIdx)) : 0L;
                    Uri itemUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    long itemId = nextItemId();
                    String ext = extensionForFormat(guessed);
                    String normalizedName = PngFormatUtils.normalizeOutputFileName(name, "image_" + itemId, ext);
                    chunk.add(PngTaskItem.createLazy(itemId, itemUri, normalizedName, guessed, size));
                    totalFound++;

                    if (chunk.size() >= FOLDER_SCAN_CHUNK_SIZE) {
                        if (callback != null) {
                            callback.onChunk(new ArrayList<>(chunk), totalFound);
                        }
                        chunk.clear();
                    }
                }
            } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
                if (!anyCursorOpened) {
                    return null;
                }
            }

            if (hitLimit || cancelled) {
                break;
            }
        }

        if (!chunk.isEmpty() && callback != null) {
            callback.onChunk(new ArrayList<>(chunk), totalFound);
            chunk.clear();
        }
        return new FolderScanResult(totalFound, hitLimit, cancelled);
    }

    private static FolderScanResult scanViaDocumentFileFallback(
            Context context,
            Uri treeUri,
            int maxFiles,
            @Nullable AtomicBoolean cancelFlag,
            @Nullable FolderScanCallback callback
    ) {
        DocumentFile root = DocumentFile.fromTreeUri(context, treeUri);
        if (root == null || !root.isDirectory()) {
            return new FolderScanResult(0, false, false);
        }
        List<PngTaskItem> chunk = new ArrayList<>(FOLDER_SCAN_CHUNK_SIZE);
        int[] totalFound = new int[]{0};
        boolean[] flags = new boolean[]{false, false}; // [hitLimit, cancelled]
        scanDocumentFileRecursive(root, 0, maxFiles, cancelFlag, callback, chunk, totalFound, flags);
        if (!chunk.isEmpty() && callback != null) {
            callback.onChunk(new ArrayList<>(chunk), totalFound[0]);
            chunk.clear();
        }
        return new FolderScanResult(totalFound[0], flags[0], flags[1]);
    }

    private static void scanDocumentFileRecursive(
            DocumentFile dir,
            int depth,
            int maxFiles,
            @Nullable AtomicBoolean cancelFlag,
            @Nullable FolderScanCallback callback,
            List<PngTaskItem> chunk,
            int[] totalFound,
            boolean[] flags
    ) {
        if (depth > MAX_FOLDER_DEPTH || flags[0] || flags[1]) {
            return;
        }
        DocumentFile[] children = dir.listFiles();
        for (DocumentFile child : children) {
            if (cancelFlag != null && cancelFlag.get()) {
                flags[1] = true;
                return;
            }
            if (flags[0]) {
                return;
            }
            if (child.isDirectory()) {
                scanDocumentFileRecursive(child, depth + 1, maxFiles, cancelFlag, callback, chunk, totalFound, flags);
            } else if (child.isFile() && child.canRead()) {
                String type = child.getType();
                String name = child.getName();
                PngFormatUtils.SourceFormat guessed = PngFormatUtils.guessFormatFromNameOrMime(name, type);
                if (guessed == PngFormatUtils.SourceFormat.UNKNOWN) {
                    continue;
                }
                if (totalFound[0] >= maxFiles) {
                    flags[0] = true;
                    return;
                }
                long itemId = nextItemId();
                String ext = extensionForFormat(guessed);
                String normalizedName = PngFormatUtils.normalizeOutputFileName(name, "image_" + itemId, ext);
                long size = Math.max(0L, child.length());
                chunk.add(PngTaskItem.createLazy(itemId, child.getUri(), normalizedName, guessed, size));
                totalFound[0]++;
                if (chunk.size() >= FOLDER_SCAN_CHUNK_SIZE) {
                    if (callback != null) {
                        callback.onChunk(new ArrayList<>(chunk), totalFound[0]);
                    }
                    chunk.clear();
                }
            }
        }
    }

    private static boolean isLikelySupportedImageMime(String mime) {
        String lower = mime.toLowerCase(Locale.ROOT);
        return "image/png".equals(lower)
                || "image/jpeg".equals(lower)
                || "image/jpg".equals(lower)
                || "image/webp".equals(lower);
    }

    /**
     * Backward-compatible helper returning URIs up to maxFiles.
     */
    public static List<Uri> scanFolderImageUris(Context context, Uri treeUri, int maxFiles) {
        List<Uri> out = new ArrayList<>();
        scanFolderImageItems(context, treeUri, maxFiles, null, (chunk, total) -> {
            for (PngTaskItem it : chunk) {
                out.add(it.sourceUri);
            }
        });
        return out;
    }

    /**
     * Ultra-lightweight URI inspection for batch enqueueing: avoids copying entire files to cacheDir
     * or decoding bitmaps during import. Only reads metadata + (if needed) the first 12 header bytes.
     */
    @Nullable
    public static PngTaskItem inspectInputUriLightweight(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        String rawName = null;
        long size = 0L;
        try (Cursor cursor = resolver.query(
                uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null,
                null,
                null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    rawName = cursor.getString(nameIdx);
                }
                int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = Math.max(0L, cursor.getLong(sizeIdx));
                }
            }
        } catch (Exception ignored) {
        }
        if (rawName == null || rawName.trim().isEmpty()) {
            rawName = fallbackNameFromUri(uri);
        }

        String mime = null;
        try {
            mime = resolver.getType(uri);
        } catch (Exception ignored) {
        }

        PngFormatUtils.SourceFormat fmt = PngFormatUtils.guessFormatFromNameOrMime(rawName, mime);
        if (fmt == PngFormatUtils.SourceFormat.UNKNOWN) {
            // Verify first 12 magic bytes without copying the file
            fmt = probeMagicHeaderOnly(resolver, uri);
            if (fmt == PngFormatUtils.SourceFormat.UNKNOWN) {
                return null;
            }
        }

        long id = nextItemId();
        String ext = extensionForFormat(fmt);
        String normalizedName = PngFormatUtils.normalizeOutputFileName(rawName, "image_" + id, ext);
        return PngTaskItem.createLazy(id, uri, normalizedName, fmt, size);
    }

    /**
     * Resolves exact format, pixel dimensions, byte size, and transparency for a single selected
     * image without needing to retain a full copy in cacheDir.
     */
    public static boolean enrichSingleItemMetadata(Context context, PngTaskItem item) {
        if (context == null || item == null || item.sourceUri == null) {
            return false;
        }
        ContentResolver resolver = context.getContentResolver();
        PngFormatUtils.SourceFormat fmt = probeMagicHeaderOnly(resolver, item.sourceUri);
        if (fmt == PngFormatUtils.SourceFormat.UNKNOWN) {
            return false;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(item.sourceUri)) {
            if (in == null) {
                return false;
            }
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (IOException | SecurityException e) {
            return false;
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return false;
        }

        int width = bounds.outWidth;
        int height = bounds.outHeight;
        if (fmt == PngFormatUtils.SourceFormat.JPEG) {
            int rot = readJpegExifRotationDegreesFromUri(resolver, item.sourceUri);
            if (rot == 90 || rot == 270) {
                int tmp = width;
                width = height;
                height = tmp;
            }
        }

        long actualBytes = item.originalBytes;
        if (actualBytes <= 0L) {
            actualBytes = queryUriSize(resolver, item.sourceUri);
        }

        boolean hasAlpha = (fmt != PngFormatUtils.SourceFormat.JPEG)
                && detectActualTransparencyFromUri(resolver, item.sourceUri, bounds.outWidth, bounds.outHeight);

        item.sourceFormat = fmt;
        item.width = width;
        item.height = height;
        item.outputWidth = width;
        item.outputHeight = height;
        if (actualBytes > 0L) {
            item.originalBytes = actualBytes;
        }
        item.hasAlpha = hasAlpha;
        item.metadataLoaded = true;
        return true;
    }

    /**
     * Streams a single item's sourceUri into targetTempFile on demand right before compression,
     * verifying real magic header bytes and exact image dimensions. Returns the materialized file
     * or null if unsupported/unreadable.
     */
    @Nullable
    public static File materializeInputForCompression(
            Context context,
            PngTaskItem item,
            File targetTempFile
    ) throws IOException {
        if (context == null || item == null) {
            return null;
        }
        if (item.cachedInputPath != null) {
            File existing = new File(item.cachedInputPath);
            if (existing.isFile() && existing.length() > 0 && item.metadataLoaded) {
                return existing;
            }
        }
        if (item.sourceUri == null) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        PngFormatUtils.SourceFormat fmt;
        long copiedBytes = 0L;
        if (targetTempFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            targetTempFile.delete();
        }
        try (InputStream in = resolver.openInputStream(item.sourceUri)) {
            if (in == null) {
                return null;
            }
            byte[] header = new byte[12];
            int headerRead = 0;
            while (headerRead < header.length) {
                int n = in.read(header, headerRead, header.length - headerRead);
                if (n < 0) {
                    break;
                }
                headerRead += n;
            }
            fmt = PngFormatUtils.detectImageFormat(header, headerRead);
            if (fmt == PngFormatUtils.SourceFormat.UNKNOWN) {
                return null;
            }
            try (OutputStream out = new FileOutputStream(targetTempFile)) {
                out.write(header, 0, headerRead);
                copiedBytes = headerRead;
                byte[] buffer = new byte[32768];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    copiedBytes += read;
                }
                out.flush();
            }
        } catch (SecurityException e) {
            //noinspection ResultOfMethodCallIgnored
            targetTempFile.delete();
            throw new IOException("Permission denied reading source image", e);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            targetTempFile.delete();
            throw e;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(targetTempFile.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            //noinspection ResultOfMethodCallIgnored
            targetTempFile.delete();
            return null;
        }

        int width = bounds.outWidth;
        int height = bounds.outHeight;
        if (fmt == PngFormatUtils.SourceFormat.JPEG) {
            int rot = PngPreProcessor.readJpegExifRotationDegrees(targetTempFile);
            if (rot == 90 || rot == 270) {
                int tmp = width;
                width = height;
                height = tmp;
            }
        }

        item.sourceFormat = fmt;
        item.originalBytes = copiedBytes;
        item.width = width;
        item.height = height;
        if (item.outputWidth <= 0 || item.outputHeight <= 0) {
            item.outputWidth = width;
            item.outputHeight = height;
        }
        item.metadataLoaded = true;
        return targetTempFile;
    }

    /**
     * Copies a user-selected content URI into private cache while strictly checking magic header
     * bytes (PNG / JPEG / WebP). Retained for single-image / legacy callers.
     */
    @Nullable
    public static PngTaskItem stageInputUri(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        String rawName = queryDisplayName(resolver, uri);
        long id = nextItemId();

        File staged = null;
        PngFormatUtils.SourceFormat fmt;
        long copiedBytes = 0L;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            byte[] header = new byte[12];
            int headerRead = 0;
            while (headerRead < header.length) {
                int n = in.read(header, headerRead, header.length - headerRead);
                if (n < 0) {
                    break;
                }
                headerRead += n;
            }
            fmt = PngFormatUtils.detectImageFormat(header, headerRead);
            if (fmt == PngFormatUtils.SourceFormat.UNKNOWN) {
                return null;
            }
            String ext = extensionForFormat(fmt);
            staged = new File(getWorkInputDir(context), "in_" + id + ext);
            try (OutputStream out = new FileOutputStream(staged)) {
                out.write(header, 0, headerRead);
                copiedBytes = headerRead;
                byte[] buffer = new byte[32768];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    copiedBytes += read;
                }
                out.flush();
            }
        } catch (IOException | SecurityException e) {
            if (staged != null) {
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
            }
            return null;
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(staged.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            //noinspection ResultOfMethodCallIgnored
            staged.delete();
            return null;
        }

        int width = bounds.outWidth;
        int height = bounds.outHeight;
        if (fmt == PngFormatUtils.SourceFormat.JPEG) {
            int rot = PngPreProcessor.readJpegExifRotationDegrees(staged);
            if (rot == 90 || rot == 270) {
                int tmp = width;
                width = height;
                height = tmp;
            }
        }

        boolean hasAlpha = (fmt != PngFormatUtils.SourceFormat.JPEG)
                && detectActualTransparency(staged.getAbsolutePath(), bounds.outWidth, bounds.outHeight);
        String ext = extensionForFormat(fmt);
        String normalizedName = PngFormatUtils.normalizeOutputFileName(rawName, "image_" + id, ext);

        return new PngTaskItem(
                id,
                uri,
                normalizedName,
                fmt,
                copiedBytes,
                width,
                height,
                hasAlpha,
                staged.getAbsolutePath()
        );
    }

    private static PngFormatUtils.SourceFormat probeMagicHeaderOnly(ContentResolver resolver, Uri uri) {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                return PngFormatUtils.SourceFormat.UNKNOWN;
            }
            byte[] header = new byte[12];
            int readTotal = 0;
            while (readTotal < header.length) {
                int n = in.read(header, readTotal, header.length - readTotal);
                if (n < 0) break;
                readTotal += n;
            }
            return PngFormatUtils.detectImageFormat(header, readTotal);
        } catch (IOException | SecurityException e) {
            return PngFormatUtils.SourceFormat.UNKNOWN;
        }
    }

    private static long queryUriSize(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) {
                    return Math.max(0L, c.getLong(idx));
                }
            }
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private static boolean detectActualTransparency(String path, int width, int height) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(width, height, 256, 256);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap sample;
        try {
            sample = BitmapFactory.decodeFile(path, opts);
        } catch (OutOfMemoryError oom) {
            return false;
        }
        return scanSampleHasTransparency(sample);
    }

    private static boolean detectActualTransparencyFromUri(ContentResolver resolver, Uri uri, int width, int height) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(width, height, 256, 256);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap sample = null;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in != null) {
                sample = BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (IOException | SecurityException | OutOfMemoryError ignored) {
            return false;
        }
        return scanSampleHasTransparency(sample);
    }

    private static boolean scanSampleHasTransparency(@Nullable Bitmap sample) {
        if (sample == null) {
            return false;
        }
        try {
            if (!sample.hasAlpha()) {
                return false;
            }
            int w = sample.getWidth();
            int h = sample.getHeight();
            int[] pixels = new int[w * h];
            sample.getPixels(pixels, 0, w, 0, 0, w, h);
            for (int px : pixels) {
                if (((px >>> 24) & 0xFF) < 255) {
                    return true;
                }
            }
            return false;
        } finally {
            sample.recycle();
        }
    }

    @Nullable
    public static Bitmap decodePreviewBitmap(String path, int maxWidth, int maxHeight) {
        if (path == null) {
            return null;
        }
        File f = new File(path);
        if (!f.isFile()) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeFile(path, opts);
        } catch (OutOfMemoryError oom) {
            opts.inSampleSize = Math.max(2, opts.inSampleSize * 2);
            try {
                bmp = BitmapFactory.decodeFile(path, opts);
            } catch (OutOfMemoryError ignored) {
                return null;
            }
        }
        if (bmp != null && path.toLowerCase(Locale.ROOT).endsWith(".jpg")) {
            int rot = PngPreProcessor.readJpegExifRotationDegrees(f);
            bmp = applyRotationIfNeeded(bmp, rot);
        }
        return bmp;
    }

    /**
     * Decodes an OOM-safe preview or loupe bitmap from either a cached file path or directly from
     * a content URI when large-batch zero-copy mode did not retain local cache files.
     */
    @Nullable
    public static Bitmap decodePreviewBitmap(
            Context context,
            @Nullable String path,
            @Nullable Uri uri,
            int maxWidth,
            int maxHeight
    ) {
        if (path != null) {
            Bitmap fromFile = decodePreviewBitmap(path, maxWidth, maxHeight);
            if (fromFile != null) {
                return fromFile;
            }
        }
        if (context == null || uri == null) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (IOException | SecurityException e) {
            return null;
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;

        Bitmap bmp = null;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in != null) {
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (IOException | SecurityException e) {
            return null;
        } catch (OutOfMemoryError oom) {
            opts.inSampleSize = Math.max(2, opts.inSampleSize * 2);
            try (InputStream in2 = resolver.openInputStream(uri)) {
                if (in2 != null) {
                    bmp = BitmapFactory.decodeStream(in2, null, opts);
                }
            } catch (IOException | SecurityException | OutOfMemoryError ignored) {
                return null;
            }
        }

        if (bmp != null) {
            int rot = readJpegExifRotationDegreesFromUri(resolver, uri);
            bmp = applyRotationIfNeeded(bmp, rot);
        }
        return bmp;
    }

    private static Bitmap applyRotationIfNeeded(Bitmap bmp, int rot) {
        if (bmp == null || rot == 0) {
            return bmp;
        }
        try {
            Matrix m = new Matrix();
            m.postRotate(rot);
            Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) {
                bmp.recycle();
                return rotated;
            }
        } catch (OutOfMemoryError ignored) {
        }
        return bmp;
    }

    private static int readJpegExifRotationDegreesFromUri(ContentResolver resolver, Uri uri) {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return 0;
            byte[] buf = new byte[65536];
            int total = 0;
            while (total < buf.length) {
                int n = in.read(buf, total, buf.length - total);
                if (n < 0) break;
                total += n;
            }
            return parseJpegExifOrientation(buf, total);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static int parseJpegExifOrientation(byte[] buf, int len) {
        if (len < 12 || (buf[0] & 0xFF) != 0xFF || (buf[1] & 0xFF) != 0xD8) {
            return 0;
        }
        int pos = 2;
        while (pos + 4 < len) {
            if ((buf[pos] & 0xFF) != 0xFF) break;
            int marker = buf[pos + 1] & 0xFF;
            if (marker == 0xD9 || marker == 0xDA) break;
            int segLen = ((buf[pos + 2] & 0xFF) << 8) | (buf[pos + 3] & 0xFF);
            if (segLen < 2 || pos + 2 + segLen > len) break;
            if (marker == 0xE1 && segLen >= 16
                    && buf[pos + 4] == 'E' && buf[pos + 5] == 'x'
                    && buf[pos + 6] == 'i' && buf[pos + 7] == 'f'
                    && buf[pos + 8] == 0 && buf[pos + 9] == 0) {
                int tiff = pos + 10;
                boolean le = (buf[tiff] == 'I' && buf[tiff + 1] == 'I');
                boolean be = (buf[tiff] == 'M' && buf[tiff + 1] == 'M');
                if (!le && !be) return 0;
                int ifdOffset = readInt32(buf, tiff + 4, le);
                int ifd = tiff + ifdOffset;
                if (ifd < 0 || ifd + 2 > len) return 0;
                int entries = readUInt16(buf, ifd, le);
                for (int i = 0; i < entries; i++) {
                    int ent = ifd + 2 + i * 12;
                    if (ent + 12 > len) break;
                    int tag = readUInt16(buf, ent, le);
                    if (tag == 0x0112) {
                        int orient = readUInt16(buf, ent + 8, le);
                        if (orient == 3) return 180;
                        if (orient == 6) return 90;
                        if (orient == 8) return 270;
                        return 0;
                    }
                }
                return 0;
            }
            pos += 2 + segLen;
        }
        return 0;
    }

    private static int readUInt16(byte[] b, int off, boolean le) {
        if (le) {
            return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
        }
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int readInt32(byte[] b, int off, boolean le) {
        if (le) {
            return (b[off] & 0xFF)
                    | ((b[off + 1] & 0xFF) << 8)
                    | ((b[off + 2] & 0xFF) << 16)
                    | ((b[off + 3] & 0xFF) << 24);
        }
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    public static int computeSampleSize(int width, int height, int reqWidth, int reqHeight) {
        int inSampleSize = 1;
        if (height > reqHeight || width > reqWidth) {
            int halfHeight = height / 2;
            int halfWidth = width / 2;
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2;
            }
        }
        return Math.max(1, inSampleSize);
    }

    public static String queryDisplayName(ContentResolver resolver, Uri uri) {
        String name = null;
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            name = fallbackNameFromUri(uri);
        }
        return name != null ? name : "image.png";
    }

    private static String fallbackNameFromUri(Uri uri) {
        String last = uri.getLastPathSegment();
        if (last != null) {
            int slash = Math.max(last.lastIndexOf('/'), last.lastIndexOf(':'));
            String candidate = slash >= 0 ? last.substring(slash + 1) : last;
            if (!candidate.trim().isEmpty()) {
                return candidate;
            }
        }
        return "image.png";
    }

    private static String extensionForFormat(PngFormatUtils.SourceFormat fmt) {
        if (fmt == PngFormatUtils.SourceFormat.WEBP) return ".webp";
        if (fmt == PngFormatUtils.SourceFormat.JPEG) return ".jpg";
        return ".png";
    }

    public static String resolveCustomFolderLabel(Context context, Uri treeUri) {
        try {
            DocumentFile doc = DocumentFile.fromTreeUri(context, treeUri);
            if (doc != null && doc.getName() != null && !doc.getName().trim().isEmpty()) {
                return doc.getName();
            }
        } catch (Exception ignored) {
        }
        String last = treeUri.getLastPathSegment();
        return last != null ? last : treeUri.toString();
    }

    /**
     * Thread-safe O(N) batch output saver supporting 100,000+ images:
     * - Queries existing filenames ONCE per bucket instead of rescanning on every saved image
     * - Synchronizes only microsecond bucket/name reservation so 2-3 workers write concurrently
     * - When enableSubfolderBucketing is true (>1,000 images), automatically partitions outputs into
     *   subfolders of 1,000 files each (e.g. Batch_YYYYMMDD_HHmm/001, 002...) to keep Android gallery
     *   and SAF/FUSE directories fast and responsive even at 100,000+ files
     */
    public static final class BatchSaveSession implements Closeable {
        private final Context context;
        @Nullable
        private final Uri customTreeUri;
        private final boolean bucketed;
        @Nullable
        private final String batchStamp;
        private final Object allocationLock = new Object();

        private int savedCounter;
        private int currentBucketIndex = -1;
        private Set<String> currentBucketNames = new HashSet<>();

        @Nullable
        private final DocumentFile safRootDir;
        @Nullable
        private final Uri safRootParentDocUri;
        @Nullable
        private final String safRootLabel;
        @Nullable
        private DocumentFile safBatchRootDir;
        @Nullable
        private Uri safBatchRootDocUri;
        @Nullable
        private DocumentFile activeSafBucketDir;
        @Nullable
        private Uri activeSafBucketDocUri;
        @Nullable
        private String activeBucketLabel;

        @Nullable
        private final File legacyBaseDir;
        @Nullable
        private File activeLegacyBucketDir;
        @Nullable
        private String activeMediaStoreRelativePath;

        private static final class SaveTarget {
            final String uniqueName;
            final String locationPrefix;
            @Nullable
            final DocumentFile safDir;
            @Nullable
            final Uri safParentDocUri;
            @Nullable
            final String mediaStoreRelPath;
            @Nullable
            final File legacyDir;

            SaveTarget(
                    String uniqueName,
                    String locationPrefix,
                    @Nullable DocumentFile safDir,
                    @Nullable Uri safParentDocUri,
                    @Nullable String mediaStoreRelPath,
                    @Nullable File legacyDir
            ) {
                this.uniqueName = uniqueName;
                this.locationPrefix = locationPrefix;
                this.safDir = safDir;
                this.safParentDocUri = safParentDocUri;
                this.mediaStoreRelPath = mediaStoreRelPath;
                this.legacyDir = legacyDir;
            }
        }

        private BatchSaveSession(
                Context context,
                @Nullable Uri customTreeUri,
                boolean bucketed,
                @Nullable String batchStamp,
                int initialAlreadySaved,
                Set<String> initialNames,
                @Nullable DocumentFile safRootDir,
                @Nullable Uri safRootParentDocUri,
                @Nullable String safRootLabel,
                @Nullable File legacyBaseDir
        ) {
            this.context = context.getApplicationContext();
            this.customTreeUri = customTreeUri;
            this.bucketed = bucketed;
            this.batchStamp = batchStamp;
            this.savedCounter = Math.max(0, initialAlreadySaved);
            this.currentBucketNames = initialNames;
            this.safRootDir = safRootDir;
            this.safRootParentDocUri = safRootParentDocUri;
            this.safRootLabel = safRootLabel;
            this.legacyBaseDir = legacyBaseDir;
            if (!bucketed) {
                this.currentBucketIndex = 0;
                this.activeSafBucketDir = safRootDir;
                this.activeSafBucketDocUri = safRootParentDocUri;
                this.activeBucketLabel = safRootLabel != null ? safRootLabel : "Pictures/" + DEFAULT_SUBFOLDER;
                this.activeLegacyBucketDir = legacyBaseDir;
                this.activeMediaStoreRelativePath = Environment.DIRECTORY_PICTURES + "/" + DEFAULT_SUBFOLDER + "/";
            }
        }

        private SaveTarget allocateTarget(String desiredFileName, CompressionConfig.OutputFormat fmt) throws IOException {
            synchronized (allocationLock) {
                if (bucketed) {
                    int desiredBucket = (savedCounter / SUBFOLDER_BUCKET_SIZE) + 1;
                    if (desiredBucket != currentBucketIndex) {
                        switchToBucketLocked(desiredBucket);
                    }
                }
                String uniqueName = PngFormatUtils.resolveUniqueFileName(desiredFileName, fmt.extension, currentBucketNames);
                currentBucketNames.add(uniqueName.toLowerCase(Locale.ROOT));
                savedCounter++;
                return new SaveTarget(
                        uniqueName,
                        activeBucketLabel != null ? activeBucketLabel : ("Pictures/" + DEFAULT_SUBFOLDER),
                        activeSafBucketDir,
                        activeSafBucketDocUri,
                        activeMediaStoreRelativePath,
                        activeLegacyBucketDir
                );
            }
        }

        private void switchToBucketLocked(int bucketNum) throws IOException {
            String bucketName = String.format(Locale.ROOT, "%03d", bucketNum);
            String stamp = (batchStamp != null && !batchStamp.isEmpty()) ? batchStamp : "Batch";
            currentBucketNames = new HashSet<>();

            if (customTreeUri != null) {
                if (safRootDir == null || !safRootDir.isDirectory() || !safRootDir.canWrite()) {
                    throw new IOException("Selected folder is no longer writable.");
                }
                if (safBatchRootDir == null) {
                    DocumentFile existingBatch = safRootDir.findFile(stamp);
                    safBatchRootDir = (existingBatch != null && existingBatch.isDirectory())
                            ? existingBatch
                            : safRootDir.createDirectory(stamp);
                    if (safBatchRootDir == null) {
                        throw new IOException("Could not create batch subfolder in selected folder.");
                    }
                    safBatchRootDocUri = safBatchRootDir.getUri();
                }
                DocumentFile existingBucket = safBatchRootDir.findFile(bucketName);
                activeSafBucketDir = (existingBucket != null && existingBucket.isDirectory())
                        ? existingBucket
                        : safBatchRootDir.createDirectory(bucketName);
                if (activeSafBucketDir == null) {
                    throw new IOException("Could not create bucket subfolder " + bucketName);
                }
                activeSafBucketDocUri = activeSafBucketDir.getUri();
                querySafChildrenNamesInto(context, customTreeUri, activeSafBucketDir, currentBucketNames);
                String rootLabel = safRootLabel != null ? safRootLabel : resolveCustomFolderLabel(context, customTreeUri);
                activeBucketLabel = rootLabel + "/" + stamp + "/" + bucketName;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                String relPath = Environment.DIRECTORY_PICTURES + "/" + DEFAULT_SUBFOLDER + "/" + stamp + "/" + bucketName + "/";
                activeMediaStoreRelativePath = relPath;
                currentBucketNames.addAll(queryMediaStoreNames(context.getContentResolver(), relPath));
                activeBucketLabel = "Pictures/" + DEFAULT_SUBFOLDER + "/" + stamp + "/" + bucketName;
            } else {
                if (legacyBaseDir == null) {
                    throw new IOException("Cannot create Pictures/Atomize folder.");
                }
                File bucketDir = new File(new File(legacyBaseDir, stamp), bucketName);
                if (!bucketDir.exists() && !bucketDir.mkdirs()) {
                    throw new IOException("Cannot create batch subfolder " + bucketDir.getName());
                }
                activeLegacyBucketDir = bucketDir;
                String[] children = bucketDir.list();
                if (children != null) {
                    for (String f : children) {
                        currentBucketNames.add(f.toLowerCase(Locale.ROOT));
                    }
                }
                activeBucketLabel = "Pictures/" + DEFAULT_SUBFOLDER + "/" + stamp + "/" + bucketName;
            }
            currentBucketIndex = bucketNum;
        }

        public SavedResult save(
                File compressedFile,
                String desiredFileName,
                CompressionConfig.OutputFormat format
        ) throws IOException {
            CompressionConfig.OutputFormat fmt = format != null ? format : CompressionConfig.OutputFormat.PNG;
            SaveTarget target = allocateTarget(desiredFileName, fmt);

            if (customTreeUri != null) {
                return saveToSaf(compressedFile, target, fmt);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return saveToMediaStore(compressedFile, target, fmt);
            }
            return saveToLegacy(compressedFile, target, fmt);
        }

        private SavedResult saveToSaf(
                File sourceFile,
                SaveTarget target,
                CompressionConfig.OutputFormat format
        ) throws IOException {
            ContentResolver resolver = context.getContentResolver();
            Uri outUri = null;
            DocumentFile outDoc = null;

            if (target.safParentDocUri != null) {
                try {
                    outUri = DocumentsContract.createDocument(resolver, target.safParentDocUri, format.mimeType, target.uniqueName);
                } catch (Exception ignored) {
                    outUri = null;
                }
            }
            if (outUri == null) {
                if (target.safDir == null || !target.safDir.isDirectory() || !target.safDir.canWrite()) {
                    throw new IOException("Selected folder is no longer writable.");
                }
                outDoc = target.safDir.createFile(format.mimeType, target.uniqueName);
                if (outDoc == null) {
                    throw new IOException("Could not create image file in selected folder.");
                }
                outUri = outDoc.getUri();
            }

            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = resolver.openOutputStream(outUri, "w")) {
                if (out == null) {
                    deleteSafUriQuietly(resolver, outUri, outDoc);
                    throw new IOException("Could not open output stream for selected folder.");
                }
                copyStream(in, out);
            } catch (IOException | SecurityException e) {
                deleteSafUriQuietly(resolver, outUri, outDoc);
                if (e instanceof IOException) throw (IOException) e;
                throw new IOException("Could not write to selected folder", e);
            }

            String actualName = (outDoc != null && outDoc.getName() != null) ? outDoc.getName() : target.uniqueName;
            return new SavedResult(outUri, actualName, target.locationPrefix + "/" + actualName);
        }

        private static void deleteSafUriQuietly(ContentResolver resolver, Uri uri, @Nullable DocumentFile doc) {
            try {
                if (doc != null) {
                    doc.delete();
                } else {
                    DocumentsContract.deleteDocument(resolver, uri);
                }
            } catch (Exception ignored) {
            }
        }

        private SavedResult saveToMediaStore(
                File sourceFile,
                SaveTarget target,
                CompressionConfig.OutputFormat format
        ) throws IOException {
            ContentResolver resolver = context.getContentResolver();
            String relativePath = target.mediaStoreRelPath != null
                    ? target.mediaStoreRelPath
                    : (Environment.DIRECTORY_PICTURES + "/" + DEFAULT_SUBFOLDER + "/");

            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, target.uniqueName);
            values.put(MediaStore.Images.Media.MIME_TYPE, format.mimeType);
            values.put(MediaStore.Images.Media.RELATIVE_PATH, relativePath);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);

            Uri itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (itemUri == null) {
                throw new IOException("MediaStore insert returned null.");
            }

            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = resolver.openOutputStream(itemUri, "w")) {
                if (out == null) {
                    resolver.delete(itemUri, null, null);
                    throw new IOException("Could not open MediaStore output stream.");
                }
                copyStream(in, out);
            } catch (IOException | SecurityException e) {
                try {
                    resolver.delete(itemUri, null, null);
                } catch (Exception ignored) {
                }
                if (e instanceof IOException) throw (IOException) e;
                throw new IOException("Could not write MediaStore file", e);
            }

            ContentValues publish = new ContentValues();
            publish.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(itemUri, publish, null, null);

            return new SavedResult(itemUri, target.uniqueName, target.locationPrefix + "/" + target.uniqueName);
        }

        private SavedResult saveToLegacy(
                File sourceFile,
                SaveTarget target,
                CompressionConfig.OutputFormat format
        ) throws IOException {
            File targetDir = target.legacyDir;
            if (targetDir == null || (!targetDir.exists() && !targetDir.mkdirs())) {
                throw new IOException("Cannot create Pictures/Atomize folder.");
            }
            File destFile = new File(targetDir, target.uniqueName);
            File tmpFile = new File(targetDir, target.uniqueName + ".tmp");
            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = new FileOutputStream(tmpFile)) {
                copyStream(in, out);
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                throw e;
            }
            if (!tmpFile.renameTo(destFile)) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                throw new IOException("Could not finalize saved image file.");
            }
            MediaScannerConnection.scanFile(
                    context,
                    new String[]{destFile.getAbsolutePath()},
                    new String[]{format.mimeType},
                    null
            );
            Uri shareUri = FileProvider.getUriForFile(
                    context,
                    context.getPackageName() + ".fileprovider",
                    destFile
            );
            return new SavedResult(shareUri, target.uniqueName, target.locationPrefix + "/" + target.uniqueName);
        }

        @Override
        public void close() {
            synchronized (allocationLock) {
                currentBucketNames.clear();
            }
        }
    }

    private static void querySafChildrenNamesInto(
            Context app,
            Uri treeUri,
            DocumentFile dir,
            Set<String> outNames
    ) {
        boolean queriedFast = false;
        try {
            String docId = DocumentsContract.getDocumentId(dir.getUri());
            if (docId != null && !docId.isEmpty()) {
                Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
                try (Cursor c = app.getContentResolver().query(
                        childrenUri,
                        new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                        null,
                        null,
                        null
                )) {
                    if (c != null) {
                        queriedFast = true;
                        int idx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                        while (c.moveToNext()) {
                            if (idx >= 0) {
                                String n = c.getString(idx);
                                if (n != null) {
                                    outNames.add(n.toLowerCase(Locale.ROOT));
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (!queriedFast) {
            for (DocumentFile child : dir.listFiles()) {
                String n = child.getName();
                if (n != null) {
                    outNames.add(n.toLowerCase(Locale.ROOT));
                }
            }
        }
    }

    public static BatchSaveSession openBatchSaveSession(Context context, @Nullable Uri customTreeUri) throws IOException {
        return openBatchSaveSession(context, customTreeUri, false, null, 0);
    }

    @SuppressWarnings("deprecation")
    public static BatchSaveSession openBatchSaveSession(
            Context context,
            @Nullable Uri customTreeUri,
            boolean enableSubfolderBucketing,
            @Nullable String batchFolderStamp,
            int initialAlreadySaved
    ) throws IOException {
        Context app = context.getApplicationContext();
        Set<String> existing = new HashSet<>();
        String stamp = (batchFolderStamp != null && !batchFolderStamp.isEmpty())
                ? batchFolderStamp
                : ("Batch_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(new Date()));

        if (customTreeUri != null) {
            DocumentFile dir = DocumentFile.fromTreeUri(app, customTreeUri);
            if (dir == null || !dir.isDirectory() || !dir.canWrite()) {
                throw new IOException("Selected folder is no longer writable.");
            }
            Uri parentDocUri = null;
            try {
                String docId = DocumentsContract.getTreeDocumentId(customTreeUri);
                if (docId != null && !docId.isEmpty()) {
                    parentDocUri = DocumentsContract.buildDocumentUriUsingTree(customTreeUri, docId);
                }
            } catch (Exception ignored) {
            }
            if (!enableSubfolderBucketing) {
                querySafChildrenNamesInto(app, customTreeUri, dir, existing);
            }
            String folderLabel = dir.getName() != null ? dir.getName() : resolveCustomFolderLabel(app, customTreeUri);
            return new BatchSaveSession(
                    app, customTreeUri, enableSubfolderBucketing, stamp, initialAlreadySaved,
                    existing, dir, parentDocUri, folderLabel, null
            );
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!enableSubfolderBucketing) {
                String relativePath = Environment.DIRECTORY_PICTURES + "/" + DEFAULT_SUBFOLDER + "/";
                existing.addAll(queryMediaStoreNames(app.getContentResolver(), relativePath));
            }
            return new BatchSaveSession(
                    app, null, enableSubfolderBucketing, stamp, initialAlreadySaved,
                    existing, null, null, null, null
            );
        }

        File picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        File targetDir = new File(picturesDir, DEFAULT_SUBFOLDER);
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw new IOException("Cannot create Pictures/Atomize folder.");
        }
        if (!enableSubfolderBucketing) {
            String[] children = targetDir.list();
            if (children != null) {
                for (String f : children) {
                    existing.add(f.toLowerCase(Locale.ROOT));
                }
            }
        }
        return new BatchSaveSession(
                app, null, enableSubfolderBucketing, stamp, initialAlreadySaved,
                existing, null, null, null, targetDir
        );
    }

    public static SavedResult saveCompressedOutput(
            Context context,
            File compressedFile,
            String desiredFileName,
            CompressionConfig.OutputFormat format,
            @Nullable Uri customTreeUri
    ) throws IOException {
        try (BatchSaveSession session = openBatchSaveSession(context, customTreeUri)) {
            return session.save(compressedFile, desiredFileName, format);
        }
    }

    private static Set<String> queryMediaStoreNames(ContentResolver resolver, String relativePath) {
        Set<String> names = new HashSet<>();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return names;
        }
        String[] proj = {MediaStore.Images.Media.DISPLAY_NAME};
        String sel = MediaStore.Images.Media.RELATIVE_PATH + "=? OR " + MediaStore.Images.Media.RELATIVE_PATH + "=?";
        String noTrailing = relativePath.endsWith("/") ? relativePath.substring(0, relativePath.length() - 1) : relativePath;
        try (Cursor c = resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                sel,
                new String[]{relativePath, noTrailing},
                null
        )) {
            if (c != null) {
                int idx = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
                while (c.moveToNext()) {
                    if (idx >= 0) {
                        String n = c.getString(idx);
                        if (n != null) {
                            names.add(n.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return names;
    }

    @Nullable
    public static Uri createBatchZipShareUri(Context context, List<PngTaskItem> items) throws IOException {
        return createBatchZipShareUri(context, items, null, null);
    }

    /**
     * Packages completed items into a single ZIP file inside private cache, streaming from either
     * cachedOutputPath or savedUri (when large-batch mode freed local cache files).
     */
    @Nullable
    public static Uri createBatchZipShareUri(
            Context context,
            List<PngTaskItem> items,
            @Nullable AtomicBoolean cancelFlag,
            @Nullable ZipProgressCallback progressCallback
    ) throws IOException {
        List<PngTaskItem> doneItems = new ArrayList<>();
        for (PngTaskItem it : items) {
            if (it.status == PngTaskItem.Status.DONE
                    && ((it.cachedOutputPath != null && new File(it.cachedOutputPath).isFile()) || it.savedUri != null)) {
                doneItems.add(it);
            }
        }
        if (doneItems.isEmpty()) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
        File zipFile = new File(getWorkOutputDir(context), "Atomize_Batch_" + stamp + ".zip");
        Set<String> usedNames = new HashSet<>();
        int writtenCount = 0;

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            zos.setLevel(Deflater.NO_COMPRESSION);
            byte[] buffer = new byte[32768];
            for (int i = 0; i < doneItems.size(); i++) {
                if (cancelFlag != null && cancelFlag.get()) {
                    throw new IOException("ZIP packaging cancelled.");
                }
                PngTaskItem it = doneItems.get(i);
                InputStream in = openDoneItemStream(resolver, it);
                if (in == null) {
                    continue;
                }
                try {
                    String desired = it.savedDisplayName != null ? it.savedDisplayName : it.originalName;
                    String ext = it.outputFormat != null ? it.outputFormat.extension : ".png";
                    String entryName = PngFormatUtils.resolveUniqueFileName(desired, ext, usedNames);
                    usedNames.add(entryName.toLowerCase(Locale.ROOT));
                    zos.putNextEntry(new ZipEntry(entryName));
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        zos.write(buffer, 0, n);
                    }
                    zos.closeEntry();
                    writtenCount++;
                } finally {
                    in.close();
                }
                if (progressCallback != null && (i % 10 == 0 || i == doneItems.size() - 1)) {
                    progressCallback.onProgress(i + 1, doneItems.size());
                }
            }
            zos.finish();
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            zipFile.delete();
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e.getMessage(), e);
        }

        if (writtenCount == 0) {
            //noinspection ResultOfMethodCallIgnored
            zipFile.delete();
            return null;
        }
        return FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", zipFile);
    }

    @Nullable
    private static InputStream openDoneItemStream(ContentResolver resolver, PngTaskItem it) {
        if (it.cachedOutputPath != null) {
            File f = new File(it.cachedOutputPath);
            if (f.isFile()) {
                try {
                    return new FileInputStream(f);
                } catch (IOException ignored) {
                }
            }
        }
        if (it.savedUri != null) {
            try {
                return resolver.openInputStream(it.savedUri);
            } catch (IOException | SecurityException ignored) {
            }
        }
        return null;
    }

    public static Uri getShareableUri(Context context, PngTaskItem item) {
        if (item.savedUri != null && "content".equalsIgnoreCase(item.savedUri.getScheme())) {
            return item.savedUri;
        }
        if (item.cachedOutputPath != null) {
            File f = new File(item.cachedOutputPath);
            if (f.isFile()) {
                return FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", f);
            }
        }
        return item.savedUri;
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[32768];
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
        }
        out.flush();
    }
}
