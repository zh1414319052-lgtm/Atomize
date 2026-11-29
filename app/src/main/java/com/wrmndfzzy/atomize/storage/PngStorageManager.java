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
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.documentfile.provider.DocumentFile;

import com.wrmndfzzy.atomize.engine.CompressionConfig;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.engine.PngPreProcessor;
import com.wrmndfzzy.atomize.model.PngTaskItem;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Handles content-URI staging (PNG / JPEG / WebP verified by magic bytes), whole-folder SAF
 * scanning, safe MediaStore/SAF saving for PNG & WebP, batch ZIP packing, and OOM-safe preview decoding.
 */
public final class PngStorageManager {

    private static final String DEFAULT_SUBFOLDER = "Atomize";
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

    /**
     * Scans a SAF folder tree (up to depth 2, maxFiles limit) for candidate image files.
     */
    public static List<Uri> scanFolderImageUris(Context context, Uri treeUri, int maxFiles) {
        List<Uri> out = new ArrayList<>();
        if (context == null || treeUri == null) {
            return out;
        }
        DocumentFile root = DocumentFile.fromTreeUri(context, treeUri);
        if (root == null || !root.isDirectory()) {
            return out;
        }
        scanRecursive(root, 0, Math.max(1, maxFiles), out);
        return out;
    }

    private static void scanRecursive(DocumentFile dir, int depth, int maxFiles, List<Uri> out) {
        if (depth > 2 || out.size() >= maxFiles) {
            return;
        }
        DocumentFile[] children = dir.listFiles();
        for (DocumentFile child : children) {
            if (out.size() >= maxFiles) {
                break;
            }
            if (child.isDirectory()) {
                scanRecursive(child, depth + 1, maxFiles, out);
            } else if (child.isFile() && child.canRead()) {
                String type = child.getType();
                String name = child.getName();
                String lower = name != null ? name.toLowerCase(Locale.ROOT) : "";
                boolean likelyImage = (type != null && type.startsWith("image/"))
                        || lower.endsWith(".png")
                        || lower.endsWith(".jpg")
                        || lower.endsWith(".jpeg")
                        || lower.endsWith(".webp");
                if (likelyImage) {
                    out.add(child.getUri());
                }
            }
        }
    }

