package com.wrmndfzzy.atomize.engine;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PngFormatUtilsTest {

    @Test
    public void detectsPngJpegAndWebpByMagicHeaderNotFilename() throws Exception {
        byte[] validPng = new byte[]{
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D
        };
        byte[] jpegHeader = new byte[]{
                (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
        };
        byte[] webpHeader = new byte[]{
                'R', 'I', 'F', 'F', 0x24, 0x00, 0x00, 0x00, 'W', 'E', 'B', 'P'
        };
        byte[] junkText = "hello world!!".getBytes();
        byte[] shortData = new byte[]{(byte) 0x89, 0x50, 0x4E};

        assertTrue(PngFormatUtils.hasPngHeader(validPng, validPng.length));
        assertTrue(PngFormatUtils.isPngStream(new ByteArrayInputStream(validPng)));
        assertFalse(PngFormatUtils.hasPngHeader(jpegHeader, jpegHeader.length));
        assertFalse(PngFormatUtils.isPngStream(new ByteArrayInputStream(jpegHeader)));
        assertFalse(PngFormatUtils.hasPngHeader(shortData, shortData.length));

        assertEquals(PngFormatUtils.SourceFormat.PNG, PngFormatUtils.detectImageFormat(validPng, validPng.length));
        assertEquals(PngFormatUtils.SourceFormat.JPEG, PngFormatUtils.detectImageFormat(jpegHeader, jpegHeader.length));
        assertEquals(PngFormatUtils.SourceFormat.WEBP, PngFormatUtils.detectImageFormat(webpHeader, webpHeader.length));
        assertEquals(PngFormatUtils.SourceFormat.UNKNOWN, PngFormatUtils.detectImageFormat(junkText, junkText.length));
        assertEquals(PngFormatUtils.SourceFormat.UNKNOWN, PngFormatUtils.detectImageFormat(shortData, shortData.length));
    }

    @Test
    public void normalizesNamesAcrossPngAndWebpSafely() {
        assertEquals("Tom & Jerry.png", PngFormatUtils.normalizePngFileName("Tom & Jerry.png", "fallback"));
        assertEquals("Tom & Jerry.png", PngFormatUtils.normalizePngFileName("Tom & Jerry.PNG", "fallback"));
        assertEquals("photo.png", PngFormatUtils.normalizeOutputFileName("photo.jpg", "fallback", ".png"));
        assertEquals("photo.webp", PngFormatUtils.normalizeOutputFileName("photo.png", "fallback", ".webp"));
        assertEquals("photo.webp", PngFormatUtils.normalizeOutputFileName("photo.JPEG", "fallback", ".webp"));
        assertEquals("截图_测试.png", PngFormatUtils.normalizePngFileName("截图_测试", "fallback"));
        assertEquals("abc.png", PngFormatUtils.normalizePngFileName("abc", "fallback"));
        assertEquals("fallback.png", PngFormatUtils.normalizePngFileName("   ", "fallback"));
        assertEquals("atomized.png", PngFormatUtils.normalizePngFileName(".png", "fallback"));
        assertTrue(PngFormatUtils.hasIllegalPathChars("../evil.png"));
        assertTrue(PngFormatUtils.hasIllegalPathChars("sub/name.png"));
        assertFalse(PngFormatUtils.hasIllegalPathChars("icon & badge (1).png"));
    }

    @Test
    public void resolvesUniqueFilenameToPreventOverwriteDataLoss() {
        Set<String> existing = new HashSet<>(Arrays.asList(
                "logo.png",
                "logo_atomized.png",
                "logo_atomized_2.png",
                "logo.webp"
        ));
        assertEquals("brand.png", PngFormatUtils.resolveUniqueFileName("brand.png", existing));
        assertEquals("logo_atomized_3.png", PngFormatUtils.resolveUniqueFileName("logo.png", existing));
        assertEquals("LOGO_atomized_3.png", PngFormatUtils.resolveUniqueFileName("LOGO.PNG", existing));
        assertEquals("logo_atomized.webp", PngFormatUtils.resolveUniqueFileName("logo.png", ".webp", existing));
    }

    @Test
    public void computesTransparentTrimBoundsWithMarginAndSafety() {
        // 10x10 image with a 2x3 opaque block at x=[4..5], y=[3..5]
        int w = 10, h = 10;
        int[] pixels = new int[w * h];
        for (int y = 3; y <= 5; y++) {
            for (int x = 4; x <= 5; x++) {
                pixels[y * w + x] = 0xFFE85D04;
            }
        }
        int[] tight = PngFormatUtils.computeTrimBounds(pixels, w, h, 0);
        assertNotNull(tight);
        assertArrayEquals(new int[]{4, 3, 2, 3}, tight);

        int[] padded = PngFormatUtils.computeTrimBounds(pixels, w, h, 2);
        assertNotNull(padded);
        assertArrayEquals(new int[]{2, 1, 6, 7}, padded);

        // Large margin covers whole image -> returns null (no crop needed)
        assertNull(PngFormatUtils.computeTrimBounds(pixels, w, h, 10));

        // 100% transparent image -> safely returns null without throwing
        int[] empty = new int[16];
        assertNull(PngFormatUtils.computeTrimBounds(empty, 4, 4, 0));
    }

    @Test
    public void computesProportionalResizeDimensions() {
        assertArrayEquals(new int[]{1280, 640}, PngFormatUtils.computeScaledDimensions(2560, 1280, 1280));
        assertArrayEquals(new int[]{400, 800}, PngFormatUtils.computeScaledDimensions(1000, 2000, 800));
        assertArrayEquals(new int[]{600, 400}, PngFormatUtils.computeScaledDimensions(600, 400, 1280));
        assertArrayEquals(new int[]{600, 400}, PngFormatUtils.computeScaledDimensions(600, 400, 0));
    }

    @Test
    public void calculatesSavingsAndFormatsSizesAccurately() {
        assertEquals(70.0, PngFormatUtils.calculateSavingsPercent(1000L, 300L), 0.01);
        assertEquals(0.0, PngFormatUtils.calculateSavingsPercent(1000L, 1200L), 0.01);
        assertEquals(0.0, PngFormatUtils.calculateSavingsPercent(0L, 0L), 0.01);

        assertEquals("512 B", PngFormatUtils.formatFileSize(512L, Locale.ENGLISH));
        assertEquals("1.5 KB", PngFormatUtils.formatFileSize(1536L, Locale.ENGLISH));
        assertEquals("2.00 MB", PngFormatUtils.formatFileSize(2L * 1024L * 1024L, Locale.ENGLISH));
        assertEquals("2.50 GB", PngFormatUtils.formatFileSize((long) (2.5 * 1024L * 1024L * 1024L), Locale.ENGLISH));
    }

    @Test
    public void guessesFormatHintsAndResolvesTenThousandSameNameCollisions() {
        assertEquals(PngFormatUtils.SourceFormat.PNG, PngFormatUtils.guessFormatFromNameOrMime("a.PNG", null));
        assertEquals(PngFormatUtils.SourceFormat.JPEG, PngFormatUtils.guessFormatFromNameOrMime("photo.jpeg", null));
        assertEquals(PngFormatUtils.SourceFormat.WEBP, PngFormatUtils.guessFormatFromNameOrMime("raw", "image/webp"));
        assertEquals(PngFormatUtils.SourceFormat.UNKNOWN, PngFormatUtils.guessFormatFromNameOrMime("doc.pdf", "application/pdf"));

        Set<String> existing = new HashSet<>(16384);
        for (int i = 0; i < 10500; i++) {
            String unique = PngFormatUtils.resolveUniqueFileName("same.png", ".png", existing);
            assertTrue("Expected unique filename at index " + i + ", got duplicate: " + unique,
                    existing.add(unique.toLowerCase(Locale.ROOT)));
        }
        assertEquals(10500, existing.size());
    }

    @Test
    public void compressionConfigClampsBoundsAndPreservesToolboxOptions() {
        CompressionConfig cfg = CompressionConfig.custom(95, 60, 500, true);
        assertEquals(60, cfg.minQuality);
        assertEquals(60, cfg.maxQuality);
        assertEquals(256, cfg.maxColors);

        CompressionConfig full = cfg.withToolbox(
                CompressionConfig.OutputFormat.WEBP_LOSSY,
                500 * 1024,
                1280,
                true,
                4,
                true,
                true
        );
        assertEquals(CompressionConfig.OutputFormat.WEBP_LOSSY, full.outputFormat);
        assertEquals(500 * 1024, full.targetMaxBytes);
        assertEquals(1280, full.maxEdgePx);
        assertTrue(full.trimTransparent);
        assertEquals(4, full.trimMarginPx);
        assertTrue(full.ultraCompress);
        assertTrue(full.stripMetadata);
        assertTrue(full.hasActiveToolboxOptions());
    }

    @Test
    public void serializesAndRestoresCompressionConfigForResume() {
        CompressionConfig original = CompressionConfig.custom(25, 78, 128, false)
                .withToolbox(
                        CompressionConfig.OutputFormat.WEBP_LOSSY,
                        256 * 1024,
                        1920,
                        true,
                        8,
                        true,
                        false
                );
        String json = original.toJsonString();
        CompressionConfig restored = CompressionConfig.fromJsonString(json);
        assertNotNull(restored);
        assertEquals(CompressionConfig.Preset.CUSTOM, restored.preset);
        assertEquals(25, restored.minQuality);
        assertEquals(78, restored.maxQuality);
        assertEquals(128, restored.maxColors);
        assertFalse(restored.dithering);
        assertEquals(CompressionConfig.OutputFormat.WEBP_LOSSY, restored.outputFormat);
        assertEquals(256 * 1024, restored.targetMaxBytes);
        assertEquals(1920, restored.maxEdgePx);
        assertTrue(restored.trimTransparent);
        assertEquals(8, restored.trimMarginPx);
        assertTrue(restored.ultraCompress);
        assertFalse(restored.stripMetadata);

        assertNull(CompressionConfig.fromJsonString(null));
        assertNull(CompressionConfig.fromJsonString(""));
        assertNull(CompressionConfig.fromJsonString("not-json"));
        assertNull(CompressionConfig.fromJsonString("{}"));
    }

    @Test
    public void adaptsWorkerCountAndHandlesHundredThousandScale() {
        long mb = 1024L * 1024L;
        assertEquals(1, PngFormatUtils.computeBatchWorkerCount(1, 8, 512L * mb));
        assertEquals(1, PngFormatUtils.computeBatchWorkerCount(2, 8, 512L * mb));
        assertEquals(1, PngFormatUtils.computeBatchWorkerCount(100_000, 1, 512L * mb));
        assertEquals(1, PngFormatUtils.computeBatchWorkerCount(100_000, 8, 96L * mb));
        assertEquals(2, PngFormatUtils.computeBatchWorkerCount(100_000, 2, 256L * mb));
        assertEquals(2, PngFormatUtils.computeBatchWorkerCount(100_000, 8, 192L * mb));
        assertEquals(3, PngFormatUtils.computeBatchWorkerCount(100_000, 4, 256L * mb));
        assertEquals(3, PngFormatUtils.computeBatchWorkerCount(100_000, 8, 512L * mb));

        // 100,000 * 500 KB ~= 47.68 GB
        assertEquals("47.68 GB", PngFormatUtils.formatFileSize(100_000L * 500L * 1024L, Locale.ENGLISH));

        Set<String> existing = new HashSet<>(131072);
        for (int i = 0; i < 100_000; i++) {
            String unique = PngFormatUtils.resolveUniqueFileName("img.png", ".png", existing);
            assertTrue("Duplicate generated at " + i, existing.add(unique.toLowerCase(Locale.ROOT)));
        }
        assertEquals(100_000, existing.size());
    }
}
