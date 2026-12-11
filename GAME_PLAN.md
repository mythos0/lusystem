# LuSystem — Full Game Plan (v1.0)

> **LuSystem** is the best Ludo experience on Android: instant local play, same-WiFi /
> hotspot / Bluetooth / Cloudflare-tunnel multiplayer, smart AI opponents, and a live
> premium item economy powered by the owner's Windows server
> (**LuSystem Server**, see the `lusystem-server` repository).

---

## 1. Vision & pillars

| Pillar | Meaning |
|---|---|
| **Play anywhere, together** | 4 people, one phone (pass & play) or everyone's own phone over WiFi / hotspot / Bluetooth — no internet needed. Optional Cloudflare tunnel share lets a friend join from anywhere. |
| **Feels premium** | 60 fps canvas board, smooth step animations, dice physics feel, capture & victory effects, rich color themes. |
| **Smart opponents** | 3 AI difficulty levels that actually play Ludo well (not random). |
| **Live premium economy** | Premium boards / tokens / dice / effects live on the owner's Windows server. Players request items, the owner approves or gifts them, and items arrive **on the phone in realtime** — applied live, no app restart needed (or an explicit "restart needed" prompt when unavoidable). |
| **Zero-password security** | Custom **LXA-1** handshake (HMAC challenge/response with device-scoped keys) — players never type a password. |

---

## 2. Game rules specification (Classic Ludo, configurable)

### 2.1 Board
- 15×15 grid, classic cross.
- 4 home bases (6×6 corners): **Red** top-left, **Green** top-right, **Yellow** bottom-right, **Blue** bottom-left.
- 52-cell shared track (clockwise), 4 start cells (indices 0, 13, 26, 39), 4 star safe cells (8, 21, 34, 47) — 8 safe cells total.
- Per color: 6-cell home column (5 colored + center home). Token path = 57 steps: 51 on the ring (steps 0–50), 5 home column (51–55), finish = 56.
- Center 3×3 home triangle; finished tokens park there with a counter.

### 2.2 Turn rules
1. Roll one die (fair, host-authoritative in multiplayer).
2. **Enter the board with a 6** (option: also 1) from base.
3. Move one legal token clockwise exactly the rolled number.
4. **Exact roll required to finish** (step 56); overshooting home is not a legal move.
5. **Capture**: landing on a single opponent token on a non-safe cell sends it back to base.
   - A stack of ≥2 same-color tokens on one cell is **safe** (cannot be captured).
6. **Extra roll** after: rolling a 6, capturing, or bringing a token home. (Option: cap extra rolls.)
7. **Three consecutive 6s** forfeit the turn (option, default on).
8. If no legal move exists, turn passes automatically (with a short "no move" indicator).

### 2.3 Match flow
- 2–4 players. Player colors fixed by seat (R→G→Y→B order for the number of players).
- First to bring **all 4 tokens home** wins; play can continue for 2nd/3rd place (option).
- Turn timer option (15/30/45 s, auto-picks best move on timeout; default off).
- Dice are rolled by the **host device** in every networked mode — one source of truth, events broadcast to all players (deterministic log, see `NETWORK_PROTOCOL.md`).

### 2.4 Rule options (per match, host decides)
| Option | Default |
|---|---|
| Enter on 6 only (vs 6 or 1) | 6 only |
| Triple-6 forfeits turn | On |
| Stack-of-2 safe | On |
| Extra roll on capture | On |
| Extra roll on finishing a token | On |
| Continue after winner (2nd/3rd place) | On |
| Turn timer | Off |

---

## 3. Game modes

| Mode | Devices | Transport | Internet |
|---|---|---|---|
| **Pass & Play** | 1 | local | no |
| **vs AI** | 1 (+AI seats) | local | no |
| **Same WiFi** | 2–4 | host's embedded HTTP server (port 4761), players join by host IP/QR-text | no |
| **Hotspot share** | 2–4 | host starts Android **LocalOnlyHotspot**, shows SSID+password, guests connect, then same as Same WiFi | no |
| **Bluetooth share** | 2–4 | RFCOMM sockets (host discoverable, SPP UUID `8f1d3a20-...`), same JSON protocol | no |
| **Tunnel share** | 2–4 | host runs **bundled `libcloudflared`** (from `nativeLibraryDir`) → `trycloudflare.com` URL, guests join over HTTPS | yes (free quick tunnel) |
| **Premium server link** | 1 | app ↔ owner's Windows server over its Cloudflare tunnel (catalog, requests, gifts, notifications, status) | yes |

