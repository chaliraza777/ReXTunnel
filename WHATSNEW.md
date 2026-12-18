# ReX Tunnel v1.1.1 🔧

- **Proxy tethering fixed**: when another VPN or proxy app keeps port 10808 / 10809 busy, the VPN no longer fails to connect ("address already in use") — tethering moves to the next free port and the log and Settings show the real address to use
- If the tethering ports still cannot be opened, the VPN connects anyway (without tethering) and tells you why
- **Require password is off by default** for proxy tethering (reset once on phones where it was left on); turn it on in Settings if you want a login
- Settings → Proxy tethering shows the ports really in use while connected
- OpenVPN configs say clearly that proxy tethering works with Xray / SSH configs
