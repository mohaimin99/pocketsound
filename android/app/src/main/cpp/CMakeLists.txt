cmake_minimum_required(VERSION 3.22.1)
project(pocketsound_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)

# ---------------------------------------------------------------------------
# libopus 1.5.2 (official Xiph release tarball, pinned by SHA-256 from
# https://downloads.xiph.org/releases/opus/SHA256SUMS.txt)
# ---------------------------------------------------------------------------
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_DRED OFF CACHE BOOL "" FORCE)
set(OPUS_OSCE OFF CACHE BOOL "" FORCE)
set(OPUS_FLOAT_API ON CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    opus
    URL https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz
    URL_HASH SHA256=65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1
)
FetchContent_MakeAvailable(opus)
# Opus runs inside the real-time audio callback: always optimise it, even in Debug builds.
target_compile_options(opus PRIVATE -O2)

# ---------------------------------------------------------------------------
# Oboe (AAudio / OpenSL ES) via Prefab from the com.google.oboe:oboe AAR
# ---------------------------------------------------------------------------
find_package(oboe REQUIRED CONFIG)

add_library(pocketsound_native SHARED
    pocket_engine.cpp
    jni_bridge.cpp
)

target_compile_options(pocketsound_native PRIVATE
    -Wall -Wextra -O3 -ffast-math -fno-exceptions
)

target_link_libraries(pocketsound_native PRIVATE
    oboe::oboe
    opus
    log
    android
)
