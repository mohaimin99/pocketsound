# Changelog

All notable changes to PocketSound. Versions follow [Semantic Versioning](https://semver.org/).

## [0.2.0] - unreleased

The first PocketSound release with its own brand and a redesigned app.

### Android app
- New design built on Material 3 and the PocketSound colours: dark theme by default, light theme,
  and an option to use your wallpaper colours.
- Four screens: **Home** (connect, status, PCs on the network), **Sound** (delay or stability,
  equalizer), **Stats** (delay breakdown, reliability) and **Settings**.
- First-run introduction that explains how to set up the PC.
- Remembers the last PC and reconnects when the app opens (not during a phone call, and not right
  after the introduction). Says what to check when the PC doesn't answer.
- Explains the extra delay when playing through Bluetooth.
- Notification with a Stop button, Quick Settings tile, splash screen, adaptive and themed icons.
- Accessibility: TalkBack labels and headings, announced status changes, 48 dp touch targets, text
  that reflows at 200 % font size, states shown with an icon and a word, respects
  "Remove animations".
- Asks for microphone and phone permissions only when you turn those features on.

### Windows
- **PocketSound.exe**, a tray app: status icon and tooltip, connected phones, pause, quality,
  packet size, backup copies, start with Windows, firewall help, log.
- The phone shows the PC's full computer name. A custom name can be set with `--name` (console) or
  the `DisplayName` registry value (tray app).
- Branded icon and version information on both programs.

### Linux
- The control window was rewritten to show only what it can check (service state, whether the
  server answers, this PC's addresses), with a tray icon where the desktop supports AppIndicator.
- `install.sh` also installs the app, icons and an app-menu entry.

### Project
- New brand: logo exports, Windows and Linux icon sets, brand guide (`branding/BRAND.md`).
- Roadmap (`ROADMAP.md`) and this changelog.

## [0.1.0] - 2026-12

First release under the PocketSound name, forked from
[Zenith Audio](https://github.com/mohduwaisghosi786-stack/zenith-audio) (MIT, commit `aaa94d0`).

- Native Android audio engine (libopus, Oboe) with an adaptive jitter buffer, packet-loss
  concealment and clock-drift correction.
- Redundant-frame transport: any single lost packet is recovered exactly.
- Rewritten Windows capture: any output format, silence filler, 5 ms frames.
- CI builds for Android, Windows and Linux.
