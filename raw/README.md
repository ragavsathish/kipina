# Immutable Source Evidence (`raw/`)

Kipinä distills its domain rules from the pinned v1 evidence archive recorded in
`ragavsathish/agent-workload-platform-v2` (`raw/v1/SHA256SUMS` and `raw/orc/SHA256SUMS`)
without duplicating multi-megabyte source snapshots into this repository.

When a new domain question arises, cite the exact v1 source file or place a small,
read-only excerpt under `raw/` with a matching `SHA256SUMS` entry.

## UX Golden Reference Screenshots (`raw/ux-goldens/`)

Captured directly from `ragavsathish/agent-workload-platform-v2` as immutable visual targets for Kipinä:

- `ux-goldens/awp-v2-client-desktop.png` — Live Voice / Interactive Canvas desktop (`1320×840`): `PiAppHeader` with `[P]` mark + `READY` dot + icon nav, full-bleed `LIVE RESPONSE` canvas, and docked bottom voice bar (`Start when you are ready`, `CONTEXT`, `Compact`, `Start conversation`).
- `ux-goldens/awp-v2-client-mobile.png` — Live Voice mobile (`390×844`): icon-only header nav, full-height `Live response · MCP APP` canvas, and bottom voice dock.
- `ux-goldens/awp-v2-knowledge-desktop.png` — Personal Knowledge dark desktop (`Journal & knowledge`): editorial header, search + `⌘ K`, left `#` topic rail, dot-grid knowledge map, and right detail card + linked voice source capture.
- `ux-goldens/awp-v2-knowledge-mobile.png` — Personal Knowledge light mobile: crisp light palette, topic chips, map, and note detail card.
