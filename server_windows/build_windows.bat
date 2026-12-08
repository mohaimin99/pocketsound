@echo off
setlocal enabledelayedexpansion
rem Builds PocketSound.exe (tray) and pocketsound-server.exe (console) with MSVC + vcpkg (libopus is fetched automatically).
rem Usage: build_windows.bat [--no-pause]

set "NOPAUSE="
if /i "%~1"=="--no-pause" set "NOPAUSE=1"
cd /d "%~dp0"

echo ================================================================
echo    POCKETSOUND ENGINE - WINDOWS SERVER BUILD
echo ================================================================

rem --- MSVC environment -------------------------------------------------------
where cl >nul 2>nul
if not errorlevel 1 goto :have_msvc
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
if not exist "%VSWHERE%" goto :novs
rem cmd strips the outer pair of quotes. !VSWHERE! expands after parsing, so "(x86)" can't close the block.
for /f "usebackq delims=" %%i in (`""!VSWHERE!" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath"`) do set "VSINSTALL=%%i"
if not defined VSINSTALL goto :novs
echo [*] Using Visual Studio at %VSINSTALL%
rem vcvars64 calls vswhere itself and expects it on PATH.
set "PATH=%PATH%;%ProgramFiles(x86)%\Microsoft Visual Studio\Installer"
rem vcvars64.bat can return a non-zero code even when it succeeds, so check for cl.exe instead.
call "%VSINSTALL%\VC\Auxiliary\Build\vcvars64.bat" >nul
where cl >nul 2>nul
if errorlevel 1 goto :novs
:have_msvc
where ninja >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Ninja not found ^(it ships with the Visual Studio "C++ CMake tools" component^).
    goto :fail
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
echo [SUCCESS] build\PocketSound.exe (tray app) and build\pocketsound-server.exe (console)
if not defined NOPAUSE pause
exit /b 0

:novs
echo [ERROR] Visual Studio C++ build tools not found.
echo         Install "Build Tools for Visual Studio" with the "Desktop development with C++" workload.
:fail
echo [FAILED]
if not defined NOPAUSE pause
exit /b 1
