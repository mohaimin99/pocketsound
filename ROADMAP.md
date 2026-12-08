# PocketSound Roadmap

Phases run in order. Within a phase, items are roughly in priority order. Sizes are rough:
**S** = a session, **M** = a few sessions, **L** = a larger project.

---

## Phase 1: Brand and UI/UX overhaul

Goal: PocketSound looks and feels like one product on every surface, is easy to use the first time,
and is accessible. The current Android UI is a single 1,600-line screen with clipped controls, tiny text
(32 labels at 11 sp or less), 106 hard-coded colours and 15 unlabeled icons. The Windows server is a
console window.

### 1.1 Brand foundation (S) — done

- **Logo source**: keep the original in `branding/source/`. Produce from it:
  - square master (1024 × 1024, transparent outside the rounded square)
  - store/marketing sizes (512, 256, 128, 64, 48, 32, 16)
  - Windows `.ico` (16–256 px), Linux tray PNGs, favicon
  - **vector mic glyph** (SVG + Android VectorDrawable), redrawn from the logo, for the places
    a raster logo can't go: notification icon, monochrome themed icon, tray icon at 16 px
- **Colour palette**: measured from the logo, with WCAG contrast checked for every text/background
  pair. See [branding/BRAND.md](branding/BRAND.md).
- **Typography and shape**: one UI font family, a type scale with nothing below 12 sp for body text,
  rounded corners matching the logo tile.
- **Voice**: plain, accurate wording; no unmeasured latency claims.
- **Brand guide**: `branding/BRAND.md` with logo usage, clear space, palette, type, do/don't.

### 1.2 Android app redesign (L) — done

**Design system**
- Material 3 theme built from the palette: dark theme by default plus a light theme, with an
  optional "use system colours" (dynamic colour) switch.
- Design tokens for colour, type, spacing and shape; no hard-coded colours or sizes in screens.

**Structure and flow**
- Split the single screen into **Home**, **Sound**, **Stats** and **Settings**, with bottom navigation.
  - **Home**: one large connect/disconnect control, the PC's name, a clear status
    (searching / connecting / playing / reconnecting / error), current latency and output device.
  - **Sound**: EQ presets, bands and bass boost; latency mode (low-latency / stable) explained in
    plain words.
  - **Stats**: today's diagnostics, organised and readable; advanced numbers behind "Details".
  - **Settings**: quality, auto-connect, theme, about, licences and credits (Zenith Audio, Opus, Oboe).
- **First-run onboarding**: what PocketSound does, how to install the PC server, permission
  requests explained at the moment they're needed, and finding the PC.
- **Connection UX**: list of discovered PCs with names, one-tap connect, remember the last PC and
  reconnect automatically; errors that say what to do (same Wi-Fi? firewall? server running?).
- **Output hint**: when audio goes to Bluetooth, explain that Bluetooth adds about 150–300 ms and
  suggest the speaker or wired headphones for low latency.
- **System integration**: media-style notification with stop; Quick Settings tile to connect and
  disconnect; splash screen using the Android 12+ splash API.
- **Icons**: adaptive launcher icon (foreground, background, monochrome layer for Android 13+
  themed icons), notification icon from the vector glyph.

**Accessibility**
- TalkBack: every control and icon labelled; status changes announced; logical focus order.
- Touch targets at least 48 × 48 dp.
- Respect the system font size (up to 200 %) without clipping; layouts that reflow.
- State never shown by colour alone (icon + text as well).
- Respect "remove animations"; haptic feedback on connect/disconnect.
- Contrast checked against WCAG AA for both themes.

**Quality**
- Fix the current layout bugs (bitrate and preset chips running off-screen, clipped text).
- Works in portrait and landscape, on small phones, tablets and foldables.
- All user-facing text in `strings.xml` so the app can be translated later.
- Code: screens as separate composables, state in a ViewModel, the service as the single source of
  truth. Compose UI tests for the main flows and an accessibility check in CI.

### 1.3 Windows app (M) — done

- **Tray app** wrapping the server: branded icon showing state (idle / streaming / error),
  menu with connected phones, quality, start with Windows, open log, quit.
- **Small settings window**: bitrate, frame size, redundancy, output device, "Allow through
  firewall" help.
- Branded `.exe` icon and version info; the console mode stays for advanced use and scripts.

### 1.4 Linux tray (S) — done

- Rebrand the existing tray applet: icon set, colours, wording.

### 1.5 Repository branding (S) — done

- README with the logo, a short tagline, screenshots and a GIF of the new app.
- GitHub social preview image (1280 × 640), repository description and topics.
- `branding/` folder with all exported assets; `CHANGELOG.md` starting at 0.2.0.

**Phase 1 is done when:** every surface (Android, Windows, Linux tray, repo) uses the new brand;
a first-time user can go from install to sound without help; TalkBack and 200 % font size work on
every screen; no layout bugs on a small phone or a tablet.

---

## Phase 2: Real-world fixes

1. **Follow Windows output-device changes**: keep capturing when the default output switches. (S)
2. **Wi-Fi low-latency lock on the phone** while streaming, to stop power-save delays. (S)
3. **Signed releases**: real signing key in CI secrets; GitHub Releases built on version tags. (S)
4. **Measure real end-to-end latency**: PC plays a click, phone mic detects it. (M)

## Phase 3: Security

5. **Pairing and encryption**: pair by code or QR; ChaCha20-Poly1305 on audio and control packets;
   unpaired devices get nothing. (M)

## Phase 4: Windows feature parity

6. **PC volume control** from the phone on Windows. (S)
7. **Capture a single app** (process loopback, Windows 10 2004+). (M)
8. **Phone as PC microphone** on Windows; needs a virtual audio driver or a third-party virtual cable. (L)

## Phase 5: Latency and quality tuning

9. **Adaptive redundancy**: duplicate frames only while losses occur. (S)
10. **Fastest output path** (AAudio exclusive / MMAP) where the phone allows it; 2.5 ms frame option
    in the app. (S–M)
11. **More stats in the app**: redundancy recoveries, buffer target, exclusive mode. (S)

## Phase 6: Codebase health

12. **Tests**: jitter buffer, resampler and protocol unit tests with simulated loss, jitter and
    drift, run in CI. (M)
13. **Linux server update**: redundancy, silence filler, platform announce, real-hardware test. (M)

---

## Ideas backlog

Not yet scheduled. Add ideas here.

- Set the PC's display name from the Windows tray menu (today: registry value or `--name`).
- Compose UI tests for the main flows, run on an emulator in CI.
- A full TalkBack pass on a device, listening to every screen.
- Try the landscape and tablet layouts on real devices.

---

## Done

- **Phase 1 (0.2.0):** brand and icons on every surface, redesigned Android app with accessibility work,
  Windows tray app, honest Linux control window, branded README, changelog

- Native Android audio engine (libopus, Oboe), adaptive jitter buffer, loss concealment, drift correction
- Redundant-frame transport, 5 ms frames, format-independent Windows capture, silence filler
- Rename to PocketSound (MIT base), honest README, CI for Android, Windows and Linux
- Hide controls the connected server can't use; accurate in-app wording
