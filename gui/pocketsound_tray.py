#!/usr/bin/env python3
"""PocketSound for Linux: a small control window and tray icon for the PocketSound server.

The server runs as a systemd user service (installed by install.sh). This app shows whether it is
running and answering, lists this PC's addresses, and starts, stops or restarts it. It only shows
what it can check: the Linux server does not report which phones are connected.

Needs Python 3 and GTK 3 (PyGObject). The tray icon also needs AyatanaAppIndicator3 (or
AppIndicator3); without it, the window works on its own.
"""

import os
import socket
import struct
import subprocess
import sys
import threading

try:
    import gi
    gi.require_version("Gtk", "3.0")
    from gi.repository import Gdk, GLib, Gtk
except (ImportError, ValueError):
    print("PocketSound needs GTK 3 for Python (PyGObject).\n"
          "  Debian/Ubuntu: sudo apt install python3-gi gir1.2-gtk-3.0\n"
          "  Fedora:        sudo dnf install python3-gobject gtk3\n"
          "  Arch:          sudo pacman -S python-gobject gtk3", file=sys.stderr)
    sys.exit(1)

try:
    gi.require_version("Atk", "1.0")
    from gi.repository import Atk
except (ImportError, ValueError):
    Atk = None

AppIndicator = None
for _name in ("AyatanaAppIndicator3", "AppIndicator3"):
    try:
        gi.require_version(_name, "0.1")
        AppIndicator = getattr(__import__("gi.repository", fromlist=[_name]), _name)
        break
    except (ImportError, ValueError, AttributeError):
        continue

APP_NAME = "PocketSound"
SERVICE = "pocketsound-server.service"
PORT = 59100
REPO_URL = "https://github.com/mohaimin99/pocketsound"
HERE = os.path.dirname(os.path.realpath(__file__))  # follows the ~/.local/bin symlink
ICON_DIRS = [os.path.join(HERE, "icons"),
             os.path.expanduser("~/.local/share/icons")]

# Brand colours (branding/BRAND.md). All text/background pairs pass WCAG AA.
CSS = b"""
window.pocketsound { background-color: #04072A; color: #EEF1FC; }
.pocketsound label { color: #EEF1FC; }
.pocketsound .title { font-size: 1.5em; font-weight: bold; }
.pocketsound .subtitle { color: #CBD6FD; }
.pocketsound .card { background-color: #11174A; border-radius: 16px; padding: 16px; }
.pocketsound .card-title { font-weight: bold; color: #8FB0FF; }
.pocketsound .muted { color: #CBD6FD; }
.pocketsound .status-ok { color: #6FE3A6; font-weight: bold; }
.pocketsound .status-busy { color: #FFCB6B; font-weight: bold; }
.pocketsound .status-bad { color: #FF8A80; font-weight: bold; }
.pocketsound .accent-bar { background-image: linear-gradient(to right, #0FC7FE, #0C56FF, #5E2DDC, #A73EFD);
                           min-height: 4px; border-radius: 2px; }
.pocketsound button { border-radius: 999px; padding: 6px 16px; }
.pocketsound button.suggested-action { background-image: none; background-color: #8FB0FF; color: #02144A;
                                       border-color: #8FB0FF; }
.pocketsound button.suggested-action label { color: #02144A; }
"""


# --- Checks ----------------------------------------------------------------------------------

def run(cmd, timeout=5):
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
        return r.returncode, r.stdout.strip()
    except (OSError, subprocess.TimeoutExpired):
        return 1, ""


def service_state():
    """'active', 'inactive', 'failed', 'activating' or 'missing'."""
    code, out = run(["systemctl", "--user", "is-active", SERVICE])
    if out:
        return out
    code, _ = run(["systemctl", "--user", "cat", SERVICE])
    return "missing" if code != 0 else "inactive"


def autostart_enabled():
    return run(["systemctl", "--user", "is-enabled", SERVICE])[1] == "enabled"


