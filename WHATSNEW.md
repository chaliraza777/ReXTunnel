# ReX Tunnel v1.1.0 — new design ✨

- **New look**: glass design with the bottom capsule (HOME · power · status · 🎮 · LOGS), protocol chip, live speed and TOTAL, country flags
- **Subscription pages**: swipe between your subscriptions; refresh keeps your chosen config, its usage and ping
- **Speed test**: fast.com inside the app, measured through the VPN
- **Ping** works on more servers (falls back to the tunnel itself)
- **Reconnect**: Settings → Reconnect tries (10 / Unlimited) and Wait between tries (3 / 5 / 10 s)
- **Usage card** (day / week / month), IP leak test, Rex Toggle shortcut on long press
- **Notification**: new card with live speed line
- **Hold a config**: Move up / Move down / Move to top, and Rex Toggle (connect or stop exactly this config), with a lift animation
- **HOME** goes to the tab of the running config
- **All configs in Default** (Settings): the Default tab also shows every subscription's configs, with a small 📂 subscription name
- **Import** just adds the config and says so (no editor popping up)
- **Block ads on by default** (the ad list downloads once in the background)
- **App filter** in the side menu
- Bigger status-bar icon
- **OpenVPN editable**: username / password for free .ovpn files from the internet (asked right after import), and the whole config can be edited
- **Battery saving**: with the screen off the speed meter ticks every 5 s, live ping pauses, the server check runs every 60 s; WakeLock off by default
- **Stronger original-app check**: the signing certificate is read from the APK file itself, and signature-bypass tools / hooked package manager are detected (locked configs never open in a modded copy)
- **Logo**: the X now sits inside the tunnel, clear of the lines
- Locked rext:// configs from older versions keep working
- Only your own servers: no payload, bug-host or custom-SNI tricks; SSH only inside DNS tunnels (SlowDNS, VayDNS, Slipstream)

## ⬇️ Install / update

Install the APK over your current ReX Tunnel: configs, subscriptions and settings stay.
