#include <jni.h>
#include <android/log.h>

#include <errno.h>
#include <limits.h>
#include <setjmp.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

#include "libimagequant.h"
#include "png.h"
#include "zlib.h"

#define LOG_TAG "AtomizeNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/* Result status codes mirrored in NativePngQuant.java */
#define ATOMIZE_OK 0
#define ATOMIZE_SKIPPED_LARGER 1
#define ATOMIZE_CANCELLED 2
#define ATOMIZE_ERR_INVALID_ARGS -1
#define ATOMIZE_ERR_OPEN_INPUT -2
#define ATOMIZE_ERR_NOT_PNG -3
#define ATOMIZE_ERR_DECODE_PNG -4
#define ATOMIZE_ERR_IMAGE_TOO_LARGE -5
#define ATOMIZE_ERR_OOM -6
#define ATOMIZE_ERR_QUALITY_TOO_LOW -7
#define ATOMIZE_ERR_QUANTIZE_FAILED -8
#define ATOMIZE_ERR_ENCODE_PNG -9
#define ATOMIZE_ERR_IO_WRITE -10

/* Safety limit (~144 megapixels, ~576 MB RGBA) to avoid native OOM kills */
#define MAX_IMAGE_PIXELS (144ULL * 1000ULL * 1000ULL)

typedef struct {
    JNIEnv *env;
    jobject callback;
    jmethodID onProgressMethod;
    int lastReported;
    bool cancelled;
} ProgressContext;

typedef struct {
    bool hasPhys;
    png_uint_32 physX;
    png_uint_32 physY;
    int physUnit;

    bool hasIccp;
    char *iccpName;
    unsigned char *iccpProfile;
    png_uint_32 iccpLen;
} PngAncillaryMeta;

typedef struct {
    unsigned char *data;
    size_t size;
    size_t capacity;
    bool oom;
} MemBuf;

static void free_ancillary_meta(PngAncillaryMeta *meta) {
    if (!meta) return;
    free(meta->iccpName);
    free(meta->iccpProfile);
    memset(meta, 0, sizeof(*meta));
}

static void free_mem_buf(MemBuf *buf) {
    if (!buf) return;
    free(buf->data);
    buf->data = NULL;
    buf->size = 0;
    buf->capacity = 0;
    buf->oom = false;
}

static void png_mem_write_cb(png_structp png_ptr, png_bytep data, png_size_t length) {
    MemBuf *buf = (MemBuf *) png_get_io_ptr(png_ptr);
    if (!buf || buf->oom) {
        png_error(png_ptr, "mem write failed");
        return;
    }
    if (length == 0) return;
    size_t needed = buf->size + length;
    if (needed < buf->size) {
        buf->oom = true;
        png_error(png_ptr, "size overflow");
        return;
    }
    if (needed > buf->capacity) {
        size_t newCap = buf->capacity == 0 ? 65536 : buf->capacity * 2;
        while (newCap < needed) {
            if (newCap > (SIZE_MAX / 2)) {
                newCap = needed;
                break;
            }
            newCap *= 2;
        }
        unsigned char *grown = (unsigned char *) realloc(buf->data, newCap);
        if (!grown) {
            buf->oom = true;
            png_error(png_ptr, "oom");
            return;
        }
        buf->data = grown;
        buf->capacity = newCap;
    }
    memcpy(buf->data + buf->size, data, length);
    buf->size = needed;
}

static void png_mem_flush_cb(png_structp png_ptr) {
    (void) png_ptr;
}

static int report_progress(ProgressContext *ctx, int percent) {
    if (!ctx || !ctx->callback || !ctx->onProgressMethod) {
        return 1;
    }
    if (percent < 0) percent = 0;
    if (percent > 100) percent = 100;
    if (percent == ctx->lastReported && percent != 0 && percent != 100) {
        return ctx->cancelled ? 0 : 1;
    }
    ctx->lastReported = percent;
    jboolean cont = (*ctx->env)->CallBooleanMethod(ctx->env, ctx->callback, ctx->onProgressMethod, (jint) percent);
    if ((*ctx->env)->ExceptionCheck(ctx->env)) {
        (*ctx->env)->ExceptionClear(ctx->env);
        ctx->cancelled = true;
        return 0;
    }
    if (!cont) {
        ctx->cancelled = true;
        return 0;
    }
    return 1;
}

