#!/usr/bin/env bash
# ==============================================================================
# PocketSound installer for Linux
# Builds the server, installs it as a systemd user service, and installs the
# PocketSound tray app (icon, app launcher entry, start at login).
# Tested families: Debian/Ubuntu, Arch, Fedora, openSUSE.
# ==============================================================================
set -e

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
CYAN='\033[0;36m'
BOLD='\033[1m'
NC='\033[0m'

echo -e "${CYAN}${BOLD}PocketSound for Linux${NC}"
echo "Your PC's sound on your phone."
echo

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

# 1. Dependencies. The server needs a compiler, PipeWire and Opus; the tray app needs GTK 3 for
#    Python, plus AppIndicator for the tray icon (optional: the window works without it).
echo -e "${YELLOW}[1/5] Installing dependencies...${NC}"
if command -v apt-get &>/dev/null; then
    sudo apt-get update -qq || true
    sudo apt-get install -y build-essential pkg-config libpipewire-0.3-dev libopus-dev python3-gi gir1.2-gtk-3.0
    sudo apt-get install -y gir1.2-ayatanaappindicator3-0.1 || echo -e "${YELLOW}    No AppIndicator package: the tray icon will be unavailable.${NC}"
elif command -v pacman &>/dev/null; then
    sudo pacman -S --needed --noconfirm base-devel pkgconf pipewire opus python-gobject gtk3
    sudo pacman -S --needed --noconfirm libayatana-appindicator || echo -e "${YELLOW}    No AppIndicator package: the tray icon will be unavailable.${NC}"
elif command -v dnf &>/dev/null; then
    sudo dnf install -y gcc-c++ make pkgconfig pipewire-devel opus-devel python3-gobject gtk3
    sudo dnf install -y libayatana-appindicator-gtk3 || echo -e "${YELLOW}    No AppIndicator package: the tray icon will be unavailable.${NC}"
elif command -v zypper &>/dev/null; then
    sudo zypper install -y gcc-c++ make pkg-config pipewire-devel libopus-devel python3-gobject-Gdk
    sudo zypper install -y typelib-1_0-AyatanaAppIndicator3-0_1 || echo -e "${YELLOW}    No AppIndicator package: the tray icon will be unavailable.${NC}"
else
    echo -e "${YELLOW}    Unknown package manager. You need: g++, pkg-config, PipeWire and Opus development"
    echo -e "    headers, and Python GTK 3 bindings (PyGObject).${NC}"
    if ! command -v pkg-config &>/dev/null || ! command -v g++ &>/dev/null; then
        echo -e "${RED}    g++ or pkg-config is missing. Install them and run this again.${NC}"
        exit 1
    fi
fi

# 2. Build the server.
echo -e "\n${YELLOW}[2/5] Building the server...${NC}"
make -C server clean
make -C server -j"$(nproc)"
if [ ! -f "server/bin/pocketsound-server" ]; then
    echo -e "${RED}    The build failed (server/bin/pocketsound-server is missing).${NC}"
    exit 1
fi

# 3. Install the server and the tray app.
echo -e "\n${YELLOW}[3/5] Installing to ~/.local...${NC}"
BIN="$HOME/.local/bin"
SHARE="$HOME/.local/share/pocketsound"
mkdir -p "$BIN" "$SHARE"
install -m 755 server/bin/pocketsound-server "$BIN/pocketsound-server"
install -m 755 gui/pocketsound_tray.py "$SHARE/pocketsound_tray.py"
rm -rf "$SHARE/icons" && cp -r gui/icons "$SHARE/icons"
ln -sf "$SHARE/pocketsound_tray.py" "$BIN/pocketsound-tray"

# App icon and launcher entry, and the tray app at login.
mkdir -p "$HOME/.local/share/icons"
cp -r gui/icons/hicolor "$HOME/.local/share/icons/"
mkdir -p "$HOME/.local/share/applications" "$HOME/.config/autostart"
install -m 644 gui/pocketsound.desktop "$HOME/.local/share/applications/pocketsound.desktop"
install -m 644 gui/pocketsound-tray-autostart.desktop "$HOME/.config/autostart/pocketsound-tray.desktop"
command -v gtk-update-icon-cache &>/dev/null && gtk-update-icon-cache -q -t "$HOME/.local/share/icons/hicolor" || true
command -v update-desktop-database &>/dev/null && update-desktop-database -q "$HOME/.local/share/applications" || true

if [[ ":$PATH:" != *":$BIN:"* ]]; then
    echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$HOME/.bashrc"
    [ -f "$HOME/.zshrc" ] && echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$HOME/.zshrc"
fi

# 4. systemd user service.
echo -e "\n${YELLOW}[4/5] Setting up the background service...${NC}"
mkdir -p "$HOME/.config/systemd/user"
install -m 644 scripts/pocketsound-server.service "$HOME/.config/systemd/user/pocketsound-server.service"
systemctl --user daemon-reload
systemctl --user enable pocketsound-server.service
systemctl --user restart pocketsound-server.service

# 5. Firewall (ufw only; other firewalls: allow UDP 59100 yourself).
echo -e "\n${YELLOW}[5/5] Firewall...${NC}"
if command -v ufw &>/dev/null && sudo ufw status | grep -q "Status: active"; then
    sudo ufw allow 59100/udp comment "PocketSound" >/dev/null 2>&1 || true
    echo "    Allowed UDP 59100 in ufw."
else
    echo "    ufw not active. If you use another firewall, allow UDP port 59100."
fi

# Start the tray app now (it also starts at every login).
if [ -n "$DISPLAY$WAYLAND_DISPLAY" ]; then
    nohup "$BIN/pocketsound-tray" --show >/dev/null 2>&1 &
fi

IP=$(ip -4 -o addr show scope global 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -n 1)
echo
echo -e "${GREEN}${BOLD}PocketSound is installed and running.${NC}"
echo -e "Open PocketSound on your phone, on the same Wi-Fi. If this PC isn't listed, enter ${BOLD}${IP:-its IP address}${NC}."
echo
echo "  App:      PocketSound in your app menu (or run: pocketsound-tray --show)"
echo "  Status:   systemctl --user status pocketsound-server"
echo "  Log:      journalctl --user -u pocketsound-server -f"
echo "  Stop:     systemctl --user stop pocketsound-server"
