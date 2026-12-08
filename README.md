# PocketSound

Stream your PC's system audio to your Android phone over Wi-Fi (or a USB tether) with low latency.

- **PC side:** a small server captures whatever Windows (WASAPI loopback) or Linux (PipeWire) is playing,
  encodes it with Opus in low-delay mode and sends it over UDP.
- **Phone side:** a native engine (libopus + Oboe/AAudio) decodes, buffers and plays it, with an adaptive
  jitter buffer, packet-loss recovery and clock-drift correction.

## Measured latency

Windows 11 server → a mid-range Android phone over home Wi-Fi, 320 kbps:

| Output on the phone | Network + jitter buffer | Android output path | Total (phone estimate) |
|---|---|---|---|
| Phone speaker | ~17 ms | ~29 ms | **~46 ms** (+ ~10 ms Windows capture) |
| Bluetooth A2DP headphones | ~17 ms | ~281 ms | ~297 ms |

Bluetooth adds most of the delay and no app can remove it; use the speaker, wired headphones or a
USB-C DAC for low latency. 0 underruns and 0.006 % unrecovered loss over a 4-minute test.

## How it works

| Stage | Details |
|---|---|
| Capture (Windows) | WASAPI loopback; Windows converts any output format to 48 kHz stereo float; silence filler keeps the stream continuous |
| Encode | Opus `RESTRICTED_LOWDELAY` (CELT), 5 ms frames by default, 32–510 kbps |
| Transport | UDP, port 59100, LAN discovery beacons; each packet also carries the previous frame for clients that ask (any single loss is recovered exactly) |
| Phone engine | Lock-free hand-off to the audio callback; reorder buffer; libopus decode + packet-loss concealment; jitter target from measured packet lateness; ±0.4 % playback-rate trim and frame dropping to hold the target; 10-band EQ in the callback; Oboe low-latency output that follows device changes |

Protocol: [protocol/PROTOCOL.md](protocol/PROTOCOL.md).

## Building

### Windows server
Requires Build Tools for Visual Studio 2022 (C++ workload) and [vcpkg](https://github.com/microsoft/vcpkg) with `VCPKG_ROOT` set.

```cmd
cd server_windows
build_windows.bat
build\PocketSound.exe
```

`PocketSound.exe` runs in the notification area; `pocketsound-server.exe` is the console version.

See [server_windows/README.md](server_windows/README.md) for options.

### Android app
Requires JDK 17 and the Android SDK (platform 35, NDK, CMake 3.22.1). libopus is downloaded and built
from the official Xiph release during the build.

```powershell
cd android
.\gradlew.bat assembleRelease
```

### Linux server
PipeWire capture. `./install.sh` builds the server, runs it as a systemd user service, and installs the
PocketSound app (a window plus a tray icon where the desktop supports AppIndicator) that shows whether the
server is running, this PC's addresses, and start/stop controls. The Linux server has not been re-tested on
real hardware since the fork, and it does not yet send redundant packets (the phone app works without them).

## Security

There is **no pairing, authentication or encryption yet**. Any device on the same network can receive
the audio and send control packets. Use it only on networks you trust. See [.github/SECURITY.md](.github/SECURITY.md).

## Credits

PocketSound started as a fork of **[Zenith Audio](https://github.com/mohduwaisghosi786-stack/zenith-audio)**
by Mohd Uwais Ghosi, based on its last MIT-licensed release (commit `aaa94d0`, October 2026). The original
protocol design, Linux server, Windows server and Android app structure come from that project. PocketSound
is independent and is not affiliated with or endorsed by Zenith Audio.

Since the fork: native Android audio engine (libopus, Oboe), adaptive jitter buffer with loss recovery and
drift correction, in-callback EQ, rewritten Windows capture and encoder pipeline, redundant-frame transport,
and various fixes.

Third-party: [Opus](https://opus-codec.org/) (BSD), [Oboe](https://github.com/google/oboe) (Apache 2.0).

## License

MIT. See [LICENSE](LICENSE).