static int liq_progress_trampoline(float progress_percent, void *user_info) {
    ProgressContext *ctx = (ProgressContext *) user_info;
    int scaled = 12 + (int) (progress_percent * 0.68f);
    return report_progress(ctx, scaled);
}

static int64_t get_file_size(const char *path) {
    struct stat st;
    if (stat(path, &st) != 0) {
        return -1;
    }
    return (int64_t) st.st_size;
}

static int decode_png_rgba(
        const char *inputPath,
        bool preserveMeta,
        unsigned char **outRgba,
        png_uint_32 *outWidth,
        png_uint_32 *outHeight,
        double *outGamma,
        PngAncillaryMeta *outMeta
) {
    FILE *fp = fopen(inputPath, "rb");
    if (!fp) {
        LOGE("Cannot open input file: %s (errno=%d)", inputPath, errno);
        return ATOMIZE_ERR_OPEN_INPUT;
    }

    png_byte sig[8];
    if (fread(sig, 1, 8, fp) != 8 || png_sig_cmp(sig, 0, 8) != 0) {
        fclose(fp);
        return ATOMIZE_ERR_NOT_PNG;
    }

    png_structp png_ptr = png_create_read_struct(PNG_LIBPNG_VER_STRING, NULL, NULL, NULL);
    if (!png_ptr) {
        fclose(fp);
        return ATOMIZE_ERR_OOM;
    }

    png_infop info_ptr = png_create_info_struct(png_ptr);
    if (!info_ptr) {
        png_destroy_read_struct(&png_ptr, NULL, NULL);
        fclose(fp);
        return ATOMIZE_ERR_OOM;
    }

    unsigned char *rgba = NULL;
    png_bytep *row_pointers = NULL;

    if (setjmp(png_jmpbuf(png_ptr))) {
        free(row_pointers);
        free(rgba);
        free_ancillary_meta(outMeta);
        png_destroy_read_struct(&png_ptr, &info_ptr, NULL);
        fclose(fp);
        return ATOMIZE_ERR_DECODE_PNG;
    }

    png_init_io(png_ptr, fp);
    png_set_sig_bytes(png_ptr, 8);
    png_read_info(png_ptr, info_ptr);

    png_uint_32 width = png_get_image_width(png_ptr, info_ptr);
    png_uint_32 height = png_get_image_height(png_ptr, info_ptr);
    int color_type = png_get_color_type(png_ptr, info_ptr);
    int bit_depth = png_get_bit_depth(png_ptr, info_ptr);

    if (width == 0 || height == 0) {
        png_destroy_read_struct(&png_ptr, &info_ptr, NULL);
        fclose(fp);
        return ATOMIZE_ERR_DECODE_PNG;
    }

    uint64_t pixels = (uint64_t) width * (uint64_t) height;
    if (pixels > MAX_IMAGE_PIXELS) {
        png_destroy_read_struct(&png_ptr, &info_ptr, NULL);
        fclose(fp);
        return ATOMIZE_ERR_IMAGE_TOO_LARGE;
    }

    double gamma = 0.45455;
    if (!png_get_gAMA(png_ptr, info_ptr, &gamma) || gamma <= 0.0) {
        gamma = 0.45455;
    }

    if (preserveMeta && outMeta) {
        png_uint_32 rx = 0, ry = 0;
        int unit = 0;
        if (png_get_pHYs(png_ptr, info_ptr, &rx, &ry, &unit) == PNG_INFO_pHYs) {
            outMeta->hasPhys = true;
            outMeta->physX = rx;
            outMeta->physY = ry;
            outMeta->physUnit = unit;
        }
        png_charp name = NULL;
        int comp_type = 0;
        png_bytep profile = NULL;
        png_uint_32 proflen = 0;
        if (png_get_iCCP(png_ptr, info_ptr, &name, &comp_type, &profile, &proflen) == PNG_INFO_iCCP
            && name && profile && proflen > 0 && proflen <= (2 * 1024 * 1024)) {
            size_t nameLen = strlen(name) + 1;
            outMeta->iccpName = (char *) malloc(nameLen);
            outMeta->iccpProfile = (unsigned char *) malloc(proflen);
            if (outMeta->iccpName && outMeta->iccpProfile) {
                memcpy(outMeta->iccpName, name, nameLen);
                memcpy(outMeta->iccpProfile, profile, proflen);
                outMeta->iccpLen = proflen;
                outMeta->hasIccp = true;
            } else {
                free(outMeta->iccpName);
                free(outMeta->iccpProfile);
                outMeta->iccpName = NULL;
                outMeta->iccpProfile = NULL;
            }
        }
    }

    if (bit_depth == 16) {
        png_set_strip_16(png_ptr);
    }
    if (color_type == PNG_COLOR_TYPE_PALETTE) {
        png_set_palette_to_rgb(png_ptr);
    }
    if (color_type == PNG_COLOR_TYPE_GRAY && bit_depth < 8) {
        png_set_expand_gray_1_2_4_to_8(png_ptr);
    }
    if (png_get_valid(png_ptr, info_ptr, PNG_INFO_tRNS)) {
        png_set_tRNS_to_alpha(png_ptr);
    }
    if (color_type == PNG_COLOR_TYPE_GRAY || color_type == PNG_COLOR_TYPE_GRAY_ALPHA) {
        png_set_gray_to_rgb(png_ptr);
    }
    if (color_type == PNG_COLOR_TYPE_RGB || color_type == PNG_COLOR_TYPE_GRAY ||
        color_type == PNG_COLOR_TYPE_PALETTE) {
        png_set_filler(png_ptr, 0xFF, PNG_FILLER_AFTER);
    }

    png_set_interlace_handling(png_ptr);
    png_read_update_info(png_ptr, info_ptr);

    size_t rowbytes = png_get_rowbytes(png_ptr, info_ptr);
    if (rowbytes != (size_t) width * 4U) {
        free_ancillary_meta(outMeta);
        png_destroy_read_struct(&png_ptr, &info_ptr, NULL);
        fclose(fp);
        return ATOMIZE_ERR_DECODE_PNG;
    }

    rgba = (unsigned char *) malloc((size_t) pixels * 4U);
    row_pointers = (png_bytep *) malloc((size_t) height * sizeof(png_bytep));
    if (!rgba || !row_pointers) {
        free(row_pointers);
        free(rgba);
        free_ancillary_meta(outMeta);
        png_destroy_read_struct(&png_ptr, &info_ptr, NULL);
        fclose(fp);
        return ATOMIZE_ERR_OOM;
    }

    for (png_uint_32 y = 0; y < height; y++) {
        row_pointers[y] = rgba + (size_t) y * rowbytes;
    }

    png_read_image(png_ptr, row_pointers);
    png_read_end(png_ptr, NULL);

    free(row_pointers);
    png_destroy_read_struct(&png_ptr, &info_ptr, NULL);
    fclose(fp);

    *outRgba = rgba;
    *outWidth = width;
    *outHeight = height;
    *outGamma = gamma;
    return ATOMIZE_OK;
}

