#!/usr/bin/env bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BIN="$DIR/server/bin/pocketsound-server"

if [ ! -f "$BIN" ]; then
    echo "[!] PocketSound Server binary not found. Building now..."
    make -C "$DIR/server"
fi

echo "[*] Starting PocketSound Server..."
exec "$BIN" "$@"
