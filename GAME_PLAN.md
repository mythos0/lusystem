# LuSystem — Master Game & Platform Plan

**Project:** LuSystem ("Ludo Universe System")
**Android game repo:** `mythos0/lusystem` · **Windows server repo:** `mythos0/lusystem-server`
**Version:** 1.0 · **Status:** Active development

---

## 1. Vision & Pillars

LuSystem is a modern, premium-quality Ludo game for Android with a personal Windows
server backend ("LuServer") that streams content and realtime messages to players.

1. **Gorgeous & fluid** — 60 fps canvas rendering, physics-based motion, particles, glow,
   squash-and-stretch, haptics and synthesized sound. Nothing static.
2. **Play anywhere** — 6 modes: Pass & Play, VS AI, Same-WiFi, Hotspot, Bluetooth, and
   LuServer Online (relayed through your own Windows server).
3. **Yours to customize** — deep rule settings, 6 color themes × light/dark + Material You
   dynamic color, board skins, token skins, dice skins.
4. **A living economy** — premium 3D `.obj` items live on your Windows server; players
   request them, you approve, the server streams the item straight into the player's phone.
5. **Always connected** — the app keeps a persistent Cloudflare tunnel link alive with an
   auto-restart watchdog, so the server can reach every online player at any time: realtime
   notifications with images, gifted premium items, and live gifts with no restart needed.
6. **Self-updating** — both apps check GitHub Releases, download in the background, and
   install only after the user approves.

---

## 2. Gameplay — Core Rules (classic Ludo)

- Board: classic 15×15 cross layout, 52-cell main ring, 4 home columns (5 cells + center).
- 2–4 players, 4 tokens each. Turn order clockwise: Red → Green → Yellow → Blue.
- A token leaves the yard only on a **6**. Rolling a 6 grants an extra roll.
- Tokens move clockwise; landing on an opponent's single token **captures** it (sent home),
  granting an extra roll (optional rule).
- **Safe cells**: 8 per ring (4 colored starts + 4 stars). Capturing not allowed there.
  Own tokens always stack safely on the same cell.
- Optional **blocking**: 2+ own tokens on a cell block opponents from passing.
- Three consecutive 6s forfeit the turn (optional rule).
- Entering home requires an **exact** roll count from the home entrance (optional rule).
- Finishing all 4 tokens wins; play continues for 2nd/3rd place (optional).

### 2.1 Rule customization (Settings → Rules)

| Rule | Default | Options |
|---|---|---|
| Tokens per player | 4 | 2 / 3 / 4 |
| Roll to leave yard | 6 | 6 / any |
| Extra roll on 6 | on | on/off |
| Extra roll on capture | on | on/off |
| Extra roll on reaching home | on | on/off |
| Exact roll to finish | on | on/off |
| Blocking stacks | off | on/off |
| Three 6s forfeits turn | on | on/off |
| Auto-pass when no legal move | on | on/off |
| Turn timer | off | 15s / 30s / 60s |

Presets: **Classic** (defaults) · **Quick** (2 tokens, any roll releases, no exact finish)
· **Marathon** (blocking on, no extra rolls).

### 2.2 AI opponents

Three difficulties with distinct personalities:

- **Rookie** — greedy scoring with 40% random noise; rarely sees captures.
- **Smart** — full heuristic scoring: progress, capture value, landing safety, entering
  home column, finishing, escape-from-danger.
- **Master** — adds opponent threat modeling: for each candidate move it computes the
  probability (1/6 per distance) that any opponent can capture the moved token next turn,
  weighs future mobility, and plays endgame token-priority (advance the leading token).

AI think delay 600–1200 ms with animated "thinking" indicator; never blocks the UI thread.

---

## 3. Board & Geometry

- 15×15 grid, cell coordinate `(col, row)`, origin top-left.
- Yards: 6×6 at the four corners (Red TL, Green TR, Yellow BR, Blue BL).
- Ring path: 52 cells generated programmatically and validated by unit test
  (uniqueness, adjacency, start offsets 0/13/26/39).
- Home columns: 5 colored cells per player entering the center goal.
- Safe cells at ring indices 0, 8, 13, 21, 26, 34, 39, 47.
- Rendering: `GameBoardView` (custom `View`) draws board skin (colors, path, textures,
  background) + tokens with elevation shadows + dice + effects. Zoom & pan for small
  screens; hit-testing maps touch → cell → token.