static int encode_indexed_png_mem(
        const unsigned char *indexedPixels,
        png_uint_32 width,
        png_uint_32 height,
        const liq_palette *palette,
        double gamma,
        const PngAncillaryMeta *meta,
        bool stripMetadata,
        int compLevel,
        int zlibStrategy,
        int pngFilter,
        MemBuf *outBuf
) {
    memset(outBuf, 0, sizeof(*outBuf));

    png_structp png_ptr = png_create_write_struct(PNG_LIBPNG_VER_STRING, NULL, NULL, NULL);
    if (!png_ptr) {
        return ATOMIZE_ERR_OOM;
    }
    png_infop info_ptr = png_create_info_struct(png_ptr);
    if (!info_ptr) {
        png_destroy_write_struct(&png_ptr, NULL);
        return ATOMIZE_ERR_OOM;
    }

    png_bytep *row_pointers = NULL;
    if (setjmp(png_jmpbuf(png_ptr))) {
        free(row_pointers);
        png_destroy_write_struct(&png_ptr, &info_ptr);
        bool wasOom = outBuf->oom;
        free_mem_buf(outBuf);
        return wasOom ? ATOMIZE_ERR_OOM : ATOMIZE_ERR_ENCODE_PNG;
    }

    png_set_write_fn(png_ptr, outBuf, png_mem_write_cb, png_mem_flush_cb);
    png_set_compression_level(png_ptr, compLevel);
    png_set_compression_strategy(png_ptr, zlibStrategy);
    png_set_compression_mem_level(png_ptr, 9);
    png_set_filter(png_ptr, PNG_FILTER_TYPE_BASE, pngFilter);

    int bit_depth = 8;
    if (palette->count <= 2) {
        bit_depth = 1;
    } else if (palette->count <= 4) {
        bit_depth = 2;
    } else if (palette->count <= 16) {
        bit_depth = 4;
    }

    png_set_IHDR(
            png_ptr,
            info_ptr,
            width,
            height,
            bit_depth,
            PNG_COLOR_TYPE_PALETTE,
            PNG_INTERLACE_NONE,
            PNG_COMPRESSION_TYPE_DEFAULT,
            PNG_FILTER_TYPE_DEFAULT
    );

    if (gamma > 0.0 && !stripMetadata) {
        png_set_gAMA(png_ptr, info_ptr, gamma);
    }

    if (!stripMetadata && meta) {
        if (meta->hasPhys) {
            png_set_pHYs(png_ptr, info_ptr, meta->physX, meta->physY, meta->physUnit);
        }
        if (meta->hasIccp && meta->iccpName && meta->iccpProfile && meta->iccpLen > 0) {
            png_set_iCCP(png_ptr, info_ptr, meta->iccpName, 0, meta->iccpProfile, meta->iccpLen);
        }
    }

    png_color png_pal[256];
    png_byte trans_alpha[256];
    int num_trans = 0;

    for (unsigned int i = 0; i < palette->count && i < 256; i++) {
        png_pal[i].red = palette->entries[i].r;
        png_pal[i].green = palette->entries[i].g;
        png_pal[i].blue = palette->entries[i].b;
        trans_alpha[i] = palette->entries[i].a;
        if (palette->entries[i].a < 255) {
            num_trans = (int) i + 1;
        }
    }

    png_set_PLTE(png_ptr, info_ptr, png_pal, (int) palette->count);
    if (num_trans > 0) {
        png_set_tRNS(png_ptr, info_ptr, trans_alpha, num_trans, NULL);
    }

    png_write_info(png_ptr, info_ptr);
    if (bit_depth < 8) {
        png_set_packing(png_ptr);
    }

    row_pointers = (png_bytep *) malloc((size_t) height * sizeof(png_bytep));
    if (!row_pointers) {
        png_destroy_write_struct(&png_ptr, &info_ptr);
        free_mem_buf(outBuf);
        return ATOMIZE_ERR_OOM;
    }

    for (png_uint_32 y = 0; y < height; y++) {
        row_pointers[y] = (png_bytep) (indexedPixels + (size_t) y * (size_t) width);
    }

    png_write_image(png_ptr, row_pointers);
    png_write_end(png_ptr, info_ptr);

    free(row_pointers);
    png_destroy_write_struct(&png_ptr, &info_ptr);
    return ATOMIZE_OK;
}

