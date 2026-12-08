# PocketSound Server — Windows 11 Native Engine

Native ultra-low-latency audio streaming server for **Windows 11**, broadcasting desktop audio (WASAPI Loopback Capture) to Android devices running **PocketSound**.

---

### Features on Windows 11
- **WASAPI Hardware Loopback Capture**: Captures 100% bit-accurate system audio (games, YouTube, Spotify, Discord) with 0ms overhead.
- **Ultra-Low-Latency Opus Encoding**: 48 kHz stereo, 10ms frame size, dynamic bitrates from 64 to 320 kbps.
- **Universal Multi-Subnet Discovery**: Broadcasts discovery beacons on all Wi-Fi, Ethernet, and USB tethering adapters. The Android app discovers Windows 11 instantly without typing IPs.
- **Zero-Drop Auto-Pilot Compatible**: Works seamlessly with PocketSound Android's Wi-Fi ⮂ USB tethering auto-failover.

---

### How to Build on Windows

#### Prerequisites
1. **Build Tools for Visual Studio 2022** (or Visual Studio) with the *Desktop development with C++* workload
2. **vcpkg**, with `VCPKG_ROOT` set (e.g. `git clone https://github.com/microsoft/vcpkg C:\vcpkg` then `C:\vcpkg\bootstrap-vcpkg.bat`)

libopus is declared in `vcpkg.json` and built automatically on the first configure.

#### Build
Run `build_windows.bat` (add `--no-pause` in scripts). It finds MSVC via `vswhere`, configures with the
vcpkg toolchain (`x64-windows-static`, so the `.exe` needs no extra DLLs) and builds
`build\pocketsound-server.exe`.

#### Run
```cmd
build\pocketsound-server.exe [--port 59100] [--bitrate 320] [--frame-ms 5] [--no-redundancy] [--no-low-period]
```

| Option | Default | Meaning |
|---|---|---|
| `--port` | 59100 | UDP port |
| `--bitrate` | 320 | Opus bitrate in kbps (32-510) |
| `--frame-ms` | 5 | Opus frame length: 2.5, 5 or 10 ms |
| `--no-redundancy` | off | Don't send each frame twice to clients that support it |
| `--no-low-period` | off | Don't ask Windows for a shorter audio engine period |

Allow the app through Windows Firewall (UDP 59100) when prompted. The Android app discovers the PC
automatically as `WIN11 (<PC-NAME>)`.

### How it works
- **Capture:** WASAPI loopback on the default output device. Windows converts any output format
  (44.1/96 kHz, surround, 24-bit, ...) to 48 kHz stereo float; a software fallback handles drivers that refuse.
- **Engine period:** on drivers that support it, a silent low-latency render stream lowers the Windows audio
  engine period below 10 ms, which shortens the loopback capture interval. The log says whether it applied.
- **Silence:** Windows delivers nothing while no app is playing; the server fills gaps longer than 40 ms with
  silence so the phone's buffer stays primed (marked with `FLAG_DISCONTINUITY`).
- **Loss protection:** CELT low-delay mode has no in-band FEC, so clients that advertise
  `CAP_REDUNDANT_AUDIO` get each packet with the previous frame attached; any single lost packet is recovered
  exactly. Older clients get plain packets.