---

## 4. Game Modes

| Mode | Transport | Authority | Players |
|---|---|---|---|
| Pass & Play | same device | local engine | 2–4 |
| VS AI | same device | local engine | 1 human + 1–3 AI |
| Same WiFi | embedded HTTP server on host, UDP discovery | host device | 2–4 |
| Hotspot | same as WiFi; host phone's hotspot, clients auto-detect gateway IP | host device | 2–4 |
| Bluetooth | RFCOMM socket, JSON-line protocol | host device | 2–4 |
| LuServer Online | HTTP relay via your Windows server tunnel (LXA-secured) | host device (server relays) | 2–4 |

All network modes share one message protocol (§8), so lobby, game and chat behave
identically. The host runs the authoritative engine and broadcasts state snapshots;
clients send intents (roll, move, chat) and render snapshots.

**Same WiFi:** host runs an embedded HTTP server (port 7780) and announces itself via UDP
broadcast (port 7781) every 2 s; clients list discovered hosts by name.

**Hotspot:** the host enables the phone hotspot via system quick-settings (no restricted
APIs); the game auto-detects that the device is the DHCP gateway (typically
`192.168.43.1`), shows a big "Host at 192.168.43.x" banner, and clients joining the
hotspot discover the host automatically (same UDP discovery on the hotspot subnet).

**Bluetooth:** host advertises RFCOMM service `lusystem`; pairing handled by the system
UI; discovered devices listed by friendly name.

**LuServer Online:** host creates a room on the server, gets a 6-char code, players join
by code; the server relays messages between room members (no game logic on the server)
and tracks match status for the dashboard.

---

## 5. Premium Content System

Everything is an **item bundle**:

```
<itemId>/
  manifest.json   { id, name, type, appliesTo, version, requiresRestart, icon, author }
  <files...>      *.obj, *.mtl, *.png (textures), *.json (palette/theme)
```

Item types: `board` (skin colors + textures + background), `token` (3D `.obj` mesh),
`dice` (3D `.obj` mesh + material), `theme` (palette), `sfx` (future).

- **Free items** ship inside the APK (`assets/content/free/…`).
- **Premium items** live only on the Windows server in `PremiumLibrary/`. The app's
  Premium Store lists the server catalog (fetched through the tunnel) plus installed items.
- **Request flow:** player taps *Request* → `POST /api/premium/request` (LXA-signed) →
  the request appears on the server dashboard → owner approves → server **pushes the
  bundle directly into the player's phone** through that device's own Cloudflare tunnel
  (`POST /device/gift`, LXA-encrypted) → phone verifies signature, installs to
  `filesDir/content/<itemId>/`, emits a hot-reload event → the new board/token/dice is
  immediately usable **without app restart**. If a manifest declares
  `requiresRestart: true`, the app shows a "Restart needed" dialog instead.
- **Gift flow (server-initiated):** the server owner selects any item + any connected
  device (or *all active*) and sends it as a gift — same push path, with an in-app gift
  box animation and a system notification.
- 3D items are rendered by the app's built-in software rasterizer (`Obj3d`): `.obj`
  parser (v/vt/vn/f), `.mtl` colors, painter's-algorithm + depth-buffer, per-frame
  rotation matrices. Premium tokens/dice animate exactly like built-in ones.

---

## 6. Design System (the "best modern look")

**Material 3**, DayNight, dynamic color (Android 12+), 6 hand-tuned palettes:

| Theme | Primary | Accent |
|---|---|---|
| Classic Green | #1B7A43 | #FFC107 |
| Royal Purple | #6750A4 | #FFD24C |
| Midnight Neon | #101418 / #00E5FF | #FF4081 |
| Ocean | #0277BD | #4DD0E1 |
| Sunset | #E65100 | #FFD180 |
| Forest | #33691E | #AED581 |

Typography: Google Sans-style (system sans) — display 32/28, headline 24, body 16.