static void extract_palette_telemetry(
        const unsigned char *indexed,
        size_t pixelCount,
        const liq_palette *palette,
        int quantQuality,
        jint outStats[10]
) {
    memset(outStats, 0, sizeof(jint) * 10);
    outStats[0] = (jint) palette->count;
    outStats[1] = (jint) quantQuality;

    uint64_t freq[256];
    memset(freq, 0, sizeof(freq));
    for (size_t i = 0; i < pixelCount; i++) {
        freq[indexed[i]]++;
    }

    int order[256];
    int count = (int) (palette->count > 256 ? 256 : palette->count);
    for (int i = 0; i < count; i++) {
        order[i] = i;
    }

    /* Simple selection of top 8 visible colors (alpha >= 32 preferred) */
    int filled = 0;
    bool used[256];
    memset(used, 0, sizeof(used));

    for (int pass = 0; pass < 2 && filled < 8; pass++) {
        while (filled < 8) {
            int bestIdx = -1;
            uint64_t bestFreq = 0;
            for (int i = 0; i < count; i++) {
                if (used[i]) continue;
                bool visible = palette->entries[i].a >= 32;
                if (pass == 0 && !visible) continue;
                if (freq[i] > bestFreq || (bestIdx == -1 && freq[i] > 0)) {
                    bestFreq = freq[i];
                    bestIdx = i;
                }
            }
            if (bestIdx < 0) break;
            used[bestIdx] = true;
            liq_color c = palette->entries[bestIdx];
            uint32_t argb = ((uint32_t) c.a << 24)
                    | ((uint32_t) c.r << 16)
                    | ((uint32_t) c.g << 8)
                    | ((uint32_t) c.b);
            outStats[2 + filled] = (jint) argb;
            filled++;
        }
    }
}

