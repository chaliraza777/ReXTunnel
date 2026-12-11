ReX Tunnel 1.0.11

- 1.0.11: DNS tunnels use UDP 53 again exactly like before (the automatic switch to DNS over HTTPS is removed). If you pick DoH / DoT yourself, it now uses a Chrome fingerprint and the phone's own certificates.


- 1.0.10: no more reconnect right after connecting (Android reported the same network again); OpenVPN TCP_NODELAY on (lower ping).
- **OpenVPN (new):** import the .ovpn file from your panel (Add → Import from file, or "Open with ReX Tunnel") and tap ▶. Runs the real OpenVPN 2.6 engine; nothing to edit.
- **Disconnect always stops everything:** DNS tunnel / UDP Custom engines are now killed for sure (no more data running in the background until the app is cleared). Disconnecting while it is still connecting also stops cleanly.
- **Auto reconnect (on by default):** after an error it tries again every 3 s; Wi-Fi ↔ mobile data switches reconnect in about a second; if the server stops answering for 45 s it reconnects by itself. Settings → Auto reconnect.
- **🎮 Game mode** (button above ▶, long press for details): Mux and Fragment off, UDP never blocked, MTU 1400, live ping on the main screen. Your own settings come back when it is off.
- Subscription data / days-left card refreshes by itself (every 30 min when the app is opened).
- Fixed: tapping the widget or quick tile twice could start two engines.
- 1.0.8: the Rex Toggle widget looks like an app icon; faster DNS (cached), keepalive on the tunnel.
