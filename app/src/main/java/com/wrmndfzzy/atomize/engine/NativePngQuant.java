package com.wrmndfzzy.atomize.engine;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

import java.io.File;

/**
 * JNI interface to the native libimagequant 2.18.0 + libpng 1.6.47 engine.
 * Supports multi-filter lossless re-squeeze, metadata stripping control, and
 * real quantized palette histogram telemetry extraction.
 */
@Keep
public final class NativePngQuant {

    public static final int OK = 0;
    public static final int SKIPPED_LARGER = 1;
    public static final int CANCELLED = 2;
    public static final int ERR_INVALID_ARGS = -1;
    public static final int ERR_OPEN_INPUT = -2;
    public static final int ERR_NOT_PNG = -3;
    public static final int ERR_DECODE_PNG = -4;
    public static final int ERR_IMAGE_TOO_LARGE = -5;
    public static final int ERR_OOM = -6;
    public static final int ERR_QUALITY_TOO_LOW = -7;
    public static final int ERR_QUANTIZE_FAILED = -8;
    public static final int ERR_ENCODE_PNG = -9;
    public static final int ERR_IO_WRITE = -10;

    static {
        System.loadLibrary("atomize_pngquant");
    }

    private NativePngQuant() {
    }

    @Keep
    public interface ProgressCallback {
        @Keep
        boolean onProgress(int percent);
    }

    public static final class QuantTelemetry {
        public final int actualColorCount;
        public final int quantizationQuality;
        public final int[] topSwatchColors;

        public QuantTelemetry(int actualColorCount, int quantizationQuality, int[] topSwatchColors) {
            this.actualColorCount = actualColorCount;
            this.quantizationQuality = quantizationQuality;
            this.topSwatchColors = topSwatchColors;
        }
    }

    public static final class QuantResult {
        public final int statusCode;
        @Nullable
        public final QuantTelemetry telemetry;

        public QuantResult(int statusCode, @Nullable QuantTelemetry telemetry) {
            this.statusCode = statusCode;
            this.telemetry = telemetry;
        }
    }

    public static QuantResult quantizeFile(
            File inputFile,
            File outputFile,
            CompressionConfig config,
            long referenceSizeBytes,
            @Nullable ProgressCallback callback
    ) {
        if (inputFile == null || outputFile == null || config == null) {
            return new QuantResult(ERR_INVALID_ARGS, null);
        }
        int[] stats = new int[10];
        int code = nativeQuantizeFile(
                inputFile.getAbsolutePath(),
                outputFile.getAbsolutePath(),
                config.minQuality,
                config.maxQuality,
                config.maxColors,
                config.speed,
                config.dithering ? 1.0f : 0.0f,
                config.skipIfLarger,
                referenceSizeBytes,
                config.ultraCompress,
                config.stripMetadata,
                stats,
                callback
        );
        if (code == OK) {
            int count = 0;
            for (int i = 2; i < 10; i++) {
                if (stats[i] != 0) {
                    count++;
                }
            }
            int[] swatches = new int[count];
            int p = 0;
            for (int i = 2; i < 10; i++) {
                if (stats[i] != 0) {
                    swatches[p++] = stats[i];
                }
            }
            return new QuantResult(code, new QuantTelemetry(stats[0], stats[1], swatches));
        }
        return new QuantResult(code, null);
    }

    public static String getEngineVersion() {
        return nativeEngineVersion();
    }

    private static native int nativeQuantizeFile(
            String inputPath,
            String outputPath,
            int minQuality,
            int maxQuality,
            int maxColors,
            int speed,
            float dithering,
            boolean skipIfLarger,
            long referenceSizeBytes,
            boolean ultraCompress,
            boolean stripMetadata,
            int[] outTelemetry,
            @Nullable ProgressCallback callback
    );

    private static native String nativeEngineVersion();
}
