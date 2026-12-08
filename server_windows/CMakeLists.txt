cmake_minimum_required(VERSION 3.20)

# libopus comes from vcpkg (see vcpkg.json). Configure with:
#   cmake -B build -DCMAKE_TOOLCHAIN_FILE=%VCPKG_ROOT%/scripts/buildsystems/vcpkg.cmake
if(NOT DEFINED VCPKG_TARGET_TRIPLET AND WIN32)
    # Static libraries + static CRT: the .exe runs without extra DLLs.
    set(VCPKG_TARGET_TRIPLET "x64-windows-static" CACHE STRING "")
endif()

project(pocketsound-server-windows LANGUAGES CXX RC)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

find_package(Opus CONFIG REQUIRED)

add_executable(pocketsound-server
    src/main.cpp
    src/wasapi_capture.cpp
    src/opus_encoder.cpp
    src/network_server.cpp
    res/pocketsound.rc
)

target_include_directories(pocketsound-server PRIVATE include ../protocol)

if(MSVC)
    target_compile_options(pocketsound-server PRIVATE /W4 /permissive- /utf-8)
    target_compile_definitions(pocketsound-server PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WINSOCK_DEPRECATED_NO_WARNINGS)
endif()

target_link_libraries(pocketsound-server PRIVATE
    Opus::opus
    ole32
    avrt
    ws2_32
    iphlpapi
    ksuser
    winmm
)
