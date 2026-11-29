package com.wrmndfzzy.atomize.storage;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HistoryStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void recordsAggregatesPersistsAndClearsHistory() throws Exception {
        File storeFile = new File(tmp.getRoot(), "history.json");
        HistoryStore store = new HistoryStore(storeFile);

        HistoryStore.HistorySnapshot empty = store.load();
        assertEquals(0L, empty.totalFiles);
        assertEquals(0L, empty.getTotalSavedBytes());
        assertTrue(empty.entries.isEmpty());

        store.record(new HistoryStore.HistoryEntry(
                1000L, "badge.png", "PNG", "PNG",
                1_000_000L, 250_000L, 1024, 1024, 800, 800, 184, 142L,
                "content://media/1", "Pictures/Atomize/badge.png",
                new int[]{0xFFE85D04, 0xFF1F7A4C}
        ));
        store.record(new HistoryStore.HistoryEntry(
                2000L, "photo.webp", "JPG", "WebP",
                2_000_000L, 500_000L, 1920, 1080, 1280, 720, 0, 95L,
                "content://media/2", "Pictures/Atomize/photo.webp",
                new int[]{0xFF161614}
        ));

        HistoryStore.HistorySnapshot snap = store.load();
        assertEquals(2L, snap.totalFiles);
        assertEquals(3_000_000L, snap.totalOriginalBytes);
        assertEquals(750_000L, snap.totalCompressedBytes);
        assertEquals(2_250_000L, snap.getTotalSavedBytes());
        assertEquals(2, snap.entries.size());
        // Most recent entry first
        assertEquals("photo.webp", snap.entries.get(0).fileName);
        assertEquals("badge.png", snap.entries.get(1).fileName);
        assertArrayEquals(new int[]{0xFFE85D04, 0xFF1F7A4C}, snap.entries.get(1).swatches);

        store.clear();
        assertEquals(0L, store.load().totalFiles);
    }

    @Test
    public void failsSafeOnCorruptJson() throws Exception {
        File storeFile = new File(tmp.getRoot(), "corrupt.json");
        try (FileOutputStream fos = new FileOutputStream(storeFile)) {
            fos.write("{not-valid-json".getBytes(StandardCharsets.UTF_8));
        }
        HistoryStore store = new HistoryStore(storeFile);
        HistoryStore.HistorySnapshot snap = store.load();
        assertEquals(0L, snap.totalFiles);
        assertTrue(snap.entries.isEmpty());
    }
}
