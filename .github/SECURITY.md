# Security Policy

## Supported Versions

Only the latest release receives security fixes.

## Reporting a Vulnerability

Please do **not** open a public issue for security problems. Use GitHub's
**private vulnerability reporting** (Security tab → "Report a vulnerability") on this repository.

## Known limitations

PocketSound currently has **no pairing, authentication or encryption**. Any device on the same
network can request the audio stream and send control packets. Only use it on networks you trust
(your home Wi-Fi or a USB tether), not on public or shared networks.