Any mix of **local seats + AI + remote humans** is allowed (e.g. 2 humans on WiFi + 1 AI).

---

## 4. AI design (3 levels)

- **Easy**: uniform random legal move.
- **Normal**: weighted heuristics — finish > capture > escape danger > enter board > advance furthest, with small noise.
- **Hard**: full heuristic scoring with lookahead of danger squares after the move
  (opponent distance-6/1 threat map), stack creation, blocking near own start,
  endgame exact-roll awareness, no noise. Runs in <1 ms per decision on a phone.

AI plays deterministically per seed when remote-synced (host-computed), so all
devices show identical decisions.

---

## 5. UX / screens / art / sound

**Screens**: Splash → Main menu → (Play: Pass&Play / vs AI / WiFi / Hotspot / Bluetooth / Tunnel) →
Lobby (seats, colors, names, remote player list, rule options) → Game → Result.
Plus: **Premium Shop**, Settings, Tunnel share panel, in-game notification overlay.

**Board rendering**: single custom `BoardView` (Canvas, Choreographer-driven):
rounded cells, colored start/home-column cells, star icons on safe cells, entry arrows,
4 base yards with slots, center home triangles, token shadows + step-by-step movement
animation (~120 ms/step), dice shake animation, capture flash, finish sparkle,
winner confetti. Premium themes recolor all of this live.

**Sound**: small synthesized set (`dice_roll`, `move_tick`, `capture`, `finish`, `win`,
`notify`) shipped in `res/raw`; premium sound packs mark `restartNeeded` (see §7).

**Localization**: English base, string resources ready for translation.

---

## 6. Android permissions (all declared, runtime-requested where needed)

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | gameplay over WiFi/tunnel + premium server |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | find host IP on LAN; start LocalOnlyHotspot |
| `NEARBY_WIFI_DEVICES` (API 33+) | hotspot/P2P without location |
| `ACCESS_FINE_LOCATION` | required by Android for BT scan < API 31 & hotspot info |
| `BLUETOOTH` / `BLUETOOTH_ADMIN` (maxSdk 30) | legacy BT connect/discover |
| `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` (API 31+) | BT multiplayer |
| `POST_NOTIFICATIONS` (API 33+) | server notifications with images |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `WAKE_LOCK` | keep host/lobby alive while hosting |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | reliable hosting (user-confirmed prompt) |

No storage, contacts, camera, or location tracking beyond what Android itself
requires for BT/hotspot. Full rationale shown to the user in Settings → About.

---

## 7. Premium item system (obj files)

### 7.1 Item model
A premium item = **obj package**: `<itemId>.obj` (the asset payload) +
`<itemId>.meta.json` (descriptor) + `<itemId>.png` (icon). Types:

| Type | Payload | Applies |
|---|---|---|
| `board_theme` | JSON palette/layout overrides + optional texture PNG | **live** |
| `token_skin` | JSON shape/colors/glow params | **live** |
| `dice_skin` | JSON colors/pip styles | **live** |
| `effect_pack` | JSON particle params (capture/finish) | **live** |
| `sound_pack` | ZIP of sounds (loaded by SoundPool at boot) | **restart needed** |

`meta.json` carries `hotApply: true|false` — the client honors it: live items are
installed into the app's **game obj memory dir** (`filesDir/premium/`) and pushed
into the running `ItemStore`/`ThemeManager` immediately; restart-required items show
a clear dialog ("Restart needed to use X"). The server dashboard can push gifts to
**all active users or selected users** at any time.

### 7.2 Flows
1. **Request**: player opens Premium Shop → catalog from server → taps *Request* →
   server queues the request → owner's dashboard shows it (player, item, time) →
   **Approve** grants + pushes the obj to that player instantly; **Deny** sends a polite notification.
2. **Gift**: owner opens Gifts page → picks item + players (or *all active*) → server
   pushes signed gift events → phones download, verify (LXA event signature), install,
   hot-apply, and show "Premium item received: X — applied!".
3. **Server upload path**: all premium obj files live in the server's **premium obj
   memory dir** (shown on the dashboard), exposed **only through the Cloudflare
   tunnel** with LXA-session auth — the server uploads (pushes) items directly into
   the requesting user's phone obj dir over that tunnel.

### 7.3 Premium Shop UX
Owned items grid with live preview; requested items show status (pending/approved);
themes apply instantly via a preview banner ("Tap to try live — changes your board now").

