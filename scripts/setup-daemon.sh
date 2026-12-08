#!/usr/bin/env bash
# ==============================================================================
# PocketSound — install the server as a systemd user service
# ==============================================================================
set -e

GREEN='\033[0;32m'
CYAN='\033[0;36m'
YELLOW='\033[1;33m'
RED='\033[0;31m'
NC='\033[0m'

echo -e "${CYAN}========================================================${NC}"
echo -e "${GREEN}     PocketSound server: systemd user service setup${NC}"
echo -e "${CYAN}========================================================${NC}"

# Check for pocketsound-server binary
SERVER_BIN="$(dirname "$0")/../server/bin/pocketsound-server"
INSTALL_BIN="$HOME/.local/bin/pocketsound-server"

if [ ! -f "$SERVER_BIN" ] && [ ! -f "$INSTALL_BIN" ]; then
    echo -e "${YELLOW}[!] Building server binary...${NC}"
    make -C "$(dirname "$0")/../server" -j$(nproc)
fi

mkdir -p "$HOME/.local/bin"
if [ -f "$SERVER_BIN" ]; then
    cp "$SERVER_BIN" "$INSTALL_BIN"
    echo -e "${GREEN}[✓] Installed binary to:${NC} $INSTALL_BIN"
fi

# Create systemd user service directory
SERVICE_DIR="$HOME/.config/systemd/user"
mkdir -p "$SERVICE_DIR"

cat << EOF > "$SERVICE_DIR/pocketsound-server.service"
[Unit]
Description=PocketSound Ultra-Low-Latency Audio Streaming Server
After=pipewire.service sound.target network.target

[Service]
Type=simple
ExecStart=%h/.local/bin/pocketsound-server --port 59100 --bitrate 320
Restart=always
RestartSec=2

[Install]
WantedBy=default.target
EOF

echo -e "${GREEN}[✓] Created service definition:${NC} $SERVICE_DIR/pocketsound-server.service"

systemctl --user daemon-reload
systemctl --user enable pocketsound-server.service
systemctl --user restart pocketsound-server.service

echo -e "${GREEN}[✓] PocketSound Server daemon enabled and started!${NC}"
echo -e "${CYAN}--------------------------------------------------------${NC}"
echo -e "Useful Commands:"
echo -e "  Status:  ${GREEN}systemctl --user status pocketsound-server${NC}"
echo -e "  Logs:    ${GREEN}journalctl --user -u pocketsound-server -f${NC}"
echo -e "  Restart: ${GREEN}systemctl --user restart pocketsound-server${NC}"
echo -e "  Stop:    ${GREEN}systemctl --user stop pocketsound-server${NC}"
echo -e "${CYAN}========================================================${NC}"
