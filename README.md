<p align="center"><img src="docs/banner.png" alt="ReX Tunnel" width="100%"></p>

<p align="center"><b>A simple, fast, open-source VPN client for your own servers</b> —<br>
<a href="https://github.com/chaliraza777/ReXUI">ReXUI</a> panels and any V2Ray panel. No tricks, straight to your server.</p>

<p align="center">
<a href="https://github.com/chaliraza777/ReXTunnel/releases/latest"><img src="https://img.shields.io/github/v/release/chaliraza777/ReXTunnel?style=for-the-badge&label=version&color=7c3aed" alt="Latest version"></a>
<a href="https://github.com/chaliraza777/ReXTunnel/releases"><img src="https://img.shields.io/github/downloads/chaliraza777/ReXTunnel/total?style=for-the-badge&color=16a34a&label=downloads" alt="Downloads"></a>
<a href="#-license"><img src="https://img.shields.io/badge/license-GPL--3.0-1677ff?style=for-the-badge" alt="License GPL-3.0"></a>
<img src="https://img.shields.io/badge/Android-8%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8+">
</p>

<p align="center">
<a href="#-download"><b>⬇️ Download</b></a> &nbsp;·&nbsp; <a href="#-protocols"><b>🔌 Protocols</b></a> &nbsp;·&nbsp; <a href="#-features"><b>✨ Features</b></a> &nbsp;·&nbsp; <a href="#-for-providers"><b>🚀 Providers</b></a> &nbsp;·&nbsp; <a href="#-rex-family"><b>🧩 ReX family</b></a> &nbsp;·&nbsp; <a href="#-license"><b>📄 License</b></a>
</p>

<p align="center"><b>🌗 Light &amp; dark theme · No ads · No analytics · No account</b></p>


<p align="center">
<a href="https://github.com/chaliraza777/ReXUI"><img src="https://img.shields.io/badge/ReXUI%20Panel-server%20panel-16a34a?style=for-the-badge&logo=linux&logoColor=white" alt="ReXUI Panel"></a>
<a href="https://github.com/chaliraza777/ReXUI-App"><img src="https://img.shields.io/badge/ReXUI%20App-manage%20panels-1677ff?style=for-the-badge&logo=android&logoColor=white" alt="ReXUI App"></a>
<a href="https://github.com/chaliraza777/ReXTunnel"><img src="https://img.shields.io/badge/ReX%20Tunnel-VPN%20for%20users-7c3aed?style=for-the-badge&logo=android&logoColor=white" alt="ReX Tunnel"></a>
</p>

---

## ⬇️ Download

