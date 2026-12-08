cmake_minimum_required(VERSION 3.20)

# libopus comes from vcpkg (see vcpkg.json). Configure with:
#   cmake -B build -DCMAKE_TOOLCHAIN_FILE=%VCPKG_ROOT%/scripts/buildsystems/vcpkg.cmake
if(NOT DEFINED VCPKG_TARGET_TRIPLET AND WIN32)
    # Static libraries + static CRT: the .exe files run without extra DLLs.
    set(VCPKG_TARGET_TRIPLET "x64-windows-static" CACHE STRING "")
endif()

project(pocketsound-server-windows LANGUAGES CXX RC)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")

find_package(Opus CONFIG REQUIRED)

# Capture, encoder, network and the Streamer that ties them together.
add_library(pocketsound-core STATIC
    src/streamer.cpp
    src/wasapi_capture.cpp
    src/opus_encoder.cpp
    src/network_server.cpp
)
target_include_directories(pocketsound-core PUBLIC include ../protocol)
target_link_libraries(pocketsound-core PUBLIC Opus::opus ole32 avrt ws2_32 iphlpapi ksuser winmm)

if(MSVC)
    set(PS_WARNINGS /W4 /permissive- /utf-8)
    set(PS_DEFINES NOMINMAX WIN32_LEAN_AND_MEAN _WINSOCK_DEPRECATED_NO_WARNINGS UNICODE _UNICODE)
    target_compile_options(pocketsound-core PRIVATE ${PS_WARNINGS})
    target_compile_definitions(pocketsound-core PUBLIC ${PS_DEFINES})
endif()

# Console server: pocketsound-server.exe
add_executable(pocketsound-server src/main.cpp res/pocketsound.rc)
target_link_libraries(pocketsound-server PRIVATE pocketsound-core)

# Tray app: PocketSound.exe
add_executable(pocketsound-tray WIN32 src/tray_main.cpp res/tray.rc res/tray.manifest)
set_target_properties(pocketsound-tray PROPERTIES OUTPUT_NAME PocketSound)
target_link_libraries(pocketsound-tray PRIVATE pocketsound-core shell32 comctl32 user32 advapi32 ole32)

if(MSVC)
    target_compile_options(pocketsound-server PRIVATE ${PS_WARNINGS})
    target_compile_options(pocketsound-tray PRIVATE ${PS_WARNINGS})
endif()