    /**
     * Copies a user-selected content URI into private cache while strictly checking magic header
     * bytes (PNG / JPEG / WebP). Returns null if unreadable or unsupported.
     */
    @Nullable
    public static PngTaskItem stageInputUri(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        String rawName = queryDisplayName(resolver, uri);
        long id = ITEM_ID_SEQ.getAndIncrement();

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
            String ext = fmt == PngFormatUtils.SourceFormat.PNG ? ".png"
                    : (fmt == PngFormatUtils.SourceFormat.WEBP ? ".webp" : ".jpg");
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
        String ext = fmt == PngFormatUtils.SourceFormat.PNG ? ".png"
                : (fmt == PngFormatUtils.SourceFormat.WEBP ? ".webp" : ".jpg");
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

    private static boolean detectActualTransparency(String path, int width, int height) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(width, height, 256, 256);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap sample = BitmapFactory.decodeFile(path, opts);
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
        Bitmap bmp = BitmapFactory.decodeFile(path, opts);
        if (bmp != null && path.toLowerCase(Locale.ROOT).endsWith(".jpg")) {
            int rot = PngPreProcessor.readJpegExifRotationDegrees(f);
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (rotated != bmp) {
                    bmp.recycle();
                    bmp = rotated;
                }
            }
        }
        return bmp;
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
            String last = uri.getLastPathSegment();
            if (last != null) {
                int slash = Math.max(last.lastIndexOf('/'), last.lastIndexOf(':'));
                name = slash >= 0 ? last.substring(slash + 1) : last;
            }
        }
        return name != null ? name : "image.png";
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

    public static SavedResult saveCompressedOutput(
            Context context,
            File compressedFile,
            String desiredFileName,
            CompressionConfig.OutputFormat format,
            @Nullable Uri customTreeUri
    ) throws IOException {
        CompressionConfig.OutputFormat fmt = format != null ? format : CompressionConfig.OutputFormat.PNG;
        if (customTreeUri != null) {
            return saveToSafTree(context, compressedFile, desiredFileName, fmt, customTreeUri);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveToMediaStoreQPlus(context, compressedFile, desiredFileName, fmt);
        }
        return saveToLegacyPictures(context, compressedFile, desiredFileName, fmt);
    }

    private static SavedResult saveToSafTree(
            Context context,
            File sourceFile,
            String desiredFileName,
            CompressionConfig.OutputFormat format,
            Uri treeUri
    ) throws IOException {
        DocumentFile dir = DocumentFile.fromTreeUri(context, treeUri);
        if (dir == null || !dir.isDirectory() || !dir.canWrite()) {
            throw new IOException("Selected folder is no longer writable.");
        }
        Set<String> existing = new HashSet<>();
        for (DocumentFile child : dir.listFiles()) {
            String n = child.getName();
            if (n != null) {
                existing.add(n.toLowerCase(Locale.ROOT));
            }
        }
        String uniqueName = PngFormatUtils.resolveUniqueFileName(desiredFileName, format.extension, existing);
        DocumentFile outDoc = dir.createFile(format.mimeType, uniqueName);
        if (outDoc == null) {
            throw new IOException("Could not create image file in selected folder.");
        }
        try (InputStream in = new FileInputStream(sourceFile);
             OutputStream out = context.getContentResolver().openOutputStream(outDoc.getUri(), "w")) {
            if (out == null) {
                outDoc.delete();
                throw new IOException("Could not open output stream for selected folder.");
            }
            copyStream(in, out);
        } catch (IOException e) {
            outDoc.delete();
            throw e;
        }
        String actualName = outDoc.getName() != null ? outDoc.getName() : uniqueName;
        String folderLabel = dir.getName() != null ? dir.getName() : resolveCustomFolderLabel(context, treeUri);
        return new SavedResult(outDoc.getUri(), actualName, folderLabel + "/" + actualName);
    }

    private static SavedResult saveToMediaStoreQPlus(
            Context context,
            File sourceFile,
            String desiredFileName,
            CompressionConfig.OutputFormat format
    ) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String relativePath = Environment.DIRECTORY_PICTURES + "/" + DEFAULT_SUBFOLDER + "/";
        Set<String> existing = queryMediaStoreNames(resolver, relativePath);
        String uniqueName = PngFormatUtils.resolveUniqueFileName(desiredFileName, format.extension, existing);

        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, uniqueName);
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
                throw new IOException("Could not open MediaStore output stream.");
            }
            copyStream(in, out);
        } catch (IOException e) {
            resolver.delete(itemUri, null, null);
            throw e;
        }

        ContentValues publish = new ContentValues();
        publish.put(MediaStore.Images.Media.IS_PENDING, 0);
        resolver.update(itemUri, publish, null, null);

        String actualName = queryDisplayName(resolver, itemUri);
        return new SavedResult(itemUri, actualName, "Pictures/" + DEFAULT_SUBFOLDER + "/" + actualName);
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

    @SuppressWarnings("deprecation")
    private static SavedResult saveToLegacyPictures(
            Context context,
            File sourceFile,
            String desiredFileName,
            CompressionConfig.OutputFormat format
    ) throws IOException {
        File picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        File targetDir = new File(picturesDir, DEFAULT_SUBFOLDER);
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw new IOException("Cannot create Pictures/Atomize folder.");
        }
        Set<String> existing = new HashSet<>();
        File[] children = targetDir.listFiles();
        if (children != null) {
            for (File f : children) {
                existing.add(f.getName().toLowerCase(Locale.ROOT));
            }
        }
        String uniqueName = PngFormatUtils.resolveUniqueFileName(desiredFileName, format.extension, existing);
        File destFile = new File(targetDir, uniqueName);
        File tmpFile = new File(targetDir, uniqueName + ".tmp");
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
                context.getApplicationContext(),
                new String[]{destFile.getAbsolutePath()},
                new String[]{format.mimeType},
                null
        );
        Uri shareUri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + ".fileprovider",
                destFile
        );
        return new SavedResult(shareUri, uniqueName, "Pictures/" + DEFAULT_SUBFOLDER + "/" + uniqueName);
    }

    /**
     * Packages all completed items in the current batch into a single ZIP file inside private cache
     * and returns a FileProvider content URI ready for sharing.
     */
    @Nullable
    public static Uri createBatchZipShareUri(Context context, List<PngTaskItem> items) throws IOException {
        List<PngTaskItem> doneItems = new ArrayList<>();
        for (PngTaskItem it : items) {
            if (it.status == PngTaskItem.Status.DONE && it.cachedOutputPath != null) {
                File f = new File(it.cachedOutputPath);
                if (f.isFile()) {
                    doneItems.add(it);
                }
            }
        }
        if (doneItems.isEmpty()) {
            return null;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
        File zipFile = new File(getWorkOutputDir(context), "Atomize_Batch_" + stamp + ".zip");
        Set<String> usedNames = new HashSet<>();

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            zos.setLevel(Deflater.NO_COMPRESSION);
            for (PngTaskItem it : doneItems) {
                File src = new File(it.cachedOutputPath);
                String desired = it.savedDisplayName != null ? it.savedDisplayName : it.originalName;
                String ext = it.outputFormat != null ? it.outputFormat.extension : ".png";
                String entryName = PngFormatUtils.resolveUniqueFileName(desired, ext, usedNames);
                usedNames.add(entryName.toLowerCase(Locale.ROOT));
                zos.putNextEntry(new ZipEntry(entryName));
                try (FileInputStream in = new FileInputStream(src)) {
                    copyStream(in, zos);
                }
                zos.closeEntry();
            }
            zos.finish();
        }
        return FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", zipFile);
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
