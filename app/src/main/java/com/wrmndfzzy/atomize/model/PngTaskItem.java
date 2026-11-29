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
    public final PngFormatUtils.SourceFormat sourceFormat;
    public final long originalBytes;
    public final int width;
    public final int height;
    public final boolean hasAlpha;
    public final String cachedInputPath;

    public Status status = Status.PENDING;
    public int progress = 0;
    public long compressedBytes = 0;
    public int outputWidth = 0;
    public int outputHeight = 0;
    /** Normalized [left, top, right, bottom] inside original bounds when transparent margins were trimmed */
    @Nullable
    public float[] trimmedNormalizedRect;
    public int actualColorCount = 0;
    public int quantizationQuality = 0;
    @Nullable
    public int[] topSwatchColors;
    public long durationMs = 0;
    public boolean targetUnreachable = false;
    public CompressionConfig.OutputFormat outputFormat = CompressionConfig.OutputFormat.PNG;

    @Nullable
    public String cachedOutputPath;
    @Nullable
    public Uri savedUri;
    @Nullable
    public String savedDisplayName;
    @Nullable
    public String savedLocationLabel;
    public int errorCode = 0;
    @Nullable
    public String errorDetail;

    public PngTaskItem(
            long id,
            Uri sourceUri,
            String originalName,
            PngFormatUtils.SourceFormat sourceFormat,
            long originalBytes,
            int width,
            int height,
            boolean hasAlpha,
            String cachedInputPath
    ) {
        this.id = id;
        this.sourceUri = sourceUri;
        this.originalName = originalName;
        this.sourceFormat = sourceFormat != null ? sourceFormat : PngFormatUtils.SourceFormat.PNG;
        this.originalBytes = originalBytes;
        this.width = width;
        this.height = height;
        this.hasAlpha = hasAlpha;
        this.cachedInputPath = cachedInputPath;
        this.outputWidth = width;
        this.outputHeight = height;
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
