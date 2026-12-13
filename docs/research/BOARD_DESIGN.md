# Ludo Board Design Research & 3D Remake Specification

Research phase for the board remake (v1.1). Sources: standard-rules references on the
public web, 21 real board samples fetched from online image search, and per-sample
visual analysis. This document is the single source of truth for the 3D board
rendering shipped in `BoardView.kt` / `DiceView.kt`.

## 1. How a Ludo board should be (verified standard layout)

Cross-checked against multiple rules references (Wikipedia "Ludo", LiveGameLab
complete rules, gamejim safe-squares explainer, playingblanket rules page):

- **Grid**: 15 × 15. Four 6 × 6 yards (bases) in the corners, a cross-shaped
  track of 3 columns per arm, and a 3 × 3 center home area.
- **Track**: 52 shared cells, clockwise. Each player enters at their start cell
  (colored) and travels 51 ring steps, then turns into their private home column.
- **Home columns**: 5 colored cells per player leading from the arm to the
  center; private (no opponent may enter), always safe.
- **Safe squares**: 8 per board — 4 colored start squares + 4 star squares
  (one per arm, 8 cells after each start). Both marked clearly on the board.
- **Start squares**: colored in the player's hue and sit one cell "after" the
  yard exit; entry direction marked with an arrow/chevron on classic boards.
- **Center**: 4 triangles pointing inward, one per player color, meeting at a
  small square/circle "home" hub where finished tokens park.
- **Colors**: bright red, green, yellow, blue — each player owns a corner yard,
  a start cell, a home column and a center triangle in that color.
- **Yards**: each contains 4 token slots, classically 4 circular recesses on a
  contrast plate inside the colored quadrant.

## 2. Image samples taken from online (analyzed)

21 usable samples were fetched via image search (queries: classic board, wooden
3D board, app-store style). Key findings per style family:

### Classic printed board
- Thin dark hairline borders, white/ivory base cells, colored start + home
  columns, solid black 5-point stars on safe cells.
- Yards: solid color quadrant + white/ivory plate + 4 circular slots in
  player color with a darker recessed rim.
- Center: 4-color triangle pinwheel + white hub.