Get the latest APK from **[Releases](https://github.com/chaliraza777/ReXTunnel/releases/latest)** and install it.

- Android 8 (SDK 26) or newer · `arm64-v8a` and `armeabi-v7a`
- The in-app update check offers new versions; configs and settings stay

## 🔌 Protocols

Everything runs straight to **your own server** — no payload, bug-host or custom-SNI tricks.

<p align="center">
<b>V2Ray (Xray)</b><br>
<img src="https://img.shields.io/badge/VLESS-1677ff?style=for-the-badge" alt="VLESS"> <img src="https://img.shields.io/badge/VMess-1677ff?style=for-the-badge" alt="VMess"> <img src="https://img.shields.io/badge/Trojan-1677ff?style=for-the-badge" alt="Trojan"> <img src="https://img.shields.io/badge/Shadowsocks-1677ff?style=for-the-badge&logo=shadowsocks&logoColor=white" alt="Shadowsocks"> <img src="https://img.shields.io/badge/Reality-1677ff?style=for-the-badge" alt="Reality"> <img src="https://img.shields.io/badge/XHTTP-1677ff?style=for-the-badge" alt="XHTTP"> <img src="https://img.shields.io/badge/WS-1677ff?style=for-the-badge" alt="WS"> <img src="https://img.shields.io/badge/gRPC-1677ff?style=for-the-badge" alt="gRPC"> <img src="https://img.shields.io/badge/HTTPUpgrade-1677ff?style=for-the-badge" alt="HTTPUpgrade">
<br><br><b>VPN &amp; UDP</b><br>
<img src="https://img.shields.io/badge/OpenVPN-EA7E20?style=for-the-badge&logo=openvpn&logoColor=white" alt="OpenVPN"> <img src="https://img.shields.io/badge/WireGuard-88171A?style=for-the-badge&logo=wireguard&logoColor=white" alt="WireGuard"> <img src="https://img.shields.io/badge/Hysteria2-0891b2?style=for-the-badge" alt="Hysteria2"> <img src="https://img.shields.io/badge/UDP%20Custom-0891b2?style=for-the-badge" alt="UDP Custom">
<br><br><b>DNS tunnels &amp; proxy</b><br>
<img src="https://img.shields.io/badge/SlowDNS-7c3aed?style=for-the-badge" alt="SlowDNS"> <img src="https://img.shields.io/badge/VayDNS-7c3aed?style=for-the-badge" alt="VayDNS"> <img src="https://img.shields.io/badge/Slipstream-7c3aed?style=for-the-badge" alt="Slipstream"> <img src="https://img.shields.io/badge/V2Ray%20%2B%20DNS-7c3aed?style=for-the-badge" alt="V2Ray + DNS"> <img src="https://img.shields.io/badge/SOCKS5-374151?style=for-the-badge" alt="SOCKS5"> <img src="https://img.shields.io/badge/HTTP%20proxy-374151?style=for-the-badge" alt="HTTP proxy">
</p>

OpenVPN: import the `.ovpn` file from your panel and connect — the file runs exactly as it is (real OpenVPN 2.6 engine).

## ✨ Features

### ➕ Add & connect
- Paste a link, scan a QR, import a file, "Open with", or add a **subscription** (own tab, pull to refresh)
- Subscriptions show data used / limit / days left; each config shows its own usage
- **Auto reconnect** (on by default): Wi-Fi ↔ mobile data in about a second, and when the server stops answering

### 🎮 Speed & games
- **Game mode** in one tap: Mux / Fragment off, UDP never blocked, MTU 1400, live ping
- **Ping** every config, or continuous ping (⚡) in the log; live speed and session data in the notification

### 🛡️ Rules & privacy
- Block ads / torrent, Saudi / Pakistan sites direct, your own site lists (direct, block, always VPN)
- Local proxy ports stay closed unless proxy tethering is on
- **Per-app proxy**, connect on start, proxy tethering

### 📱 Shortcuts
- **Rex Toggle widget** (looks like an app icon), Quick Settings tile and app-icon shortcuts to connect / stop

## 🚀 For providers

ReXUI panels hand these configs out ready-made — add your subscription link and everything fills in. Any standard V2Ray subscription works too.

**Locked configs:** hide your server details and optionally lock to a device, set an expiry, or block root / packet sniffers / virtual apps. They open only in the original signed app. Honest note: this stops casual copying, not a skilled reverse engineer (the key is inside the app).

## 🛠️ Build

GitHub Actions builds the APK ([`build.yml`](.github/workflows/build.yml)): Xray core ([AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)), the DNS-tunnel engines (dnstt, VayDNS, Slipstream), the UDP Custom client and OpenVPN with OpenSSL, all built from source. Release builds are obfuscated (R8).

- `[release]` commit → release, version from the `VERSION` file
- `[beta]` commit → test pre-release

<details>
<summary><b>Credits</b></summary>

Xray core via [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite). [OpenVPN 2.6](https://github.com/OpenVPN/openvpn) with [OpenSSL](https://github.com/openssl/openssl). DNS tunnels: [dnstt](https://www.bamsoftware.com/software/dnstt/), VayDNS, Slipstream. SSH via [JSch (mwiede)](https://github.com/mwiede/jsch).
</details>

> ReX Tunnel is for connecting to servers you own or are allowed to use.

## 🧩 ReX family

<p align="center">
<a href="https://github.com/chaliraza777/ReXUI"><img src="https://img.shields.io/badge/ReXUI%20Panel-server%20panel-16a34a?style=for-the-badge&logo=linux&logoColor=white" alt="ReXUI Panel"></a>
<a href="https://github.com/chaliraza777/ReXUI-App"><img src="https://img.shields.io/badge/ReXUI%20App-manage%20panels-1677ff?style=for-the-badge&logo=android&logoColor=white" alt="ReXUI App"></a>
<a href="https://github.com/chaliraza777/ReXTunnel"><img src="https://img.shields.io/badge/ReX%20Tunnel-VPN%20for%20users-7c3aed?style=for-the-badge&logo=android&logoColor=white" alt="ReX Tunnel"></a>
</p>

<p align="center"><b>ReXUI Panel</b>: one-file VPS panel for SSH, V2Ray, OpenVPN, UDP, WireGuard and DNS tunnels.<br><b>ReXUI App</b>: all your ReXUI servers in one Android app (users, online, alerts, backups).<br><b>ReX Tunnel</b>: the VPN app for your users: subscriptions, V2Ray, DNS tunnels, UDP Custom, Hysteria2, WireGuard and OpenVPN, with Game mode.</p>

## 📄 License

ReX Tunnel is free software under the **GNU General Public License v3.0**, with **additional terms under section 7(b)** (see [NOTICE](NOTICE)): a copy or changed version must stay GPL-3.0 with its source public, keep the copyright **© 2026 Ali (chaliraza777)**, show "Based on ReX Tunnel by Ali (chaliraza777)" in the app, and not use the ReX Tunnel name or logo as its own.

Security problem? Please report it privately: see [SECURITY.md](SECURITY.md).

<p align="center">Made with 💜 by <a href="https://github.com/chaliraza777">Ali (chaliraza777)</a> · Part of the <a href="https://github.com/chaliraza777/ReXUI">ReXUI</a> family</p>
