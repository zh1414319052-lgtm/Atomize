package com.wrmndfzzy.atomize.storage;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-offline local JSON history & cumulative savings tracker stored in app-private filesDir.
 */
public final class HistoryStore {

    private static final String FILE_NAME = "atomize_history_v1.json";
    private static final int MAX_ENTRIES = 100;

    public static final class HistoryEntry {
        public final long timestampMs;
        public final String fileName;
        public final String sourceFormat;
        public final String outputFormat;
        public final long originalBytes;
        public final long compressedBytes;
        public final int origWidth;
        public final int origHeight;
        public final int outWidth;
        public final int outHeight;
        public final int actualColors;
        public final long durationMs;
        @Nullable
        public final String savedUri;
        public final String savedLocationLabel;
        public final int[] swatches;

        public HistoryEntry(
                long timestampMs,
                String fileName,
                String sourceFormat,
                String outputFormat,
                long originalBytes,
                long compressedBytes,
                int origWidth,
                int origHeight,
                int outWidth,
                int outHeight,
                int actualColors,
                long durationMs,
                @Nullable String savedUri,
                String savedLocationLabel,
                int[] swatches
        ) {
            this.timestampMs = timestampMs;
            this.fileName = fileName != null ? fileName : "";
            this.sourceFormat = sourceFormat != null ? sourceFormat : "PNG";
            this.outputFormat = outputFormat != null ? outputFormat : "PNG";
            this.originalBytes = Math.max(0L, originalBytes);
            this.compressedBytes = Math.max(0L, compressedBytes);
            this.origWidth = origWidth;
            this.origHeight = origHeight;
            this.outWidth = outWidth;
            this.outHeight = outHeight;
            this.actualColors = actualColors;
            this.durationMs = Math.max(0L, durationMs);
            this.savedUri = savedUri;
            this.savedLocationLabel = savedLocationLabel != null ? savedLocationLabel : "";
            this.swatches = swatches != null ? swatches.clone() : new int[0];
        }
    }

    public static final class HistorySnapshot {
        public final long totalFiles;
        public final long totalOriginalBytes;
        public final long totalCompressedBytes;
        public final List<HistoryEntry> entries;

        public HistorySnapshot(long totalFiles, long totalOriginalBytes, long totalCompressedBytes, List<HistoryEntry> entries) {
            this.totalFiles = totalFiles;
            this.totalOriginalBytes = totalOriginalBytes;
            this.totalCompressedBytes = totalCompressedBytes;
            this.entries = Collections.unmodifiableList(entries);
        }

        public long getTotalSavedBytes() {
            return Math.max(0L, totalOriginalBytes - totalCompressedBytes);
        }
    }

    private final File storageFile;

    public HistoryStore(File storageFile) {
        this.storageFile = storageFile;
    }

    public static HistoryStore fromContext(Context context) {
        return new HistoryStore(new File(context.getApplicationContext().getFilesDir(), FILE_NAME));
    }

