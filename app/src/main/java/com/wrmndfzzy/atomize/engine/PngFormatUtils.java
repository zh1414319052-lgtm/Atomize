package com.wrmndfzzy.atomize.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure utilities for image header magic verification (PNG / JPEG / WebP), safe output filename
 * normalization, collision-free naming, transparent trim bounds, proportional resize math,
 * and localized byte/savings formatting.
 */
public final class PngFormatUtils {

    public enum SourceFormat {
        PNG("PNG"),
        JPEG("JPG"),
        WEBP("WebP"),
        UNKNOWN("?");

        public final String badge;

        SourceFormat(String badge) {
            this.badge = badge;
        }
    }

    private static final byte[] PNG_SIGNATURE = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final AtomicLong FALLBACK_NAME_SEQ = new AtomicLong(1L);

    private PngFormatUtils() {
    }

    /**
     * Fast non-I/O format hint from display name or MIME type for lazy large-batch enqueueing.
     * Actual compression always re-verifies real magic header bytes.
     */
    public static SourceFormat guessFormatFromNameOrMime(String displayName, String mimeType) {
        if (mimeType != null) {
            String m = mimeType.trim().toLowerCase(Locale.ROOT);
            if ("image/png".equals(m)) return SourceFormat.PNG;
            if ("image/jpeg".equals(m) || "image/jpg".equals(m)) return SourceFormat.JPEG;
            if ("image/webp".equals(m)) return SourceFormat.WEBP;
        }
        if (displayName != null) {
            String lower = displayName.trim().toLowerCase(Locale.ROOT);
            if (lower.endsWith(".png")) return SourceFormat.PNG;
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return SourceFormat.JPEG;
            if (lower.endsWith(".webp")) return SourceFormat.WEBP;
        }
        return SourceFormat.UNKNOWN;
    }

