# LuSystem 🎲

**The Ludo Universe System** — a modern, premium Ludo game for Android with your own
Windows server backend that streams premium content and realtime messages to players.

![platform](https://img.shields.io/badge/platform-Android-3DDC84) ![api](https://img.shields.io/badge/minSdk-24-blue) ![kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF) ![license](https://img.shields.io/badge/license-MIT-green)

## Play anywhere — 6 modes

| Mode | How |
|---|---|
| **Pass & Play** | 2–4 players on one device |
| **VS AI** | 3 AI difficulties (Rookie / Smart / Master) with threat modeling |
| **Same WiFi** | host + join with automatic discovery |
| **Hotspot** | phone hotspot table play — auto gateway detection |
| **Bluetooth** | RFCOMM pairing, no internet needed |
| **LuServer Online** | relayed through your own Windows server (see below) |

## Highlights

- 60 fps custom-rendered board: hop arcs, squash & stretch, particles, 3D dice tumble,
  confetti, fireworks — plus haptics and fully synthesized sound (no asset bloat).
- Deep rule customization (tokens per player, blocking, exact finish, turn timer, …)
  with Classic / Quick / Marathon presets.
- 6 themes × light/dark + Material You dynamic color; board, token and dice skins.
- **Premium store powered by LuServer**: premium 3D `.obj` items (boards, tokens, dice)
  live on your Windows PC. Players request an item → you approve it on the server
  dashboard → the item is pushed straight into the player's phone through Cloudflare
  tunnels and becomes playable **without restart** (or with a clean "restart needed"
  prompt when required).
- **Realtime server notifications with images** — to all active players or selected ones.
- **Gift premium items** to active players anytime.
- **Always-on link**: the app keeps its Cloudflare tunnel alive with an auto-restart
  watchdog, so your server can always reach online players.
- **Passwordless custom auth (LXA)**: EC keypairs + ECDH-issued device secrets + HMAC
  request signing + AES-GCM payloads — the tunnel links are useless to anyone but your
  server and the exact device.
- **Self-updating**: the app checks this repo's Releases, downloads, and installs only
  after you approve.

The server link is published (encrypted) to [`config/server-link.json`](config/server-link.json)
by LuServer on every tunnel start — players never enter an address.

## Documentation

- Full design & architecture: [GAME_PLAN.md](GAME_PLAN.md)
- Server software: [lusystem-server](https://github.com/mythos0/lusystem-server)

## Build

```bash
git clone https://github.com/mythos0/lusystem
cd lusystem
gradle assembleRelease   # or open in Android Studio
```

Signed release APKs are attached to [Releases](https://github.com/mythos0/lusystem/releases).

## Permissions

INTERNET / network & Bluetooth (multiplayer + discovery), POST_NOTIFICATIONS (server
messages), FOREGROUND_SERVICE (always-on link), RECEIVE_BOOT_COMPLETED (restore link),
REQUEST_INSTALL_PACKAGES (self-update), VIBRATE (haptics). No location is collected.

## License

MIT — see [LICENSE](LICENSE).