    public synchronized HistorySnapshot load() {
        if (!storageFile.isFile()) {
            return new HistorySnapshot(0L, 0L, 0L, new ArrayList<>());
        }
        try {
            String raw = readFileUtf8(storageFile);
            JSONObject root = new JSONObject(raw);
            long totalFiles = root.optLong("totalFiles", 0L);
            long totalOrig = root.optLong("totalOriginalBytes", 0L);
            long totalComp = root.optLong("totalCompressedBytes", 0L);
            JSONArray arr = root.optJSONArray("entries");
            List<HistoryEntry> list = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    JSONArray swArr = o.optJSONArray("swatches");
                    int[] swatches = new int[swArr != null ? swArr.length() : 0];
                    if (swArr != null) {
                        for (int j = 0; j < swArr.length(); j++) {
                            swatches[j] = swArr.optInt(j, 0);
                        }
                    }
                    String uri = o.optString("savedUri", "");
                    list.add(new HistoryEntry(
                            o.optLong("timestampMs", 0L),
                            o.optString("fileName", ""),
                            o.optString("sourceFormat", "PNG"),
                            o.optString("outputFormat", "PNG"),
                            o.optLong("originalBytes", 0L),
                            o.optLong("compressedBytes", 0L),
                            o.optInt("origWidth", 0),
                            o.optInt("origHeight", 0),
                            o.optInt("outWidth", 0),
                            o.optInt("outHeight", 0),
                            o.optInt("actualColors", 0),
                            o.optLong("durationMs", 0L),
                            uri.isEmpty() ? null : uri,
                            o.optString("savedLocationLabel", ""),
                            swatches
                    ));
                }
            }
            return new HistorySnapshot(totalFiles, totalOrig, totalComp, list);
        } catch (Exception e) {
            return new HistorySnapshot(0L, 0L, 0L, new ArrayList<>());
        }
    }

    public synchronized void record(HistoryEntry entry) {
        if (entry == null) return;
        recordBatch(Collections.singletonList(entry));
    }

    /**
     * Records multiple entries in one single read-modify-write cycle so 1,000–10,000+ image batches
     * avoid rewriting the JSON store on every single image while keeping aggregates exact.
     */
    public synchronized void recordBatch(List<HistoryEntry> newEntries) {
        if (newEntries == null || newEntries.isEmpty()) return;
        HistorySnapshot current = load();
        long addCount = 0L;
        long addOrig = 0L;
        long addComp = 0L;

        List<HistoryEntry> updated = new ArrayList<>(MAX_ENTRIES);
        // Most recent entries first: walk newEntries in reverse order
        for (int i = newEntries.size() - 1; i >= 0; i--) {
            HistoryEntry e = newEntries.get(i);
            if (e == null) continue;
            addCount++;
            addOrig += e.originalBytes;
            addComp += e.compressedBytes;
            if (updated.size() < MAX_ENTRIES) {
                updated.add(e);
            }
        }
        if (addCount == 0L) return;

        for (int i = 0; i < current.entries.size() && updated.size() < MAX_ENTRIES; i++) {
            updated.add(current.entries.get(i));
        }
        save(
                current.totalFiles + addCount,
                current.totalOriginalBytes + addOrig,
                current.totalCompressedBytes + addComp,
                updated
        );
    }

    public synchronized void clear() {
        if (storageFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            storageFile.delete();
        }
    }

    private void save(long totalFiles, long totalOrig, long totalComp, List<HistoryEntry> entries) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("totalFiles", totalFiles);
            root.put("totalOriginalBytes", totalOrig);
            root.put("totalCompressedBytes", totalComp);

            JSONArray arr = new JSONArray();
            for (HistoryEntry e : entries) {
                JSONObject o = new JSONObject();
                o.put("timestampMs", e.timestampMs);
                o.put("fileName", e.fileName);
                o.put("sourceFormat", e.sourceFormat);
                o.put("outputFormat", e.outputFormat);
                o.put("originalBytes", e.originalBytes);
                o.put("compressedBytes", e.compressedBytes);
                o.put("origWidth", e.origWidth);
                o.put("origHeight", e.origHeight);
                o.put("outWidth", e.outWidth);
                o.put("outHeight", e.outHeight);
                o.put("actualColors", e.actualColors);
                o.put("durationMs", e.durationMs);
                if (e.savedUri != null) {
                    o.put("savedUri", e.savedUri);
                }
                o.put("savedLocationLabel", e.savedLocationLabel);
                JSONArray sw = new JSONArray();
                for (int c : e.swatches) {
                    sw.put(c);
                }
                o.put("swatches", sw);
                arr.put(o);
            }
            root.put("entries", arr);

            File parent = storageFile.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            File tmp = new File(storageFile.getAbsolutePath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            if (!tmp.renameTo(storageFile)) {
                try (FileOutputStream fos = new FileOutputStream(storageFile)) {
                    fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private static String readFileUtf8(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