    public static boolean hasPngHeader(byte[] headerBytes, int length) {
        if (headerBytes == null || length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (headerBytes[i] != PNG_SIGNATURE[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Strictly verifies PNG, JPEG, or WebP from real leading magic bytes (first 12 bytes).
     */
    public static SourceFormat detectImageFormat(byte[] headerBytes, int length) {
        if (headerBytes == null || length < 3) {
            return SourceFormat.UNKNOWN;
        }
        if (hasPngHeader(headerBytes, length)) {
            return SourceFormat.PNG;
        }
        if ((headerBytes[0] & 0xFF) == 0xFF
                && (headerBytes[1] & 0xFF) == 0xD8
                && (headerBytes[2] & 0xFF) == 0xFF) {
            return SourceFormat.JPEG;
        }
        if (length >= 12
                && headerBytes[0] == 'R' && headerBytes[1] == 'I'
                && headerBytes[2] == 'F' && headerBytes[3] == 'F'
                && headerBytes[8] == 'W' && headerBytes[9] == 'E'
                && headerBytes[10] == 'B' && headerBytes[11] == 'P') {
            return SourceFormat.WEBP;
        }
        return SourceFormat.UNKNOWN;
    }

    public static boolean isPngStream(InputStream in) throws IOException {
        if (in == null) {
            return false;
        }
        byte[] buf = new byte[PNG_SIGNATURE.length];
        int readTotal = 0;
        while (readTotal < buf.length) {
            int n = in.read(buf, readTotal, buf.length - readTotal);
            if (n < 0) {
                break;
            }
            readTotal += n;
        }
        return hasPngHeader(buf, readTotal);
    }

    public static boolean isPngFile(File file) {
        if (file == null || !file.isFile() || file.length() < PNG_SIGNATURE.length) {
            return false;
        }
        try (InputStream in = new FileInputStream(file)) {
            return isPngStream(in);
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean hasIllegalPathChars(String rawName) {
        if (rawName == null) {
            return true;
        }
        String trimmed = rawName.trim();
        if (trimmed.isEmpty() || ".".equals(trimmed) || "..".equals(trimmed)) {
            return true;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '/' || c == '\\' || c == '\0' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                return true;
            }
        }
        return false;
    }

    public static String normalizePngFileName(String rawName, String fallbackBase) {
        return normalizeOutputFileName(rawName, fallbackBase, ".png");
    }

    public static String normalizeOutputFileName(String rawName, String fallbackBase, String targetExt) {
        String ext = (targetExt == null || targetExt.trim().isEmpty()) ? ".png" : targetExt.trim().toLowerCase(Locale.ROOT);
        if (!ext.startsWith(".")) {
            ext = "." + ext;
        }
        String candidate = rawName == null ? "" : rawName.trim();
        if (candidate.isEmpty()) {
            candidate = (fallbackBase == null || fallbackBase.trim().isEmpty())
                    ? "atomized"
                    : fallbackBase.trim();
        }
        StringBuilder sb = new StringBuilder(candidate.length());
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c == '/' || c == '\\' || c == '\0' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String sanitized = sb.toString().trim();
        if (ext.equalsIgnoreCase(sanitized) || ".png".equalsIgnoreCase(sanitized)
                || ".webp".equalsIgnoreCase(sanitized) || ".jpg".equalsIgnoreCase(sanitized)
                || ".jpeg".equalsIgnoreCase(sanitized)) {
            return "atomized" + ext;
        }
        while (sanitized.startsWith(".")) {
            sanitized = sanitized.substring(1);
        }
        if (sanitized.isEmpty()) {
            sanitized = "atomized";
        }
        String lower = sanitized.toLowerCase(Locale.ROOT);
        String[] knownExts = new String[]{".png", ".webp", ".jpeg", ".jpg"};
        for (String known : knownExts) {
            if (lower.endsWith(known)) {
                String stem = sanitized.substring(0, sanitized.length() - known.length());
                if (stem.trim().isEmpty()) {
                    return "atomized" + ext;
                }
                return stem + ext;
            }
        }
        return sanitized + ext;
    }

    public static String resolveUniqueFileName(String desiredName, Set<String> existingLowerCaseNames) {
        return resolveUniqueFileName(desiredName, ".png", existingLowerCaseNames);
    }

    public static String resolveUniqueFileName(String desiredName, String targetExt, Set<String> existingLowerCaseNames) {
        String ext = (targetExt == null || targetExt.trim().isEmpty()) ? ".png" : targetExt.trim().toLowerCase(Locale.ROOT);
        if (!ext.startsWith(".")) {
            ext = "." + ext;
        }
        String normalized = normalizeOutputFileName(desiredName, "atomized", ext);
        if (existingLowerCaseNames == null || !existingLowerCaseNames.contains(normalized.toLowerCase(Locale.ROOT))) {
            return normalized;
        }
        String base = normalized.substring(0, normalized.length() - ext.length());
        String candidate = base + "_atomized" + ext;
        if (!existingLowerCaseNames.contains(candidate.toLowerCase(Locale.ROOT))) {
            return candidate;
        }
        String baseLower = base.toLowerCase(Locale.ROOT);
        String prefixLower = baseLower + "_atomized_";
        if (!existingLowerCaseNames.contains(prefixLower + "2" + ext)) {
            return base + "_atomized_2" + ext;
        }
        // Exponential galloping + binary search: O(log N) even for 100,000+ identical filenames
        int low = 2;
        int high = 4;
        while (high < 1_000_000 && existingLowerCaseNames.contains(prefixLower + high + ext)) {
            low = high;
            high = Math.min(1_000_000, high * 2);
        }
        if (!existingLowerCaseNames.contains(prefixLower + high + ext)) {
            int left = low + 1;
            int right = high;
            while (left < right) {
                int mid = left + ((right - left) >>> 1);
                if (existingLowerCaseNames.contains(prefixLower + mid + ext)) {
                    left = mid + 1;
                } else {
                    right = mid;
                }
            }
            return base + "_atomized_" + left + ext;
        }
        return base + "_" + System.currentTimeMillis() + "_" + FALLBACK_NAME_SEQ.getAndIncrement() + ext;
    }

    /**
     * Computes tight bounding box around non-transparent pixels (alpha > 0) expanded by marginPx.
     * Returns [left, top, width, height], or null if no cropping is needed (or image is fully empty).
     */
    public static int[] computeTrimBounds(int[] argbPixels, int width, int height, int marginPx) {
        if (argbPixels == null || width <= 0 || height <= 0 || argbPixels.length < width * height) {
            return null;
        }
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int alpha = (argbPixels[row + x] >>> 24) & 0xFF;
                if (alpha > 0) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return null; // Fully transparent image: keep untouched safely
        }
        int pad = Math.max(0, marginPx);
        int left = Math.max(0, minX - pad);
        int top = Math.max(0, minY - pad);
        int right = Math.min(width - 1, maxX + pad);
        int bottom = Math.min(height - 1, maxY + pad);
        int newW = right - left + 1;
        int newH = bottom - top + 1;
        if (left == 0 && top == 0 && newW == width && newH == height) {
            return null;
        }
        return new int[]{left, top, newW, newH};
    }

    /**
     * Computes proportional scaled dimensions fitting inside maxEdgePx, or returns original [w, h] if already within limit.
     */
    public static int[] computeScaledDimensions(int width, int height, int maxEdgePx) {
        if (width <= 0 || height <= 0 || maxEdgePx <= 0) {
            return new int[]{width, height};
        }
        int longest = Math.max(width, height);
        if (longest <= maxEdgePx) {
            return new int[]{width, height};
        }
        double scale = (double) maxEdgePx / (double) longest;
        int newW = Math.max(1, (int) Math.round(width * scale));
        int newH = Math.max(1, (int) Math.round(height * scale));
        return new int[]{newW, newH};
    }

    public static double calculateSavingsPercent(long originalBytes, long compressedBytes) {
        if (originalBytes <= 0 || compressedBytes >= originalBytes) {
            return 0.0;
        }
        return ((double) (originalBytes - compressedBytes) * 100.0) / (double) originalBytes;
    }

    public static String formatFileSize(long bytes, Locale locale) {
        Locale loc = locale != null ? locale : Locale.ENGLISH;
        if (bytes < 0) {
            return "0 B";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(loc, kb >= 100.0 ? "%.0f KB" : "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(loc, "%.2f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(loc, "%.2f GB", gb);
    }

    /**
     * Chooses adaptive worker concurrency (1–3) for batch compression based on remaining count,
     * CPU cores, and JVM max heap so 100,000+ batches speed up safely without risking OOM.
     */
    public static int computeBatchWorkerCount(int itemCount, int availableCpus, long maxHeapBytes) {
        if (itemCount <= 2) {
            return 1;
        }
        long maxHeapMb = maxHeapBytes / (1024L * 1024L);
        if (availableCpus >= 4 && maxHeapMb >= 256L) {
            return 3;
        }
        if (availableCpus >= 2 && maxHeapMb >= 128L) {
            return 2;
        }
        return 1;
    }
}
