package com.wrmndfzzy.atomize.model;

import android.net.Uri;

import androidx.annotation.Nullable;

import com.wrmndfzzy.atomize.engine.CompressionConfig;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;

/**
 * Represents one image item (PNG / JPEG / WebP) in the single or batch compression queue.
 */
public final class PngTaskItem {

    public enum Status {
        PENDING,
        RUNNING,
        DONE,
        SKIPPED_LARGER,
        CANCELLED,
        FAILED
    }

    public final long id;
    public final Uri sourceUri;
    public final String originalName;
    public volatile PngFormatUtils.SourceFormat sourceFormat;
    public volatile long originalBytes;
    public volatile int width;
    public volatile int height;
    public volatile boolean hasAlpha;
    public volatile boolean metadataLoaded;
    @Nullable
    public volatile String cachedInputPath;

    public volatile Status status = Status.PENDING;
    public volatile int progress = 0;
    public volatile long compressedBytes = 0;
    public volatile int outputWidth = 0;
    public volatile int outputHeight = 0;
    /** Normalized [left, top, right, bottom] inside original bounds when transparent margins were trimmed */
    @Nullable
    public volatile float[] trimmedNormalizedRect;
    public volatile int actualColorCount = 0;
    public volatile int quantizationQuality = 0;
    @Nullable
    public volatile int[] topSwatchColors;
    public volatile long durationMs = 0;
    public volatile boolean targetUnreachable = false;
    public volatile CompressionConfig.OutputFormat outputFormat = CompressionConfig.OutputFormat.PNG;

    @Nullable
    public volatile String cachedOutputPath;
    @Nullable
    public volatile Uri savedUri;
    @Nullable
    public volatile String savedDisplayName;
    @Nullable
    public volatile String savedLocationLabel;
    public volatile int errorCode = 0;
    @Nullable
    public volatile String errorDetail;

    public PngTaskItem(
            long id,
            Uri sourceUri,
            String originalName,
            PngFormatUtils.SourceFormat sourceFormat,
            long originalBytes,
            int width,
            int height,
            boolean hasAlpha,
            @Nullable String cachedInputPath
    ) {
        this(id, sourceUri, originalName, sourceFormat, originalBytes, width, height, hasAlpha, cachedInputPath, width > 0 && height > 0);
    }

    private PngTaskItem(
            long id,
            Uri sourceUri,
            String originalName,
            PngFormatUtils.SourceFormat sourceFormat,
            long originalBytes,
            int width,
            int height,
            boolean hasAlpha,
            @Nullable String cachedInputPath,
            boolean metadataLoaded
    ) {
        this.id = id;
        this.sourceUri = sourceUri;
        this.originalName = originalName;
        this.sourceFormat = sourceFormat != null ? sourceFormat : PngFormatUtils.SourceFormat.PNG;
        this.originalBytes = Math.max(0L, originalBytes);
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
        this.hasAlpha = hasAlpha;
        this.cachedInputPath = cachedInputPath;
        this.metadataLoaded = metadataLoaded;
        this.outputWidth = this.width;
        this.outputHeight = this.height;
    }

    /**
     * Creates a lightweight queue item without copying full image bytes into private cache.
     * Exact header magic, pixel dimensions, and alpha are resolved on demand when previewed or compressed.
     */
    public static PngTaskItem createLazy(
            long id,
            Uri sourceUri,
            String originalName,
            PngFormatUtils.SourceFormat guessedFormat,
            long estimatedBytes
    ) {
        return new PngTaskItem(
                id,
                sourceUri,
                originalName,
                guessedFormat != null ? guessedFormat : PngFormatUtils.SourceFormat.UNKNOWN,
                Math.max(0L, estimatedBytes),
                0,
                0,
                false,
                null,
                false
        );
    }

    public boolean canCompare() {
        return status == Status.DONE && (cachedOutputPath != null || savedUri != null);
    }

    public void resetForRun() {
        this.status = Status.PENDING;
        this.progress = 0;
        this.compressedBytes = 0;
        this.outputWidth = width;
        this.outputHeight = height;
        this.trimmedNormalizedRect = null;
        this.actualColorCount = 0;
        this.quantizationQuality = 0;
        this.topSwatchColors = null;
        this.durationMs = 0;
        this.targetUnreachable = false;
        this.outputFormat = CompressionConfig.OutputFormat.PNG;
        this.cachedOutputPath = null;
        this.savedUri = null;
        this.savedDisplayName = null;
        this.savedLocationLabel = null;
        this.errorCode = 0;
        this.errorDetail = null;
    }
}