static int write_buffer_atomic(const char *outputPath, const MemBuf *buf) {
    size_t outLen = strlen(outputPath);
    char *tmpPath = (char *) malloc(outLen + 16);
    if (!tmpPath) {
        return ATOMIZE_ERR_OOM;
    }
    snprintf(tmpPath, outLen + 16, "%s.atomize.tmp", outputPath);

    FILE *fp = fopen(tmpPath, "wb");
    if (!fp) {
        free(tmpPath);
        return ATOMIZE_ERR_IO_WRITE;
    }
    size_t written = fwrite(buf->data, 1, buf->size, fp);
    int flushErr = fflush(fp);
    int ferr = ferror(fp);
    fclose(fp);

    if (written != buf->size || flushErr != 0 || ferr != 0) {
        remove(tmpPath);
        free(tmpPath);
        return ATOMIZE_ERR_IO_WRITE;
    }

    if (rename(tmpPath, outputPath) != 0) {
        remove(tmpPath);
        free(tmpPath);
        return ATOMIZE_ERR_IO_WRITE;
    }
    free(tmpPath);
    return ATOMIZE_OK;
}

JNIEXPORT jint JNICALL
Java_com_wrmndfzzy_atomize_engine_NativePngQuant_nativeQuantizeFile(
        JNIEnv *env,
        jclass clazz,
        jstring jInputPath,
        jstring jOutputPath,
        jint minQuality,
        jint maxQuality,
        jint maxColors,
        jint speed,
        jfloat dithering,
        jboolean skipIfLarger,
        jlong referenceSizeBytes,
        jboolean ultraCompress,
        jboolean stripMetadata,
        jintArray jOutTelemetry,
        jobject callback
) {
    (void) clazz;
    if (!jInputPath || !jOutputPath) {
        return ATOMIZE_ERR_INVALID_ARGS;
    }

    const char *inputPath = (*env)->GetStringUTFChars(env, jInputPath, NULL);
    const char *outputPath = (*env)->GetStringUTFChars(env, jOutputPath, NULL);
    if (!inputPath || !outputPath) {
        if (inputPath) (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
        if (outputPath) (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
        return ATOMIZE_ERR_INVALID_ARGS;
    }

    ProgressContext progressCtx;
    memset(&progressCtx, 0, sizeof(progressCtx));
    progressCtx.env = env;
    progressCtx.callback = callback;
    progressCtx.lastReported = -1;
    if (callback) {
        jclass cbClass = (*env)->GetObjectClass(env, callback);
        if (cbClass) {
            progressCtx.onProgressMethod = (*env)->GetMethodID(env, cbClass, "onProgress", "(I)Z");
            (*env)->DeleteLocalRef(env, cbClass);
        }
    }

    int status = ATOMIZE_OK;
    unsigned char *rgba = NULL;
    unsigned char *indexed = NULL;
    liq_attr *attr = NULL;
    liq_image *img = NULL;
    liq_result *res = NULL;
    PngAncillaryMeta meta;
    memset(&meta, 0, sizeof(meta));
    MemBuf bestBuf;
    memset(&bestBuf, 0, sizeof(bestBuf));

    int64_t inputSize = get_file_size(inputPath);
    if (inputSize <= 0) {
        status = ATOMIZE_ERR_OPEN_INPUT;
        goto cleanup;
    }
    int64_t compareSize = (referenceSizeBytes > 0) ? (int64_t) referenceSizeBytes : inputSize;

    if (!report_progress(&progressCtx, 2)) {
        status = ATOMIZE_CANCELLED;
        goto cleanup;
    }

    png_uint_32 width = 0;
    png_uint_32 height = 0;
    double gamma = 0.45455;
    status = decode_png_rgba(inputPath, !stripMetadata, &rgba, &width, &height, &gamma, &meta);
    if (status != ATOMIZE_OK) {
        goto cleanup;
    }

    if (!report_progress(&progressCtx, 12)) {
        status = ATOMIZE_CANCELLED;
        goto cleanup;
    }

    attr = liq_attr_create();
    if (!attr) {
        status = ATOMIZE_ERR_OOM;
        goto cleanup;
    }

    int clampedColors = maxColors;
    if (clampedColors < 2) clampedColors = 2;
    if (clampedColors > 256) clampedColors = 256;
    liq_set_max_colors(attr, clampedColors);

    int clampedMinQ = minQuality;
    int clampedMaxQ = maxQuality;
    if (clampedMinQ < 0) clampedMinQ = 0;
    if (clampedMaxQ > 100) clampedMaxQ = 100;
    if (clampedMinQ > clampedMaxQ) clampedMinQ = clampedMaxQ;
    liq_set_quality(attr, clampedMinQ, clampedMaxQ);

    int clampedSpeed = speed;
    if (clampedSpeed < 1) clampedSpeed = 1;
    if (clampedSpeed > 10) clampedSpeed = 10;
    liq_set_speed(attr, clampedSpeed);

    liq_attr_set_progress_callback(attr, liq_progress_trampoline, &progressCtx);

    img = liq_image_create_rgba(attr, rgba, (int) width, (int) height, gamma);
    if (!img) {
        status = ATOMIZE_ERR_OOM;
        goto cleanup;
    }

    liq_error liqErr = liq_image_quantize(img, attr, &res);
    if (progressCtx.cancelled || liqErr == LIQ_ABORTED) {
        status = ATOMIZE_CANCELLED;
        goto cleanup;
    }
    if (liqErr == LIQ_QUALITY_TOO_LOW) {
        status = ATOMIZE_ERR_QUALITY_TOO_LOW;
        goto cleanup;
    }
    if (liqErr != LIQ_OK || !res) {
        LOGE("liq_image_quantize failed: %d", (int) liqErr);
        status = ATOMIZE_ERR_QUANTIZE_FAILED;
        goto cleanup;
    }

    float clampedDither = dithering;
    if (clampedDither < 0.0f) clampedDither = 0.0f;
    if (clampedDither > 1.0f) clampedDither = 1.0f;
    liq_set_dithering_level(res, clampedDither);
    liq_result_set_progress_callback(res, liq_progress_trampoline, &progressCtx);

    size_t indexedSize = (size_t) width * (size_t) height;
    indexed = (unsigned char *) malloc(indexedSize);
    if (!indexed) {
        status = ATOMIZE_ERR_OOM;
        goto cleanup;
    }

    liqErr = liq_write_remapped_image(res, img, indexed, indexedSize);
    if (progressCtx.cancelled || liqErr == LIQ_ABORTED) {
        status = ATOMIZE_CANCELLED;
        goto cleanup;
    }
    if (liqErr != LIQ_OK) {
        LOGE("liq_write_remapped_image failed: %d", (int) liqErr);
        status = ATOMIZE_ERR_QUANTIZE_FAILED;
        goto cleanup;
    }

    int quantQuality = liq_get_quantization_quality(res);
    const liq_palette *palette = liq_get_palette(res);
    if (!palette || palette->count == 0) {
        status = ATOMIZE_ERR_QUANTIZE_FAILED;
        goto cleanup;
    }

    /* Extract genuine palette histogram telemetry before releasing buffers */
    if (jOutTelemetry && (*env)->GetArrayLength(env, jOutTelemetry) >= 10) {
        jint stats[10];
        extract_palette_telemetry(indexed, indexedSize, palette, quantQuality, stats);
        (*env)->SetIntArrayRegion(env, jOutTelemetry, 0, 10, stats);
    }

    /* Release RGBA early before libpng write to keep peak memory low */
    liq_image_destroy(img);
    img = NULL;
    free(rgba);
    rgba = NULL;

    if (!report_progress(&progressCtx, 82)) {
        status = ATOMIZE_CANCELLED;
        goto cleanup;
    }

    /* Encode PNG (single optimal pass, or 5-strategy multi-filter lossless re-squeeze) */
    typedef struct {
        int level;
        int strategy;
        int filter;
    } EncodeTrial;

    static const EncodeTrial FAST_TRIALS[] = {
            { Z_BEST_COMPRESSION, Z_DEFAULT_STRATEGY, PNG_FILTER_NONE }
    };
    static const EncodeTrial ULTRA_TRIALS[] = {
            { Z_BEST_COMPRESSION, Z_DEFAULT_STRATEGY, PNG_FILTER_NONE },
            { Z_BEST_COMPRESSION, Z_FILTERED,         PNG_FILTER_NONE },
            { Z_BEST_COMPRESSION, Z_DEFAULT_STRATEGY, PNG_FILTER_SUB },
            { Z_BEST_COMPRESSION, Z_DEFAULT_STRATEGY, PNG_FILTER_PAETH },
            { Z_BEST_COMPRESSION, Z_RLE,              PNG_FILTER_NONE }
    };

    const EncodeTrial *trials = ultraCompress ? ULTRA_TRIALS : FAST_TRIALS;
    int trialCount = ultraCompress ? 5 : 1;

    for (int t = 0; t < trialCount; t++) {
        if (!report_progress(&progressCtx, 82 + ((t * 14) / trialCount))) {
            status = ATOMIZE_CANCELLED;
            goto cleanup;
        }
        MemBuf cand;
        int encStatus = encode_indexed_png_mem(
                indexed, width, height, palette, gamma, &meta,
                stripMetadata != JNI_FALSE,
                trials[t].level, trials[t].strategy, trials[t].filter,
                &cand
        );
        if (encStatus != ATOMIZE_OK) {
            if (bestBuf.data == NULL) {
                status = encStatus;
                goto cleanup;
            }
            continue;
        }
        if (bestBuf.data == NULL || cand.size < bestBuf.size) {
            free_mem_buf(&bestBuf);
            bestBuf = cand;
        } else {
            free_mem_buf(&cand);
        }
    }

    if (!bestBuf.data || bestBuf.size == 0) {
        status = ATOMIZE_ERR_ENCODE_PNG;
        goto cleanup;
    }

    if (skipIfLarger && (int64_t) bestBuf.size >= compareSize) {
        status = ATOMIZE_SKIPPED_LARGER;
        goto cleanup;
    }

    status = write_buffer_atomic(outputPath, &bestBuf);
    if (status != ATOMIZE_OK) {
        goto cleanup;
    }

    report_progress(&progressCtx, 100);
    status = ATOMIZE_OK;

cleanup:
    free_mem_buf(&bestBuf);
    free_ancillary_meta(&meta);
    free(indexed);
    if (res) liq_result_destroy(res);
    if (img) liq_image_destroy(img);
    if (attr) liq_attr_destroy(attr);
    free(rgba);
    (*env)->ReleaseStringUTFChars(env, jInputPath, inputPath);
    (*env)->ReleaseStringUTFChars(env, jOutputPath, outputPath);
    return status;
}

JNIEXPORT jstring JNICALL
Java_com_wrmndfzzy_atomize_engine_NativePngQuant_nativeEngineVersion(JNIEnv *env, jclass clazz) {
    (void) clazz;
    char buf[128];
    snprintf(buf, sizeof(buf), "libimagequant %d + libpng %s", liq_version(), PNG_LIBPNG_VER_STRING);
    return (*env)->NewStringUTF(env, buf);
}
