# LuSystem

**The best Ludo game for Android** — play together on one phone, over the same WiFi,
over a phone hotspot, over Bluetooth, or through a Cloudflare tunnel — with smart AI
opponents and a live premium item economy powered by your own Windows server.

![platform](https://img.shields.io/badge/platform-Android%2024%2B-arm64) ![license](https://img.shields.io/badge/license-MIT-blue)

## Features

- Classic 4-player Ludo with configurable rules (see [GAME_PLAN.md](GAME_PLAN.md))
- Pass & Play (1 phone), vs AI (3 difficulty levels), any mix of human/AI seats
- **Same WiFi multiplayer** — host on one phone, others join
- **Hotspot share** — host starts an Android local hotspot, friends connect, play offline
- **Bluetooth multiplayer** — RFCOMM, no network needed at all
- **Tunnel share** — host runs the bundled official Cloudflare `libcloudflared`
  (arm64) and shares a `trycloudflare.com` join link
- **Premium shop** backed by the owner's Windows server ([lusystem-server](https://github.com/mythos0/lusystem-server)):
  request premium boards / tokens / dice / effect packs, receive **gifted items in
  realtime** and use them instantly — no app restart needed for live item types
  (restart-required types show a clear prompt)
- **Realtime server notifications with images** (broadcast or targeted)
- Passwordless custom auth (**LXA-1**, see [AUTH_SPEC.md](AUTH_SPEC.md))
- Auto-discovery of the server's current tunnel link via `server/tunnel.json`

## Docs

| Doc | Content |
|---|---|
| [GAME_PLAN.md](GAME_PLAN.md) | Full game plan: rules, modes, AI, UX, permissions, premium economy, testing, release |
| [AUTH_SPEC.md](AUTH_SPEC.md) | LXA-1 passwordless handshake spec |
| [NETWORK_PROTOCOL.md](NETWORK_PROTOCOL.md) | Game host protocol + premium server protocol |
| [PREMIUM_SERVER.md](PREMIUM_SERVER.md) | How the Windows server serves premium objs, gifts & notifications |

## Install

Grab `LuSystem-vX.Y.Z.apk` from [Releases](https://github.com/mythos0/lusystem/releases)
and install it on any Android 7.0+ (arm64) phone. The APK bundles Cloudflare
`libcloudflared` for tunnel share hosting (adds ~28 MB).

## Build

```bash
cd android
./gradlew assembleRelease   # or assembleDebug
```

Requires JDK 17+ and Android SDK 35. No third-party runtime dependencies.

## Repository layout

```
GAME_PLAN.md            full game plan (start here)
AUTH_SPEC.md            LXA-1 auth spec
NETWORK_PROTOCOL.md     wire protocol
PREMIUM_SERVER.md       premium/notify/gift server integration
server/tunnel.json      auto-updated server tunnel link (signed)
android/                the Android app (Kotlin)
docs/                   visual-check screenshots
```

## License

MIT
