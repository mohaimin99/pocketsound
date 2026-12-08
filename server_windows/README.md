# PocketSound for Windows

Captures whatever Windows is playing (WASAPI loopback) and streams it to the PocketSound Android app.

Two programs come from the same code:

| Program | Use |
|---|---|
| `PocketSound.exe` | **Tray app** (recommended). Runs in the notification area. |
| `pocketsound-server.exe` | Console server, for scripts and troubleshooting. Same options as command-line flags. |

Run only one of them at a time: both use UDP port 59100.

### Tray app

The icon shows the state, and its tooltip says it in words:

| Icon | State |
|---|---|
| Logo | Ready, waiting for a phone (or paused) |
| Logo with a green dot | Streaming to one or more phones |
| Logo with a red dot | Not running (for example, the port is in use); the menu has **Try again** |

Right-click (or left-click, or select it with the keyboard) for the menu:

- the connected phones, with their buffer size
- **Pause / Resume streaming**
- **Quality**: 320 to 64 kbps; applies immediately (the phone can also change it)
- **Packet size**: 2.5, 5 (default) or 10 ms; restarts the stream, and phones reconnect by themselves
- **Send backup copies**: each packet also carries the previous one, so any single lost packet is recovered
- **Start with Windows**
- **Phone can't find this PC?**: firewall and network checklist, with a shortcut to the firewall settings
- **Open log**, **About**, **Quit**

Settings are stored in `HKEY_CURRENT_USER\Software\PocketSound`; the log is
`%LOCALAPPDATA%\PocketSound\pocketsound.log` (the previous run is kept as `pocketsound.old.log`).

The phone lists the PC under its computer name. To show a different name, set the string value
`DisplayName` under that registry key (or start the console server with `--name "Living room PC"`).

---

### How to Build on Windows

#### Prerequisites
1. **Build Tools for Visual Studio 2022** (or Visual Studio) with the *Desktop development with C++* workload
2. **vcpkg**, with `VCPKG_ROOT` set (e.g. `git clone https://github.com/microsoft/vcpkg C:\vcpkg` then `C:\vcpkg\bootstrap-vcpkg.bat`)

libopus is declared in `vcpkg.json` and built automatically on the first configure.

#### Build
Run `build_windows.bat` (add `--no-pause` in scripts). It finds MSVC via `vswhere`, configures with the
vcpkg toolchain (`x64-windows-static`, so neither `.exe` needs extra DLLs) and builds
`build\PocketSound.exe` and `build\pocketsound-server.exe`.

#### Console server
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
| `--name` | computer name | Name phones show for this PC |

Allow the app through Windows Firewall (UDP 59100) when prompted.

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