### Premium wooden 3D board (physical product photos)
- Thick beveled slab (12–15 mm edge), matte oiled finish, warm pine tones
  (top ≈ #E9D9AE, side ≈ #D8C088), visible grain streaks.
- Turned-wood pawns: sphere head + tapered body + flared base; strong
  upper-left specular, ambient-occlusion contact shadow ellipse at the base.
- Dice: ivory/cream rounded cube, chamfered corners, tilted resting pose,
  soft drop shadow.

### Top-grossing app style (Ludo King & clones)
- Candy "disc" tokens: radial gradient body, darker rim, white specular dot,
  thin ownership ring under the pin; flat but glossy.
- Golden frame on deep saturated backdrop; board floats with a large soft
  drop shadow, slight rotation for depth.
- HUD conventions: colored turn-indicator border, dotted progress, name
  banners; vivid play area vs muted background.
- Glossy plastic dice with concave pips (dark rim inside each dimple) and a
  white sheen arc across the top of the face.

### Synthesis adopted for LuSystem (per-sample analysis conclusion)

> Combine the physical board's **beveled thick frame + contact-shadowed pawn
> silhouettes**, the app-style **candy dome shading + gold accents + vivid
> play area on dark backdrop**, and the classic printed board's **star safe
> cells, chevron entries and 4-triangle center**.

## 3. LuSystem 3D board specification (implemented)

All values relative to `c` = cell size (board/15).

**Frame & backdrop** (`drawFrame`)
- Outer soft drop shadow: black 38%, blur ≈ 0.30c, offset +0.10c.
- Lacquered frame ring, width ≈ 0.34c: vertical gradient
  `#3B2F1F → #241B10` (top-lit), gold hairline (#C9A227, 55%) along the
  top outer edge and the inner seam; rounded corners 0.45c.
- Play surface well: ivory vertical gradient `#F7F2E6 → #EBE2CF`, recessed
  with an inner top shadow (black 22%, 0.05c).
- Four gold rivets on the frame corners: radial gradient #FFE083 → #8A6B1B
  with a white pinpoint highlight — sells the "chunky slab" thickness.

**Track cells** (embossed raised tiles)
- Rounded rect (radius 0.20c) with vertical gradient: top +7% lightness →
  bottom −9%; 1px white 55% bevel top/left, 1px black 22% bevel bottom/right,
  0.03c offset shadow (black 16%).
- Base cells ivory; start cells + home columns in player hue (same gradient
  treatment); home-column cells darken slightly toward the center.

**Safe cells**
- Star in metallic gold gradient (#FFE083 → #C9A227), dark outline, soft gold
  radial glow underneath (18%); sits on an ivory tile.

**Yards** (`drawYards`)
- Quadrant: player-color vertical glossy gradient (top +22% → bottom −16%),
  white 45% seam line along the top edge, dark 30% seam along the bottom.
- Active turn: soft radial aura behind the yard in the player color (12%).
- Inner plate ivory with recessed inner shadow; 4 circular slots = rings in
  the player color (dark variant) around a radially-shaded recess
  (center −14%), tiny top-left rim highlight arc — like drilled holes.

**Center** (`drawCenter`)
- 4 triangles with per-color gradient toward the center; ivory 1.5px
  separators; small white hub circle with gold ring (#C9A227, 40%).
- Finished tokens (step 56) park as mini candy domes inside their triangle —
  no text counters on the board (seat cards below carry "n/4 home").

**Tokens** (`drawToken3d`)
- Contact shadow ellipse: black 30%, offset +0.10c down, squash 1.25:1.
- Dome body: radial gradient anchored upper-left —
  lighten(color, 55%) at focus → color at 58% → darken(color, 38%) at rim.
- Rim ring stroke darken 45% (7% of radius) + bright arc top-left (white 70%).
- Specular dot: white 88%, 0.16r, at (−0.30r, −0.34r); secondary sheen arc.
- Turn owner: gold double-ring aura, breathing alpha 40–75%.
- Legal move: pulsing halo in player color + radius bounce 1.00–1.12
  (120 ms sine), so movable tokens are obvious at a glance.

**Dice** (`DiceView`)
- Glossy cube face: vertical gradient white → #E8E4DA, rounded 22%,
  sheen arc across the top (white 45%), inner bottom shadow.
- Concave pips: theme pip color with a darker rim and a top-left highlight
  arc inside each dimple; drop shadow bottom-right.
- Spin: ±12° wobble + 0.94–1.0 scale oscillation; settle = quick 1.15 → 1.00
  pop (120 ms).
- Tap-to-roll: tapping the dice rolls (same path as the ROLL button).

**Entry chevrons**: player-color gradient arrow with white top bevel +
soft shadow, pointing into each home column.

**Move animation**: per-step eased hop (easeOutCubic horizontal lerp +
parabolic vertical arc peaking 0.22c) with a landing squash; capture victims
flash at landing, then fly straight back to their base slot (380 ms) with
spin-fade particles.

## 4. Source links

- Wikipedia — Ludo: https://en.wikipedia.org/wiki/Ludo
- LiveGameLab — Ludo rules complete guide: https://www.livegameslab.com/blog/ludo-rules-complete-guide
- gamejim — Ludo safe squares explained: https://gamejim.com/blog/ludo-safe-squares-explained
- playingblanket — Rules of Ludo: https://www.playingblanket.hu/en/pages/rules-of-ludo
- Image samples (OSS re-hosted, fetched 2026-12): see
  `docs/research/ludo-research-samples-manifest.json` — groups `classic`,
  `wood3d`, `applike`; 21 samples with captions and source sites.