def probe_server():
    """Send a PSP discovery probe to the local server. Returns its name, or None if it didn't answer."""
    # Header: magic, version, type, seq, timestamp_us, payload_size, flags (big-endian, packed)
    probe = struct.pack(">HBBIQHH", 0x5053, 1, 0x08, 0, 0, 0, 0)
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.settimeout(0.8)
            s.sendto(probe, ("127.0.0.1", PORT))
            data, _ = s.recvfrom(1024)
    except OSError:
        return None
    if len(data) < 20 + 32 or struct.unpack(">H", data[:2])[0] != 0x5053 or data[3] != 0x07:
        return None
    return data[20:52].split(b"\0", 1)[0].decode("utf-8", "replace") or "this PC"


def local_addresses():
    """IPv4 addresses a phone could use to reach this PC (no loopback)."""
    code, out = run(["ip", "-4", "-o", "addr", "show", "scope", "global"])
    addrs = []
    for line in out.splitlines():
        parts = line.split()
        if len(parts) >= 4:
            addrs.append((parts[1], parts[3].split("/")[0]))
    return addrs


def mic_present():
    return "PocketSound Wireless Microphone" in run(["wpctl", "status"])[1]


# --- Window ----------------------------------------------------------------------------------

class ControlWindow(Gtk.Window):
    def __init__(self, app):
        super().__init__(title=APP_NAME)
        self.app = app
        self.set_default_size(460, -1)
        self.set_icon_name("pocketsound")
        self.get_style_context().add_class("pocketsound")
        self.connect("delete-event", self.on_delete)

        outer = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=16)
        for side in ("top", "bottom", "start", "end"):
            getattr(outer, f"set_margin_{side}")(20)
        self.add(outer)

        # Header: logo, name, tagline, gradient accent.
        header = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12)
        logo = Gtk.Image.new_from_icon_name("pocketsound", Gtk.IconSize.DIALOG)
        logo.set_pixel_size(48)
        header.pack_start(logo, False, False, 0)
        titles = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        title = Gtk.Label(label=APP_NAME, xalign=0)
        title.get_style_context().add_class("title")
        subtitle = Gtk.Label(label="Your PC's sound on your phone", xalign=0)
        subtitle.get_style_context().add_class("subtitle")
        titles.pack_start(title, False, False, 0)
        titles.pack_start(subtitle, False, False, 0)
        header.pack_start(titles, True, True, 0)
        outer.pack_start(header, False, False, 0)
        bar = Gtk.Box()
        bar.get_style_context().add_class("accent-bar")
        outer.pack_start(bar, False, False, 0)

        # Server card.
        card, body = self.card("Server")
        self.status = Gtk.Label(label="Checking…", xalign=0)
        self.status.set_line_wrap(True)
        body.pack_start(self.status, False, False, 0)
        self.detail = Gtk.Label(label="", xalign=0)
        self.detail.set_line_wrap(True)
        self.detail.get_style_context().add_class("muted")
        body.pack_start(self.detail, False, False, 0)

        buttons = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        self.btn_start = Gtk.Button.new_with_mnemonic("_Start")
        self.btn_start.get_style_context().add_class("suggested-action")
        self.btn_start.connect("clicked", lambda _b: self.app.service("start"))
        self.btn_stop = Gtk.Button.new_with_mnemonic("S_top")
        self.btn_stop.connect("clicked", lambda _b: self.app.service("stop"))
        self.btn_restart = Gtk.Button.new_with_mnemonic("_Restart")
        self.btn_restart.connect("clicked", lambda _b: self.app.service("restart"))
        for b in (self.btn_start, self.btn_stop, self.btn_restart):
            buttons.pack_start(b, False, False, 0)
        body.pack_start(buttons, False, False, 0)

        self.autostart = Gtk.CheckButton.new_with_mnemonic("Start the server when I _log in")
        self.autostart_handler = self.autostart.connect("toggled", self.on_autostart)
        body.pack_start(self.autostart, False, False, 0)
        outer.pack_start(card, False, False, 0)

        # Connect card.
        card, body = self.card("Connect your phone")
        hint = Gtk.Label(
            label="Open PocketSound on your phone, on the same Wi-Fi. This PC should appear in the list. "
                  "If it doesn't, type one of these addresses under Home > Enter address:",
            xalign=0)
        hint.set_line_wrap(True)
        body.pack_start(hint, False, False, 0)
        self.addresses = Gtk.Label(label="", xalign=0, selectable=True)
        self.addresses.set_line_wrap(True)
        body.pack_start(self.addresses, False, False, 0)
        fw = Gtk.Label(
            label=f"A firewall must allow UDP port {PORT}. With ufw: sudo ufw allow {PORT}/udp",
            xalign=0, selectable=True)
        fw.set_line_wrap(True)
        fw.get_style_context().add_class("muted")
        body.pack_start(fw, False, False, 0)
        outer.pack_start(card, False, False, 0)

        # Microphone card (only when the server registered its virtual microphone).
        self.mic_card, body = self.card("Phone as microphone")
        mic = Gtk.Label(
            label="Apps on this PC can use \"PocketSound Wireless Microphone\" as an input. "
                  "Turn on the microphone in the phone app (Home > PC controls).",
            xalign=0)
        mic.set_line_wrap(True)
        body.pack_start(mic, False, False, 0)
        outer.pack_start(self.mic_card, False, False, 0)

        # Footer.
        footer = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        logs = Gtk.Button.new_with_mnemonic("Show _log")
        logs.connect("clicked", lambda _b: self.app.show_log(self))
        about = Gtk.Button.new_with_mnemonic("_About")
        about.connect("clicked", lambda _b: self.app.show_about(self))
        footer.pack_start(logs, False, False, 0)
        footer.pack_start(about, False, False, 0)
        if AppIndicator is None:
            quit_btn = Gtk.Button.new_with_mnemonic("_Quit")
            quit_btn.connect("clicked", lambda _b: self.app.quit())
            footer.pack_end(quit_btn, False, False, 0)
        outer.pack_start(footer, False, False, 0)

    @staticmethod
    def card(title):
        card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
        card.get_style_context().add_class("card")
        heading = Gtk.Label(label=title, xalign=0)
        heading.get_style_context().add_class("card-title")
        if Atk is not None:  # screen readers announce it as a heading
            heading.get_accessible().set_role(Atk.Role.HEADING)
        card.pack_start(heading, False, False, 0)
        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        card.pack_start(body, False, False, 0)
        return card, body

    def update(self, st):
        ctx = self.status.get_style_context()
        for c in ("status-ok", "status-busy", "status-bad"):
            ctx.remove_class(c)
        ctx.add_class(st["css"])
        self.status.set_text(st["text"])
        self.detail.set_text(st["detail"])
        active = st["state"] in ("active", "activating")
        self.btn_start.set_sensitive(not active and st["state"] != "missing")
        self.btn_stop.set_sensitive(active)
        self.btn_restart.set_sensitive(st["state"] != "missing")
        self.autostart.handler_block(self.autostart_handler)
        self.autostart.set_active(st["autostart"])
        self.autostart.handler_unblock(self.autostart_handler)
        self.autostart.set_sensitive(st["state"] != "missing")
        addrs = st["addresses"]
        self.addresses.set_text("\n".join(f"{ip}   ({dev})" for dev, ip in addrs) or "No network address found.")
        self.mic_card.set_visible(st["mic"])

    def on_autostart(self, button):
        self.app.service("enable" if button.get_active() else "disable")

    def on_delete(self, *_):
        if AppIndicator is not None:
            self.hide()  # keep running in the tray
            return True
        self.app.quit()
        return False


