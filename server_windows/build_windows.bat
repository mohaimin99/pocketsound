@echo off
setlocal enabledelayedexpansion
rem Builds pocketsound-server.exe with MSVC + vcpkg (libopus is fetched automatically).
rem Usage: build_windows.bat [--no-pause]

set "NOPAUSE="
if /i "%~1"=="--no-pause" set "NOPAUSE=1"
cd /d "%~dp0"

echo ================================================================
echo    POCKETSOUND ENGINE - WINDOWS SERVER BUILD
echo ================================================================

rem --- MSVC environment -------------------------------------------------------
where cl >nul 2>nul
if errorlevel 1 (
    set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
    if not exist "!VSWHERE!" goto :novs
    for /f "usebackq delims=" %%i in (`"!VSWHERE!" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "VSINSTALL=%%i"
    if not defined VSINSTALL goto :novs
    call "!VSINSTALL!\VC\Auxiliary\Build\vcvars64.bat" >nul || goto :novs
)

rem --- vcpkg ------------------------------------------------------------------
if not defined VCPKG_ROOT (
    if exist "C:\vcpkg\vcpkg.exe" set "VCPKG_ROOT=C:\vcpkg"
)
if not defined VCPKG_ROOT (
    echo [ERROR] vcpkg not found. Install it and set VCPKG_ROOT:
    echo         git clone https://github.com/microsoft/vcpkg C:\vcpkg ^&^& C:\vcpkg\bootstrap-vcpkg.bat
    goto :fail
)

echo [*] Configuring (libopus is built by vcpkg on the first run)...
cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release ^
    "-DCMAKE_TOOLCHAIN_FILE=%VCPKG_ROOT%\scripts\buildsystems\vcpkg.cmake" || goto :fail

echo [*] Compiling...
cmake --build build --config Release || goto :fail

echo.
echo [SUCCESS] build\pocketsound-server.exe
if not defined NOPAUSE pause
exit /b 0

:novs
echo [ERROR] Visual Studio C++ build tools not found.
echo         Install "Build Tools for Visual Studio" with the "Desktop development with C++" workload.
:fail
echo [FAILED]
if not defined NOPAUSE pause
exit /b 1