**Motion catalog (all implemented in-code):**
splash logo orbit-in · menu cards staggered entrance + press scale · board cascade
fade-in · token hop with parabolic arc + squash-stretch + trail particles + haptic ticks
· capture burst + screen shake + captured token flies home · 3D dice tumble with
deceleration + rattle sound · golden glow pulse on 6 · star sparkle on safe cells ·
confetti + fanfare on token finish · full-screen fireworks + podium on win · pulsing
halos on movable tokens + destination glow · rotating turn ring · slide-in banners with
blur backdrop · gift box open animation + shine sweep · theme crossfade.
Animation speed setting (0.5× / 1× / 2×) and "reduce motion" toggle.

**Haptics:** tick per hop, thud on capture, double-tap on six, fanfare pattern on win.
**Sound:** fully synthesized at runtime (AudioTrack) — no licensed assets: dice rattle
(filtered noise), tick (short sine burst), capture (low thud), win (arpeggio), notify
chime. Volume + mute toggles.

---

## 7. Screens

1. **Splash** — animated logo, auto-advance; checks updates + server link in background.
2. **Home** — mode cards (Pass & Play, VS AI, Same WiFi, Hotspot, Bluetooth, LuServer
   Online), profile chip (avatar/name editable), Premium Store, Settings, connection
   status pill (LuServer: Online/Offline + link quality).
3. **Lobby** — player slots (human/AI/remote), colors, rule preset + advanced rules,
   mode-specific connect UI (host list / hotspot banner / bluetooth scan / room code),
   chat when networked, start button (host).
4. **Game** — board view, dice, player dock with avatars + progress + turn ring, chat
   drawer (networked), auto-zoom, winner overlay with podium + confetti, rematch.
5. **Premium Store** — tabs: Catalog (server) / My Items; item cards with 3D preview
   rotation, owned/equipped badges, Request button, gift received banner.
6. **Settings** — Rules, Appearance (theme, dark mode, dynamic color, board/token/dice
   skin pickers), Audio & haptics, Connection (stay-connected toggle, server link info,
   tunnel state), App update (check now + channel), About.

---

## 8. Network Protocol (nearby + online)

Envelope (JSON, UTF-8): `{t:<type>, id:<msgId>, r:<roomId>, from:<playerId>, ts, d:{…}}`

| Message | Direction | Purpose |
|---|---|---|
| `hello` | client→host | join: name, avatar, color preference, appVer |
| `welcome` | host→client | player id, seat, full lobby state |
| `lobby` | host→all | lobby snapshot (players, rules, ready) |
| `start` | host→all | match starts, seed, config |
| `roll` | player→host | request dice roll (host rolls authoritative RNG) |
| `rolled` | host→all | dice value + animation seed |
| `move` | player→host | chosen move (token id) |
| `state` | host→all | full authoritative snapshot after each action |
| `chat` | any | text bubble |
| `leave` | any | graceful exit |
| `bye` | host→all | match ended, standings |

HTTP framing (WiFi/hotspot/online): `POST /room/<id>/msg` + `GET /room/<id>/poll?since=`
(long-poll 15 s). Bluetooth framing: newline-delimited JSON over RFCOMM.
Host reconciles: late joiners get `welcome` + `state`; disconnects auto-pass after timer.

---

## 9. LuServer — Windows Server Software (WinUI 3 + .NET 8)

Runs on your PC, exposed through Cloudflare Tunnel. Two processes in one app:

- **Core (headless library, cross-platform):** Kestrel API + all logic. Also runs on
  Linux for CI/tests.
- **WinUI 3 shell (Windows 10 1809+):** dashboard UI, tray icon, auto-start option.

### 9.1 Dashboard data (live)
Devices grid: name, model, Android version, app version, status (Online / Offline /
Seen Xm ago), **connection mode & match status** (in menu / in match: mode, players,
turn color, duration, moves), tunnel URL, last heartbeat. Stat cards: online devices,
active matches, pending requests, gifts & notifications sent, tunnel state.

### 9.2 Owner actions
- **Premium Requests** queue: device, item, timestamp → Approve / Deny (approve pushes
  the bundle to the device immediately).
- **Gifts:** pick item × pick device(s) (or *all active*) → send; history with delivery
  receipts.
- **Notifications:** composer — title, rich message, optional image (JPG/PNG, inlined
  ≤ 1 MB), audience = all active devices or selected devices → realtime push; history
  with per-device delivery status.
