package com.wrmndfzzy.atomize.engine;

import java.io.Serializable;

/**
 * Immutable configuration for PNG quantization, optional WebP export, target-size search,
 * proportional resize, transparent-edge trimming, ultra lossless re-squeeze, and metadata stripping.
 */
public final class CompressionConfig implements Serializable {

    public enum Preset {
        HIGH,
        BALANCED,
        COMPACT,
        CUSTOM
    }

    public enum OutputFormat {
        PNG(".png", "image/png"),
        WEBP_LOSSY(".webp", "image/webp"),
        WEBP_LOSSLESS(".webp", "image/webp");

        public final String extension;
        public final String mimeType;

        OutputFormat(String extension, String mimeType) {
            this.extension = extension;
            this.mimeType = mimeType;
        }
    }

    public final Preset preset;
    public final int minQuality;
    public final int maxQuality;
    public final int maxColors;
    public final int speed;
    public final boolean dithering;
    public final boolean skipIfLarger;

    public final OutputFormat outputFormat;
    public final int targetMaxBytes;
    public final int maxEdgePx;
    public final boolean trimTransparent;
    public final int trimMarginPx;
    public final boolean ultraCompress;
    public final boolean stripMetadata;

    public CompressionConfig(
            Preset preset,
            int minQuality,
            int maxQuality,
            int maxColors,
            int speed,
            boolean dithering,
            boolean skipIfLarger
    ) {
        this(preset, minQuality, maxQuality, maxColors, speed, dithering, skipIfLarger,
                OutputFormat.PNG, 0, 0, false, 0, preset == Preset.COMPACT, true);
    }

    public CompressionConfig(
            Preset preset,
            int minQuality,
            int maxQuality,
            int maxColors,
            int speed,
            boolean dithering,
            boolean skipIfLarger,
            OutputFormat outputFormat,
            int targetMaxBytes,
            int maxEdgePx,
            boolean trimTransparent,
            int trimMarginPx,
            boolean ultraCompress,
            boolean stripMetadata
    ) {
        this.preset = preset != null ? preset : Preset.BALANCED;
        int clampedMax = Math.max(10, Math.min(100, maxQuality));
        int clampedMin = Math.max(0, Math.min(clampedMax, minQuality));
        this.minQuality = clampedMin;
        this.maxQuality = clampedMax;
        this.maxColors = Math.max(2, Math.min(256, maxColors));
        this.speed = Math.max(1, Math.min(10, speed));
        this.dithering = dithering;
        this.skipIfLarger = skipIfLarger;
        this.outputFormat = outputFormat != null ? outputFormat : OutputFormat.PNG;
        this.targetMaxBytes = Math.max(0, targetMaxBytes);
        this.maxEdgePx = Math.max(0, maxEdgePx);
        this.trimTransparent = trimTransparent;
        this.trimMarginPx = Math.max(0, Math.min(64, trimMarginPx));
        this.ultraCompress = ultraCompress;
        this.stripMetadata = stripMetadata;
    }

    public static CompressionConfig forPreset(Preset preset) {
        if (preset == Preset.HIGH) {
            return new CompressionConfig(Preset.HIGH, 0, 95, 256, 3, true, true);
        } else if (preset == Preset.COMPACT) {
            return new CompressionConfig(Preset.COMPACT, 0, 65, 128, 4, true, true);
        }
        return new CompressionConfig(Preset.BALANCED, 0, 82, 256, 3, true, true);
    }

    public static CompressionConfig custom(int minQuality, int maxQuality, int maxColors, boolean dithering) {
        return new CompressionConfig(Preset.CUSTOM, minQuality, maxQuality, maxColors, 3, dithering, true);
    }

    public CompressionConfig withToolbox(
            OutputFormat outputFormat,
            int targetMaxBytes,
            int maxEdgePx,
            boolean trimTransparent,
            int trimMarginPx,
            boolean ultraCompress,
            boolean stripMetadata
    ) {
        return new CompressionConfig(
                this.preset,
                this.minQuality,
                this.maxQuality,
                this.maxColors,
                this.speed,
                this.dithering,
                this.skipIfLarger,
                outputFormat,
                targetMaxBytes,
                maxEdgePx,
                trimTransparent,
                trimMarginPx,
                ultraCompress,
                stripMetadata
        );
    }

    public CompressionConfig withQuantParams(int newMinQ, int newMaxQ, int newColors, boolean newSkipIfLarger, boolean newUltra) {
        return new CompressionConfig(
                this.preset,
                newMinQ,
                newMaxQ,
                newColors,
                this.speed,
                this.dithering,
                newSkipIfLarger,
                this.outputFormat,
                this.targetMaxBytes,
                this.maxEdgePx,
                this.trimTransparent,
                this.trimMarginPx,
                newUltra,
                this.stripMetadata
        );
    }

    public boolean hasActiveToolboxOptions() {
        return outputFormat != OutputFormat.PNG
                || targetMaxBytes > 0
                || maxEdgePx > 0
                || trimTransparent
                || ultraCompress
                || !stripMetadata;
    }
}
