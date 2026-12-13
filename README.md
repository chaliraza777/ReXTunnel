<p align="center"><img src="docs/logo.png" alt="ReX Tunnel" width="120"></p>

<h1 align="center">ReX Tunnel</h1>

<p align="center">A simple, fast, open-source VPN client for <b>your own servers</b> — ReXUI panels and any V2Ray panel.<br>Light &amp; dark theme. Android 8+.</p>

<p align="center">
<a href="https://github.com/chaliraza777/ReXTunnel/releases/latest"><img src="https://img.shields.io/github/v/release/chaliraza777/ReXTunnel?label=download" alt="Latest release"></a>
</p>

---

## Download

Get the latest APK from the [**Releases**](https://github.com/chaliraza777/ReXTunnel/releases/latest) page and install it. Works on Android 8 (SDK 26) and newer, `arm64-v8a` and `armeabi-v7a`.

## Protocols

Everything runs straight to **your own server** — there are no payload, bug-host or custom-SNI tricks.

| Group | Types |
|-------|-------|
| V2Ray | VLESS (TCP / WS / gRPC / XHTTP / HTTPUpgrade / Reality / Vision / Encryption), VMess, Trojan, Shadowsocks |
| Proxy | SOCKS5, HTTP proxy |
| UDP | Hysteria2 (port hopping + salamander), WireGuard, UDP Custom |
| DNS tunnels | SlowDNS (DNSTT), VayDNS, Slipstream, V2Ray + DNS |
| OpenVPN | Import the `.ovpn` file from your panel and connect (real OpenVPN 2.6 engine; the file runs as it is) |

## Features

- **Add any way** — paste a link, scan a QR, import a file, "Open with", or add a **subscription** (its own tab, pull to refresh). Tap a `rexssh`-free config to connect.
- **Subscriptions** show data used / limit / days left; each config shows its own data usage.
- **Auto reconnect** (on by default): retries every 3 s, reconnects in about a second when Wi-Fi ↔ mobile data changes, and by itself when the server stops answering. **Disconnect always stops every engine.**
- **Rules**: block ads / torrent, Saudi / Pakistan sites direct, your own site lists (direct, block, always VPN).
- **Private by default**: local proxy ports are closed unless proxy tethering is on.
- **🎮 Game mode**: low-ping settings in one tap (Mux / Fragment off, UDP never blocked, MTU 1400, live ping).
- **Rex Toggle widget** (looks like an app icon) to connect / stop from the home screen.
- **Ping** every config, or turn on continuous ping (⚡) in the log. Live **speed + session data** in the notification.
- **Quick Settings toggle** and app-icon shortcuts to connect/stop. **Per-app proxy**, connect on start, proxy tethering.
- **Locked config export** for providers: hide your server details and optionally lock to a device, set an expiry, or block root / packet sniffers / virtual apps. Locked configs open only in the original signed app. Honest note: this stops casual copying, not a skilled reverse engineer (the key is inside the app).
- Edit every field by hand; Host and SNI stay your own server.

## For providers (ReXUI)

ReXUI panels hand these configs out ready-made — add your subscription link in the app and everything fills in. Works with any standard V2Ray subscription too.

## Build

GitHub Actions builds the APK ([`.github/workflows/build.yml`](.github/workflows/build.yml)): it pulls the Xray core ([AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)) and builds the DNS-tunnel engines (dnstt, VayDNS, Slipstream), the UDP Custom client and OpenVPN (with OpenSSL, Android build) from source. Release builds are obfuscated (R8).

- `[release]` commit → real release, version from the `VERSION` file.
- `[beta]` commit → test pre-release `v0.1.<run>`.

## Credits

Xray core via [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite). [OpenVPN 2.6](https://github.com/OpenVPN/openvpn) with [OpenSSL](https://github.com/openssl/openssl). DNS tunnels: [dnstt](https://www.bamsoftware.com/software/dnstt/), VayDNS, Slipstream. SSH via [JSch (mwiede)](https://github.com/mwiede/jsch).

> ReX Tunnel is for connecting to servers you own or are allowed to use.

## License

ReX Tunnel is free software under the **GNU General Public License v3.0**, with **additional terms under section 7(b)** (see [NOTICE](NOTICE)): a copy or changed version must stay GPL-3.0 with its source public, keep the copyright **© 2026 Ali (chaliraza777)**, show "Based on ReX Tunnel by Ali (chaliraza777)" in the app, and not use the ReX Tunnel name or logo as its own.

Locked configs: the app hides server details from normal users, but the key ships inside the app, so this is protection against casual copying, not strong secrecy.

Security problem? Please report it privately: see [SECURITY.md](SECURITY.md).

© 2026 Ali ([chaliraza777](https://github.com/chaliraza777))