- **Catalog:** manage `PremiumLibrary/` (scan folder, add item, edit metadata).
- **Rooms:** live relay rooms (code, players, state, turns).
- **Settings:** server name, API port (default 7788), cloudflared path, autostart with
  Windows, minimize to tray, GitHub token (stored with DPAPI), repo + link file path,
  update channel, check-for-updates.
- **Logs:** live filtered log stream.

### 9.3 Tunnel & link publishing
`TunnelManager` launches `cloudflared tunnel --url http://127.0.0.1:7788
--no-autoupdate`, parses the temporary `*.trycloudflare.com` URL from output, and on
**every** (re)start of the tunnel publishes the link to GitHub:
`config/server-link.json` in the game repo via the GitHub Contents API. All active
players auto-discover the current link by polling that file (§10.4) — no manual config
ever. The tunnel auto-restarts (exponential backoff) if cloudflared dies.

---

## 10. LXA — LuSystem Exchange Auth (passwordless, server↔app only)

Goals: no passwords; only the LuServer app and the exact device can use the links;
anything captured in between (including the GitHub-published file) is useless to an
observer.

### 10.1 Device registration
1. App generates (once, at first launch): `deviceId` (UUIDv4) + **EC P-256 keypair**.
2. `POST /api/device/register` `{deviceId, ecPub, tunnelUrl, profile}` signed with a
   protocol constant key (LXA-KDF1 custom mix — the "only works between my server and
   the game" layer).
3. Server replies with `deviceSecret` (32 B random) encrypted via **ECDH**
   (ephemeral server key × device public key) through **AES-256-GCM**.
4. Every later device→server request carries headers
   `LXA-Device, LXA-Timestamp, LXA-Nonce, LXA-Signature =
   HMAC-SHA256(deviceSecret, "LXA1|DEVICE|id|ts|nonce|method|path|sha256(body)")`;
   server enforces ±120 s skew + nonce replay cache + constant-time compare.

### 10.2 Server→phone pushes (through the phone's tunnel)
Body fully **AES-256-GCM encrypted** with a key derived from `deviceSecret`
(LXA-KDF2). Headers carry `LXA-Push-*` HMAC signature. The phone's endpoint rejects
anything unsigned/invalid — knowing the `trycloudflare.com` URL is worthless without
the device secret. TLS terminates at Cloudflare edge; the tunnel carries the encrypted
payload end-to-end into the app.

### 10.3 LXA-KDF1 / KDF2 (custom mix)
KDF1: domain-separated seed → 8 rounds of rotate-xor-whiten (custom permutation
tables baked into both binaries) → HKDF-SHA256 extract/expand. KDF2: HKDF-SHA256 with
salt = "LXA1|" + deviceId. Full reference implementation in
`net/lxa/Lxa.kt` and `LuServer.Core/LxaCrypto.cs` (cross-tested for byte equality).

### 10.4 Link discovery file (`config/server-link.json`)
Published content: `{"v":1,"epoch":<unix>,"s":"<base64>"}` where `s` is
AES-256-GCM ciphertext (key from KDF1("LUSYSTEM-LINK")) of
`{"url","ts","epoch","name"}`. Apps poll the raw GitHub URL every 60 s and on
connectivity changes; outsiders see only ciphertext; the URL alone cannot call the API
without per-device LXA credentials.

---

## 11. Always-On Connection (Android)

`LuLinkService` — foreground service (type `dataSync`), started at app launch when
"Stay connected" is on (default on), plus `RECEIVE_BOOT_COMPLETED` receiver:

1. Starts the bundled **cloudflared** ARM64 binary (`libcloudflared.so` exec'd from
   `nativeLibraryDir`) with a quick tunnel pointing at the app's local push listener
   (`127.0.0.1:7782`).
2. Parses the assigned `*.trycloudflare.com` URL and **registers it with LuServer**
   (LXA-signed) — this is how the server can push directly into the phone.
3. **Watchdog (15 s):** process alive? URL still valid? heartbeat registered?
   On failure: restart cloudflared + re-register (exponential backoff, 5 attempts,
   then 5-minute retry loop). Network changes trigger immediate restart.
4. Heartbeat every 60 s carries the **match status** shown on the dashboard.
5. Fallback channel: if the phone tunnel is momentarily down, queued
   notifications/gifts are delivered via server long-poll (`GET /api/poll`) the moment
   the app reconnects — nothing is lost.
6. Persistent notification shows connection state; battery impact is minimal
   (cloudflared idle traffic is a few keepalives/min).

---

## 12. Self-Update via GitHub Releases (both apps)

- Check on launch + every 6 h + manual "Check now". Compares `versionCode`/assembly
  version against the latest release of the respective repo (GitHub API, anonymous).
- Downloads the release asset in the background (APK / server zip) and verifies
  SHA-256 against the published `checksums.txt`.
- Shows an **in-app banner + system notification**: "Update available — what's new".
- Installs **only after explicit user approval**:
  - Android: `REQUEST_INSTALL_PACKAGES` + FileProvider install intent.
  - Windows: extracts to `.update/`, runs `updater.cmd` (renames folders, restarts app).
- Updates are signed with the same key → they install over the previous version.

---

## 13. Android Permissions Matrix

| Permission | Why | Since |
|---|---|---|
| INTERNET, ACCESS_NETWORK_STATE | online play, server link, updates | all |
| ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE | LAN discovery, gateway detect | all |
| NEARBY_WIFI_DEVICES (neverForLocation) | hotspot/LAN discovery UI | 33 |
| BLUETOOTH_CONNECT, BLUETOOTH_SCAN (neverForLocation) | BT multiplayer | 31 |
| BLUETOOTH, BLUETOOTH_ADMIN, ACCESS_COARSE_LOCATION (maxSdk 30) | BT multiplayer ≤ Android 11 | ≤30 |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC | always-on link service | 34 type |
| POST_NOTIFICATIONS | notifications & gifts | 33 |
| RECEIVE_BOOT_COMPLETED | restart link service after reboot | all |
| REQUEST_INSTALL_PACKAGES | self-update install | O |
| VIBRATE, WAKE_LOCK | haptics, watchdog wakeups | all |

No location is ever collected; `neverForLocation` flags set where applicable.

---

## 14. Tech Stack & Repos

**Android** (`mythos0/lusystem`): Kotlin 2.0, minSdk 24 (matches cloudflared binary),
target/compileSdk 35, AGP 8.7, no third-party runtime dependencies (org.json,
javax.crypto, java.net only) except AndroidX (appcompat/material/recyclerview/
constraintlayout/core-ktx/lifecycle). Robolectric 4.14 for render + unit tests.
Bundled native: `jniLibs/arm64-v8a/libcloudflared.so` (28 MB).

**Server** (`mythos0/lusystem-server`): .NET 8; `LuServer.Core` (cross-platform: Kestrel,
LXA, registry, catalog, tunnel, GitHub updater) + `LuServer.WinUI` (WinUI 3 unpackaged,
Windows App SDK 1.5). CI: GitHub Actions windows-latest builds + attaches the zip to
releases. Core logic integration-tested on Linux.

**Versioning:** semver `MAJOR.MINOR.PATCH`, `versionCode` = `MAJOR*10000+MINOR*100+PATCH`.

---

## 15. Testing & QA

1. **Unit:** rules engine (all rule toggles), geometry, AI legality, LXA vectors
   (cross-language: Kotlin vectors = C# vectors), protocol encode/decode.
2. **Render smoke (Robolectric, native graphics):** real screenshots of Home, Lobby,
   Game (mid-match), Premium Store, Settings, banners → PNG files reviewed visually.
3. **Server functional (Linux):** run Core headless; scripted device simulator performs
   registration → heartbeat → premium request → admin approve → gift push →
   notification with image → link file published to GitHub; assertions on every step.
4. **Instrumented manual checklist:** each mode on real devices, BT pairing, hotspot
   with 3 phones, tunnel reconnect after airplane mode.

## 16. Release Plan

- `lusystem` — tag `v1.0.0`: signed APK asset + `checksums.txt`. CI builds on every
  push (build check only; releases are signed locally for signature stability).
- `lusystem-server` — tag `v1.0.0`: GitHub Action (triggered by release publish) builds
  the WinUI app, zips `LuServer-vX.Y.Z-win-x64.zip` (includes `cloudflared.exe`
  download note, updater, README) and attaches it to the release.
- Both apps self-update from these releases (§12).

## 17. Roadmap (post-1.0)

Ranked seasons & ELO, voice chat, 6-player board variant, item gifting between players,
server-side tournaments, plugin rules, Wear OS companion.