# --- App -------------------------------------------------------------------------------------

class App:
    def __init__(self):
        theme = Gtk.IconTheme.get_default()
        for d in ICON_DIRS:
            if os.path.isdir(d):
                theme.prepend_search_path(d)
        provider = Gtk.CssProvider()
        provider.load_from_data(CSS)
        Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), provider,
                                                 Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        self.window = ControlWindow(self)
        self.indicator = None
        self.menu_status = None
        if AppIndicator is not None:
            self.make_indicator()
        self.last = None
        self.refresh()
        GLib.timeout_add_seconds(3, self.refresh)

    def make_indicator(self):
        ind = AppIndicator.Indicator.new("pocketsound", "pocketsound-tray-idle",
                                         AppIndicator.IndicatorCategory.APPLICATION_STATUS)
        icons = os.path.join(HERE, "icons")
        if os.path.isdir(icons):
            ind.set_icon_theme_path(icons)
        ind.set_status(AppIndicator.IndicatorStatus.ACTIVE)
        ind.set_title(APP_NAME)
        menu = Gtk.Menu()
        self.menu_status = Gtk.MenuItem(label="Checking…")
        self.menu_status.set_sensitive(False)
        menu.append(self.menu_status)
        menu.append(Gtk.SeparatorMenuItem())
        for label, cb in (("Open PocketSound", lambda _i: self.open_window()),
                          ("Restart server", lambda _i: self.service("restart")),
                          ("Quit", lambda _i: self.quit())):
            item = Gtk.MenuItem(label=label)
            item.connect("activate", cb)
            menu.append(item)
        menu.show_all()
        ind.set_menu(menu)
        self.indicator = ind

    def open_window(self):
        self.window.show_all()
        if self.last:
            self.window.update(self.last)  # show_all also shows cards that should stay hidden
        else:
            self.window.mic_card.set_visible(False)
        self.window.present()

    # Checks run on a worker thread so the window never freezes.
    def refresh(self):
        threading.Thread(target=self._check, daemon=True).start()
        return True

    def _check(self):
        state = service_state()
        name = probe_server() if state == "active" else None
        st = {"state": state, "autostart": autostart_enabled(),
              "addresses": local_addresses(), "mic": state == "active" and mic_present()}
        if state == "missing":
            st.update(css="status-bad", text="The server isn't installed.",
                      detail="Run install.sh from the PocketSound folder to install it.")
        elif state == "active" and name:
            st.update(css="status-ok", text="Running and ready.",
                      detail=f"Phones see this PC as \"{name}\" on UDP port {PORT}.")
        elif state in ("active", "activating"):
            st.update(css="status-busy", text="Starting…",
                      detail="The service is running but hasn't answered yet.")
        elif state == "failed":
            st.update(css="status-bad", text="The server stopped with an error.",
                      detail="Show the log for details, then try Restart.")
        else:
            st.update(css="status-busy", text="Stopped.", detail="Press Start to stream to your phone.")
        GLib.idle_add(self._apply, st)

    def _apply(self, st):
        self.window.update(st)
        if self.indicator is not None:
            bad = st["css"] == "status-bad"
            self.indicator.set_icon_full("pocketsound-tray-error" if bad else "pocketsound-tray-idle",
                                         f"{APP_NAME}: {st['text']}")
            self.menu_status.set_label(f"{APP_NAME}: {st['text']}")
        self.last = st
        return False

    def service(self, action):
        def work():
            run(["systemctl", "--user", action, SERVICE], timeout=15)
            self._check()
        threading.Thread(target=work, daemon=True).start()

    def show_log(self, parent):
        _, out = run(["journalctl", "--user", "-u", SERVICE, "-n", "200", "--no-pager", "-o", "cat"])
        dialog = Gtk.Dialog(title="PocketSound log", transient_for=parent, modal=True)
        dialog.add_button("_Close", Gtk.ResponseType.CLOSE)
        dialog.set_default_size(640, 420)
        view = Gtk.TextView(editable=False, monospace=True, wrap_mode=Gtk.WrapMode.WORD_CHAR)
        view.get_buffer().set_text(out or "The log is empty.")
        scroll = Gtk.ScrolledWindow()
        scroll.set_vexpand(True)
        scroll.add(view)
        dialog.get_content_area().pack_start(scroll, True, True, 0)
        dialog.show_all()
        dialog.run()
        dialog.destroy()

    def show_about(self, parent):
        about = Gtk.AboutDialog(transient_for=parent, modal=True)
        about.set_program_name(APP_NAME)
        about.set_logo_icon_name("pocketsound")
        about.set_comments("Your PC's sound on your phone, with low latency over Wi-Fi.")
        about.set_website(REPO_URL)
        about.set_license_type(Gtk.License.MIT_X11)
        about.set_copyright("PocketSound contributors.\n"
                            "Based on Zenith Audio by Mohd Uwais Ghosi (MIT licence).")
        about.run()
        about.destroy()

    def quit(self):
        Gtk.main_quit()


def main():
    app = App()
    # With a tray icon, "--show" opens the window too (the app launcher passes it; login autostart doesn't).
    if AppIndicator is None or "--show" in sys.argv:
        app.open_window()
    Gtk.main()


if __name__ == "__main__":
    main()
