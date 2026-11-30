package com.wrmndfzzy.atomize.engine;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.os.Build;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * Handles multi-format image decoding (PNG / JPEG with EXIF rotation / WebP),
 * transparent-edge trimming with optional margin, proportional max-edge resizing,
 * WebP lossy/lossless encoding, and dominant swatch extraction for non-PNG outputs.
 */
public final class PngPreProcessor {

    private PngPreProcessor() {
    }

    public static final class PreparedImage {
        public final File pngInputFile;
        public final boolean isTempFile;
        public final int width;
        public final int height;
        public final boolean transformed;
        @Nullable
        public final float[] trimmedNormalizedRect;

        public PreparedImage(
                File pngInputFile,
                boolean isTempFile,
                int width,
                int height,
                boolean transformed,
                @Nullable float[] trimmedNormalizedRect
        ) {
            this.pngInputFile = pngInputFile;
            this.isTempFile = isTempFile;
            this.width = width;
            this.height = height;
            this.transformed = transformed;
            this.trimmedNormalizedRect = trimmedNormalizedRect;
        }
    }

    public static final class WebpEncodeResult {
        public final int statusCode;
        public final int width;
        public final int height;
        public final int qualityUsed;
        public final boolean targetUnreachable;
        @Nullable
        public final int[] topSwatches;
        @Nullable
        public final float[] trimmedNormalizedRect;

        public WebpEncodeResult(
                int statusCode,
                int width,
                int height,
                int qualityUsed,
                boolean targetUnreachable,
                @Nullable int[] topSwatches,
                @Nullable float[] trimmedNormalizedRect
        ) {
            this.statusCode = statusCode;
            this.width = width;
            this.height = height;
            this.qualityUsed = qualityUsed;
            this.targetUnreachable = targetUnreachable;
            this.topSwatches = topSwatches;
            this.trimmedNormalizedRect = trimmedNormalizedRect;
        }
    }

    private static final class DecodedTransform {
        final Bitmap bitmap;
        @Nullable
        final float[] trimmedNormalizedRect;

        DecodedTransform(Bitmap bitmap, @Nullable float[] trimmedNormalizedRect) {
            this.bitmap = bitmap;
            this.trimmedNormalizedRect = trimmedNormalizedRect;
        }
    }

