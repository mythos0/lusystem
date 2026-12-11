# LuSystem Premium Server Integration (owner's Windows PC)

Describes how the owner's Windows server (`lusystem-server` repo) serves premium
content and realtime notifications to LuSystem players.

## Topology

```
Android phones ──HTTPS──> Cloudflare edge ──tunnel──> cloudflared.exe (owner PC)
                                                    └> LuSystem Server (Kestrel, 127.0.0.1:8787)
                                                        ├─ Player registry (online/offline, match status)
                                                        ├─ Premium obj memory dir  (%LOCALAPPDATA%\LuSystemServer\premium\)
                                                        ├─ Notification images dir (…\assets\)
                                                        └─ GitHub updater (writes server/tunnel.json in mythos0/lusystem)
```

- The server binds **localhost only**; the only public exposure is the Cloudflare
  tunnel. Nothing else is opened on the LAN.
- On every tunnel start (and every URL change), the server pushes
  `{"url":...,"serverPublicId":...,"updatedAt":...,"sig":...}` to
  `server/tunnel.json` in this repo via the GitHub API (token configured in server
  Settings). Phones auto-discover the link, verify the signature, and reconnect.

## Premium obj memory dir

Each item is a triple:

```
premium/
  board_royal.obj          # asset payload (JSON / PNG / ZIP depending on type)
  board_royal.meta.json    # {id,name,type,version,hotApply,desc}
  board_royal.png          # icon
```

The dashboard shows this directory, its size, per-item metadata editor, and an
"Open folder" button. Adding an item = pick the `.obj` payload + icon + fill
metadata; the item immediately appears in every player's catalog (`catalog_changed`).

## Requests → approval → direct upload to the player's phone

1. Player taps **Request** in the shop → `POST /api/premium/request`.
2. Dashboard **Requests** page shows it (player, device, item, time).
3. Owner approves → server marks the grant, then **pushes a `grant` event** over the
   held long-poll; the phone downloads the obj through the tunnel into its own game
   obj memory dir and hot-applies it. The dashboard shows the delivery ack in
   realtime. Denial sends a `denied` event with an optional reason.

## Gifting (all active users or selected users)

Dashboard **Gifts** page: pick item → pick targets (multi-select, or "all active") →
Send. Every targeted phone receives a signed `gift` event instantly and installs the
item exactly like an approval. Grant history is kept per player.

## Realtime custom notifications with images

Dashboard **Notifications** page: title, body, attach any local image, target =
broadcast or selected players. Images are stored server-side and served through the
tunnel to authenticated sessions only. Phones show an in-app rich overlay and an
Android system notification (big-picture style when an image is attached). Delivery
and ack status is shown on the dashboard.

## Player / device data shown on the dashboard

- identity: player name, deviceId, device model, Android version, app version
- presence: online (valid LXA session + fresh poll ≤ 60 s) / offline, last seen, IP
- match status: idle / in lobby / playing (mode + player count) / finished
- inventory: owned premium items, pending-restart items

## Server data locations (Windows)

| Path | Content |
|---|---|
| `%LOCALAPPDATA%\LuSystemServer\settings.json` | port, LuKey/ServerSecret, GitHub repo+token, cloudflared config |
| `…\LuSystemServer\players.json` | player registry & grants (auto-saved) |
| `…\LuSystemServer\premium\` | premium obj memory dir |
| `…\LuSystemServer\assets\` | notification images |
| `…\LuSystemServer\logs\` | rotating logs |
