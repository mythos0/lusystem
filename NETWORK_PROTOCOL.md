# LuSystem Network Protocol v1

Two layers:

1. **Game host protocol** — phone↔phone (Same WiFi, Hotspot, Tunnel share) and
   Bluetooth (same messages, different framing).
2. **Premium server protocol** — phone ↔ LuSystem Server (Windows) over the
   Cloudflare tunnel: catalog, requests, gifts, notifications with images, player
   status. All requests are LXA-1 authenticated (see `AUTH_SPEC.md`).

Everything is JSON (UTF-8). `org.json` on Android, `System.Text.Json` on the server.

---

## A. Game host protocol (HTTP, embedded server on the host phone)

Host runs a minimal HTTP/1.1 server on `0.0.0.0:4761` (LAN/hotspot/tunnel modes).

| Method | Path | Body / Query | Reply |
|---|---|---|---|
| GET | `/api/ping` | — | `{"ok":true,"name":...,"game":"lusystem","proto":1}` |
| POST | `/api/join` | `{"name":...,"deviceId":...}` | `{"ok":true,"playerId":0..3,"color":"red","seatTtl":120}` |
| GET | `/api/lobby` | `?rev=N` (long-poll 15 s) | `{"rev":N,"seats":[...],"rules":{...},"started":false}` |
| POST | `/api/leave` | `{"playerId":...}` | `{"ok":true}` |
| POST | `/api/start` | `{"playerId":...}` (host only) | `{"ok":true}` or 409 |
| GET | `/api/state` | `?playerId&sinceSeq` (long-poll 20 s) | `{"seq":N,"events":[...]}` (see event list) |
| POST | `/api/move` | `{"playerId","token":0..3}` (choice among legal moves for the just-rolled dice) | `{"ok":true}` / 409 with reason |
| POST | `/api/status` | `{"playerId","status":"idle\|lobby\|playing\|finished"}` | `{"ok":true}` |

Host-authoritative: **only the host rolls dice** and advances state; clients render
the event log. Every event carries a monotonic `seq`; clients long-poll with their
last `seq`, so reconnects replay losslessly.

### Game events
`{"seq":N,"t":"...","...":...}` with `t` ∈
`match_start` (rules, players, seed), `turn` (player, dice), `roll` (value, isSix),
`move` (player, token, path), `capture` (by, victim, cell), `no_move` (player),
`home` (player, token), `extra` (player, reason), `skip3` (player),
`win` (player, place), `match_end`, `seat_update`, `chatless_ping`.

### Bluetooth framing (RFCOMM)
Same JSON messages, framed: `4-byte big-endian length + JSON`. Host = RFCOMM server
(SPP UUID `8f1d3a20-6b4a-4c1e-9d2f-5a3b7e8c1a4d`). Request frame in, response frame
out, one at a time per socket; `/api/state` long-poll maps to a `state` request frame
with the same `sinceSeq` semantics.

### Tunnel share (Android-bundled cloudflared)
Host optionally starts `libcloudflared tunnel --url http://127.0.0.1:4761
--no-autoupdate`, parses the `https://*.trycloudflare.com` URL from stdout, and shows
it as a join code (copy/share). Guests use plain HTTPS to that URL; everything else
is identical. Quick tunnels are ephemeral — each host session gets a fresh URL.

---

## B. Premium server protocol (phone ↔ Windows server)

Base URL discovery: `GET https://raw.githubusercontent.com/mythos0/lusystem/main/server/tunnel.json`
(+ `?t=<now>` cache-buster) → verify `sig` → base URL.

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/hello` | LXA handshake (see AUTH_SPEC.md) |
| GET | `/api/events?deviceId&since` | **long-poll 25 s** — realtime push channel (notifications, gifts, grants, denials, catalog updates) |
| POST | `/api/status` | match status heartbeat (`idle/in-lobby/playing(n)/finished`), sent on change + every 30 s while active |
| GET | `/api/premium/catalog` | item list `{id,name,type,version,hotApply,desc,iconUrl,owned,requested}` |
| POST | `/api/premium/request` | `{"itemId":...}` → queued for owner |
| GET | `/api/premium/item/{id}/obj` | signed obj payload (LXA session required) |
| GET | `/api/premium/item/{id}/icon` | item icon PNG |
| GET | `/api/assets/img/{imageId}` | notification image (LXA session required) |
| POST | `/api/ack` | `{"eventIds":[...]}` — ack events (removes from queue) |
| GET | `/api/notifications` | my notification history (last 50) |

### Push event types (`/api/events`)

| type | payload | client action |
|---|---|---|
| `notification` | `{eventId,title,body,imageUrl?,ts}` | rich in-app overlay + system notification (big-picture if image) |
| `gift` | `{eventId,itemId,name,type,version,hotApply,objUrl,iconUrl,sig}` | download obj+icon, verify sig, install to obj memory dir, **hot-apply live** or prompt restart |
| `grant` | same as gift (request approved) | same + "Request approved!" |
| `denied` | `{eventId,itemId,name,reason}` | in-app toast |
| `catalog_changed` | `{}` | refresh shop on next open |

Delivery is at-least-once with 7-day retention until acked; per-device cursor `since`.

### Client behavior on gift (the "no restart" rule)

1. verify `sig`, check `meta.version` > installed version (skip if stale)
2. stream obj → `filesDir/premium/<itemId>/<itemId>.obj`, icon → `icon.png`, write `meta.json`
3. if `hotApply`: push into `ItemStore` (StateFlow) → shop/lobby/game UI recompose
   immediately; if a `board_theme`/`token_skin`/`dice_skin`/`effect_pack` is applied
   in the current match, `ThemeManager` invalidates the board → next frame renders
   the new skin **mid-match**. Show banner "Premium item received: X — applied!"
4. if `!hotApply`: mark owned-pending-restart, show dialog "Restart needed to use X".
