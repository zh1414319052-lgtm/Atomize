cmake_minimum_required(VERSION 3.22.1)
project(atomize_pngquant LANGUAGES C)

set(CMAKE_C_STANDARD 99)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(LIQ_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libimagequant)
set(LPNG_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libpng)

# 1. libimagequant 2.18.0 (GPL-3.0-or-later)
add_library(imagequant STATIC
    ${LIQ_DIR}/libimagequant.c
    ${LIQ_DIR}/blur.c
    ${LIQ_DIR}/mediancut.c
    ${LIQ_DIR}/mempool.c
    ${LIQ_DIR}/nearest.c
    ${LIQ_DIR}/pam.c
    ${LIQ_DIR}/kmeans.c
    ${LIQ_DIR}/remap.c
)
target_include_directories(imagequant PUBLIC ${LIQ_DIR})
target_compile_options(imagequant PRIVATE -O3 -fno-math-errno -funroll-loops -Wno-unused-function -Wno-sign-compare)
if(ANDROID_ABI STREQUAL "x86_64" OR ANDROID_ABI STREQUAL "x86")
    target_compile_definitions(imagequant PRIVATE USE_SSE=1)
    target_compile_options(imagequant PRIVATE -msse2)
else()
    target_compile_definitions(imagequant PRIVATE USE_SSE=0)
endif()

# 2. libpng 1.6.47 (PNG Reference Library License v2)
add_library(png_static STATIC
    ${LPNG_DIR}/png.c
    ${LPNG_DIR}/pngerror.c
    ${LPNG_DIR}/pngget.c
    ${LPNG_DIR}/pngmem.c
    ${LPNG_DIR}/pngpread.c
    ${LPNG_DIR}/pngread.c
    ${LPNG_DIR}/pngrio.c
    ${LPNG_DIR}/pngrtran.c
    ${LPNG_DIR}/pngrutil.c
    ${LPNG_DIR}/pngset.c
    ${LPNG_DIR}/pngtrans.c
    ${LPNG_DIR}/pngwio.c
    ${LPNG_DIR}/pngwrite.c
    ${LPNG_DIR}/pngwtran.c
    ${LPNG_DIR}/pngwutil.c
)
target_include_directories(png_static PUBLIC ${LPNG_DIR})
target_compile_definitions(png_static PRIVATE
    PNG_ARM_NEON_OPT=0
    PNG_INTEL_SSE_OPT=0
    PNG_POWERPC_VSX_OPT=0
    PNG_MIPS_MSA_OPT=0
    PNG_LOONGARCH_LSX_OPT=0
)
target_compile_options(png_static PRIVATE -O3 -Wno-unused-parameter)

# 3. JNI bridge library with explicit 16KB ELF page alignment for Android 15+
add_library(atomize_pngquant SHARED
    atomize_jni.c
)
target_include_directories(atomize_pngquant PRIVATE ${LIQ_DIR} ${LPNG_DIR})
target_compile_options(atomize_pngquant PRIVATE -O3 -Wall -Wextra -Wno-unused-parameter)
target_link_options(atomize_pngquant PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(atomize_pngquant PRIVATE
    imagequant
    png_static
    z
    m
    log
)