---

## 8. Realtime notifications with images (server → players)

- Owner composes **title + body + image** (any local image; server stores it in its assets dir).
- Target: **broadcast to all active users** or **specific selected users**.
- Delivery: held long-poll (`/api/events`) pushes instantly while a player is active;
  events persist server-side (7-day TTL) with per-device cursors, so offline players
  receive them on next connect.
- Phone UX: in-app rich overlay (image shown large) **and** an Android system
  notification (big-picture style, `POST_NOTIFICATIONS`). Tap → opens the app /
  Premium Shop. Notification history kept in-app.

---

## 9. Security — LXA-1 (no passwords)

Custom handshake, fully specified in [`AUTH_SPEC.md`](AUTH_SPEC.md):
- Shared build-time **LuKey** (256-bit) — in the APK (obfuscated) and in server settings.
- `hello` → HMAC proof (device-scoped, day-scoped key) → server challenge → session token.
- Replay protection (nonce cache + ±90 s time window), constant-time compares.
- Every event (gift/notification) is HMAC-signed; `server/tunnel.json` in this repo is
  signed so clients can verify the tunnel URL is genuinely from the owner's server.

---

## 10. Windows server (LuSystem Server) — owner software

WinUI 3 desktop app (.NET 8) + embedded Kestrel; published in the separate repo
`lusystem-server`. Dashboard features:

- **Players**: live cards — online/offline dot, player name, device model, Android
  version, app version, IP, last seen, **match status** (idle / in lobby / playing X-vs-Y /
  finished), owned premium items count.
- **Premium Catalog**: manage obj items (add .obj + icon + metadata, mark hot-apply
  vs restart-needed), shows the obj memory dir, open-folder button.
- **Requests**: approve/deny incoming item requests (auto-push on approve).
- **Notifications**: composer with image, broadcast or targeted; delivery + read log.
- **Gifts**: item + target selection (all active / chosen players), instant push, grant history.
- **Tunnel**: embedded **cloudflared** manager (quick tunnel or named tunnel token),
  auto-restart, and **auto-update of the tunnel URL to `server/tunnel.json` in this
  GitHub repo on every tunnel start** (clients auto-pick the new link).
- **Settings**: LXA secret/LuKey, port, GitHub repo+token, data dir.
- **Logs**: live ring-buffer log view.

---

## 11. Cloudflare tunnel integration

- **Android**: official `libcloudflared` (arm64-v8a, Android 24+) **bundled** in the APK
  (`jniLibs/arm64-v8a/libcloudflared.so`, ~28 MB) and executed from
  `nativeLibraryDir` for **Tunnel share** hosting (quick tunnel, no account needed).
- **Windows server**: server app manages `cloudflared.exe`; every tunnel start pushes
  the fresh URL + HMAC signature to `server/tunnel.json` here; phones auto-update the
  server link on app start and every 15 minutes, with signature verification.

---

## 12. Testing & QA plan

| Layer | Check |
|---|---|
| Engine unit tests (JVM) | rules, capture/safe/finish edge cases, 3-six rule, determinism, AI legality |
| AI test | hard AI beats easy AI ≥85% over 200 seeded games |
| Protocol test (Linux) | headless server core + scripted client: hello/LXA, events, status, catalog, request→approve→gift→install, notification with image, tunnel.json push |
| Robolectric visual test | render real `BoardView`/game UI to PNGs at multiple states; inspect |
| Android build | local release build + GitHub Actions CI on push |
| Windows build | GitHub Actions `windows-latest` builds & publishes WinUI app; core logic tested on Linux |
| Release | signed APK attached to GitHub Release; server zip attached to its Release |

---

## 13. Release plan

| Repo | Artifact |
|---|---|
| `mythos0/lusystem` | `LuSystem-v1.0.0.apk` (signed, arm64-v8a, bundled cloudflared) + docs + visual-check screenshots |
| `mythos0/lusystem-server` | `LuSystemServer-v1.0.0-win64.zip` (self-contained WinUI 3 app + `README` for cloudflared.exe) |

Versioning: semver; releases tagged `vX.Y.Z`.

---

## 14. Roadmap (post v1.0)

- v1.1: replay sharing (deterministic match log), more themes, quick-chat emotes
- v1.2: named tunnel config UI in-app, per-item trial timers
- v1.3: season leaderboard on server, rematch invites via notification deep-link