    /**
     * Prepares a clean PNG input file for native libimagequant if the source is JPEG/WebP,
     * or if trimTransparent / maxEdgePx modifies pixel geometry. Otherwise returns original PNG directly.
     */
    public static PreparedImage prepareForPngQuant(
            File sourceFile,
            PngFormatUtils.SourceFormat sourceFormat,
            int origWidth,
            int origHeight,
            CompressionConfig config,
            File tempPngFile
    ) throws IOException {
        boolean needsDecode = (sourceFormat != PngFormatUtils.SourceFormat.PNG)
                || config.trimTransparent
                || (config.maxEdgePx > 0 && Math.max(origWidth, origHeight) > config.maxEdgePx);

        if (!needsDecode) {
            return new PreparedImage(sourceFile, false, origWidth, origHeight, false, null);
        }

        DecodedTransform dt = decodeAndTransform(sourceFile, sourceFormat, config);
        if (dt == null || dt.bitmap == null) {
            throw new IOException("Unable to decode image for preprocessing");
        }
        Bitmap bmp = dt.bitmap;
        try {
            int outW = bmp.getWidth();
            int outH = bmp.getHeight();
            boolean changed = (outW != origWidth || outH != origHeight || sourceFormat != PngFormatUtils.SourceFormat.PNG);
            try (FileOutputStream fos = new FileOutputStream(tempPngFile)) {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    throw new IOException("Failed to serialize preprocessed PNG");
                }
                fos.flush();
            }
            return new PreparedImage(tempPngFile, true, outW, outH, changed, dt.trimmedNormalizedRect);
        } finally {
            bmp.recycle();
        }
    }

    /**
     * Encodes an input image (after optional trim/resize) directly to WebP (Lossy or Lossless),
     * supporting optional target-file-size binary search for WebP Lossy.
     */
    public static WebpEncodeResult encodeToWebp(
            File sourceFile,
            PngFormatUtils.SourceFormat sourceFormat,
            long originalBytes,
            CompressionConfig config,
            File outputFile,
            @Nullable NativePngQuant.ProgressCallback callback
    ) throws IOException {
        if (callback != null && !callback.onProgress(8)) {
            return new WebpEncodeResult(NativePngQuant.CANCELLED, 0, 0, 0, false, null, null);
        }
        DecodedTransform dt = decodeAndTransform(sourceFile, sourceFormat, config);
        if (dt == null || dt.bitmap == null) {
            return new WebpEncodeResult(NativePngQuant.ERR_DECODE_PNG, 0, 0, 0, false, null, null);
        }
        Bitmap bmp = dt.bitmap;
        float[] trimNorm = dt.trimmedNormalizedRect;
        try {
            int outW = bmp.getWidth();
            int outH = bmp.getHeight();
            if (callback != null && !callback.onProgress(28)) {
                return new WebpEncodeResult(NativePngQuant.CANCELLED, outW, outH, 0, false, null, trimNorm);
            }

            boolean lossless = (config.outputFormat == CompressionConfig.OutputFormat.WEBP_LOSSLESS);
            int[] swatches = extractSwatchesFromBitmap(bmp);

            if (lossless || config.targetMaxBytes <= 0) {
                int q = lossless ? 100 : config.maxQuality;
                writeWebpBitmap(bmp, lossless, q, outputFile);
                if (callback != null && !callback.onProgress(95)) {
                    //noinspection ResultOfMethodCallIgnored
                    outputFile.delete();
                    return new WebpEncodeResult(NativePngQuant.CANCELLED, outW, outH, q, false, null, trimNorm);
                }
                boolean transformed = (sourceFormat != PngFormatUtils.SourceFormat.WEBP)
                        || config.trimTransparent || config.maxEdgePx > 0;
                if (config.skipIfLarger && !transformed && outputFile.length() >= originalBytes) {
                    //noinspection ResultOfMethodCallIgnored
                    outputFile.delete();
                    return new WebpEncodeResult(NativePngQuant.SKIPPED_LARGER, outW, outH, q, false, swatches, trimNorm);
                }
                if (callback != null) callback.onProgress(100);
                return new WebpEncodeResult(NativePngQuant.OK, outW, outH, q, false, swatches, trimNorm);
            }

            // Target-size binary search for WebP Lossy (quality 15..92)
            File bestFile = new File(outputFile.getParentFile(), outputFile.getName() + ".best");
            File trialFile = new File(outputFile.getParentFile(), outputFile.getName() + ".trial");
            int low = 15;
            int high = 92;
            int bestQ = -1;
            long smallestSize = Long.MAX_VALUE;
            int smallestQ = 15;

            for (int step = 0; step < 5 && low <= high; step++) {
                if (callback != null && !callback.onProgress(30 + step * 12)) {
                    //noinspection ResultOfMethodCallIgnored
                    bestFile.delete();
                    //noinspection ResultOfMethodCallIgnored
                    trialFile.delete();
                    return new WebpEncodeResult(NativePngQuant.CANCELLED, outW, outH, 0, false, null, trimNorm);
                }
                int mid = (low + high + 1) / 2;
                writeWebpBitmap(bmp, false, mid, trialFile);
                long sz = trialFile.length();
                if (sz < smallestSize) {
                    smallestSize = sz;
                    smallestQ = mid;
                }
                if (sz <= config.targetMaxBytes) {
                    bestQ = mid;
                    replaceFile(trialFile, bestFile);
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }

            boolean unreachable = false;
            int chosenQ;
            if (bestQ >= 0 && bestFile.isFile()) {
                chosenQ = bestQ;
                replaceFile(bestFile, outputFile);
                //noinspection ResultOfMethodCallIgnored
                trialFile.delete();
            } else {
                unreachable = true;
                chosenQ = 15;
                writeWebpBitmap(bmp, false, 15, outputFile);
                //noinspection ResultOfMethodCallIgnored
                bestFile.delete();
                //noinspection ResultOfMethodCallIgnored
                trialFile.delete();
            }
            if (callback != null) callback.onProgress(100);
            return new WebpEncodeResult(NativePngQuant.OK, outW, outH, chosenQ, unreachable, swatches, trimNorm);
        } finally {
            bmp.recycle();
        }
    }

    @SuppressWarnings("deprecation")
    private static void writeWebpBitmap(Bitmap bmp, boolean lossless, int quality, File dest) throws IOException {
        Bitmap.CompressFormat fmt;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            fmt = lossless ? Bitmap.CompressFormat.WEBP_LOSSLESS : Bitmap.CompressFormat.WEBP_LOSSY;
        } else {
            fmt = Bitmap.CompressFormat.WEBP;
        }
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            if (!bmp.compress(fmt, Math.max(0, Math.min(100, quality)), fos)) {
                throw new IOException("WebP bitmap compress failed");
            }
            fos.flush();
        }
    }

    private static void replaceFile(File src, File dst) throws IOException {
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

    /** Upper pixel guard for Java Bitmap ARGB_8888 decoding (~192 MB) to prevent OOM on giant images */
    private static final long MAX_JAVA_DECODE_PIXELS = 48_000_000L;

    @Nullable
    private static DecodedTransform decodeAndTransform(
            File sourceFile,
            PngFormatUtils.SourceFormat sourceFormat,
            CompressionConfig config
    ) {
        BitmapFactory.Options decodeBounds = new BitmapFactory.Options();
        decodeBounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(sourceFile.getAbsolutePath(), decodeBounds);
        if (decodeBounds.outWidth <= 0 || decodeBounds.outHeight <= 0) {
            return null;
        }

        int sampleSize = 1;
        long totalPixels = (long) decodeBounds.outWidth * (long) decodeBounds.outHeight;
        while ((totalPixels / ((long) sampleSize * (long) sampleSize)) > MAX_JAVA_DECODE_PIXELS) {
            sampleSize *= 2;
        }
        if (config.maxEdgePx > 0 && !config.trimTransparent) {
            int maxDim = Math.max(decodeBounds.outWidth, decodeBounds.outHeight);
            while ((maxDim / (sampleSize * 2)) >= config.maxEdgePx) {
                sampleSize *= 2;
            }
        }

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = Math.max(1, sampleSize);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        opts.inPremultiplied = true;
        Bitmap current;
        try {
            current = BitmapFactory.decodeFile(sourceFile.getAbsolutePath(), opts);
        } catch (OutOfMemoryError oom) {
            opts.inSampleSize = Math.max(2, opts.inSampleSize * 2);
            current = BitmapFactory.decodeFile(sourceFile.getAbsolutePath(), opts);
        }
        if (current == null) {
            return null;
        }
        if (current.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap copy = current.copy(Bitmap.Config.ARGB_8888, false);
            current.recycle();
            if (copy == null) return null;
            current = copy;
        }

        // Apply EXIF rotation for JPEGs so camera photos stay upright
        if (sourceFormat == PngFormatUtils.SourceFormat.JPEG) {
            int rotation = readJpegExifRotationDegrees(sourceFile);
            if (rotation != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotation);
                Bitmap rotated = Bitmap.createBitmap(current, 0, 0, current.getWidth(), current.getHeight(), m, true);
                if (rotated != current) {
                    current.recycle();
                    current = rotated;
                }
            }
        }

        float[] trimNorm = null;

        // 1. Optional trim transparent padding
        if (config.trimTransparent && current.hasAlpha()) {
            int w = current.getWidth();
            int h = current.getHeight();
            int[] pixels = new int[w * h];
            current.getPixels(pixels, 0, w, 0, 0, w, h);
            int[] bounds = PngFormatUtils.computeTrimBounds(pixels, w, h, config.trimMarginPx);
            if (bounds != null) {
                trimNorm = new float[]{
                        bounds[0] / (float) w,
                        bounds[1] / (float) h,
                        (bounds[0] + bounds[2]) / (float) w,
                        (bounds[1] + bounds[3]) / (float) h
                };
                Bitmap cropped = Bitmap.createBitmap(current, bounds[0], bounds[1], bounds[2], bounds[3]);
                if (cropped != current) {
                    current.recycle();
                    current = cropped;
                }
            }
        }

        // 2. Optional max-edge proportional resize
        if (config.maxEdgePx > 0) {
            int[] dims = PngFormatUtils.computeScaledDimensions(current.getWidth(), current.getHeight(), config.maxEdgePx);
            if (dims[0] != current.getWidth() || dims[1] != current.getHeight()) {
                Bitmap scaled = Bitmap.createScaledBitmap(current, dims[0], dims[1], true);
                if (scaled != current) {
                    current.recycle();
                    current = scaled;
                }
            }
        }
        return new DecodedTransform(current, trimNorm);
    }

    /**
     * Fast dominant swatch extractor (5-bit RGB quantized histogram) for WebP telemetry bar.
     */
    private static int[] extractSwatchesFromBitmap(Bitmap bmp) {
        int sw = Math.min(64, bmp.getWidth());
        int sh = Math.min(64, bmp.getHeight());
        Bitmap sample = (bmp.getWidth() > 64 || bmp.getHeight() > 64)
                ? Bitmap.createScaledBitmap(bmp, sw, sh, true)
                : bmp;
        try {
            int[] pixels = new int[sw * sh];
            sample.getPixels(pixels, 0, sw, 0, 0, sw, sh);
            // 4-bit per channel bucket (4096 buckets)
            int[] counts = new int[4096];
            long[] sumR = new long[4096];
            long[] sumG = new long[4096];
            long[] sumB = new long[4096];
            for (int px : pixels) {
                int a = (px >>> 24) & 0xFF;
                if (a < 32) continue;
                int r = (px >>> 16) & 0xFF;
                int g = (px >>> 8) & 0xFF;
                int b = px & 0xFF;
                int bucket = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
                counts[bucket]++;
                sumR[bucket] += r;
                sumG[bucket] += g;
                sumB[bucket] += b;
            }
            int[] top = new int[8];
            int filled = 0;
            for (int k = 0; k < 8; k++) {
                int best = -1;
                int bestCount = 0;
                for (int i = 0; i < 4096; i++) {
                    if (counts[i] > bestCount) {
                        bestCount = counts[i];
                        best = i;
                    }
                }
                if (best < 0) break;
                int r = (int) (sumR[best] / bestCount);
                int g = (int) (sumG[best] / bestCount);
                int b = (int) (sumB[best] / bestCount);
                top[filled++] = 0xFF000000 | (r << 16) | (g << 8) | b;
                counts[best] = 0;
            }
            return Arrays.copyOf(top, filled);
        } finally {
            if (sample != bmp) {
                sample.recycle();
            }
        }
    }

    /**
     * Minimal dependency-free JPEG EXIF Orientation reader (returns 0, 90, 180, or 270).
     */
    public static int readJpegExifRotationDegrees(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[65536];
            int len = in.read(buf);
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
                    if (ifd + 2 > len) return 0;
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
        } catch (Exception ignored) {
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
}
