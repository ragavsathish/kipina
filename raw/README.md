# Immutable Source Evidence (`raw/`)

Kipinä distills its domain rules from the pinned v1 evidence archive recorded in
`ragavsathish/agent-workload-platform-v2` (`raw/v1/SHA256SUMS` and `raw/orc/SHA256SUMS`)
without duplicating multi-megabyte source snapshots into this repository.

When a new domain question arises, cite the exact v1 source file or place a small,
read-only excerpt under `raw/` with a matching `SHA256SUMS` entry.

## Discovery Interviews (`raw/interviews/`)

- `interviews/2026-12-03-owner-why-interview.md` — Verbatim owner discovery interview explaining **why** Kipinä exists: overcoming daily reading/listening fatigue through a calm, voice-first companion that transforms ideas across multiple modalities (voice, diagrams, interactive teacher slides, editable collaborative canvas, browser-action visibility, and creative transforms like PR-to-music) to reach informed decisions and delegate trusted agent actions.
- `interviews/2026-12-03-owner-digital-twin-and-craft-interview.md` — Verbatim owner discovery interview Part 2: long-term **digital twin / temporal personal memory** ("catch me up on what I've been working on over the last few days"), **Audience of One** (built for personal joy and control, not generic mass-market software), and **learning through technical spikes** turned into real daily features.
- `interviews/2026-12-03-owner-learning-and-attribution-interview.md` — Verbatim owner discovery interview Part 3: learning through conference talks (DDD, GOTO, CNCF, Clojure), **personification / putting a face to knowledge**, and crediting every teacher and source link (e.g. YouTube talk URLs) so personal memory keeps real human connection.
- `interviews/2026-12-03-owner-phoenix-architecture-lineage-interview.md` — Verbatim owner discovery interview Part 4: real-world attribution example crediting **Sami** (Löyly) and **Chad Fowler** (Phoenix Architecture / biology analogy) for the core principle of **frozen specs as the durable asset enabling throwaway code without throwing away the system**.
- `interviews/2026-12-03-owner-discovery-to-c4-methodology-interview.md` — Verbatim owner discovery interview Part 5: the multi-mental-model methodology bridging **Big-Picture Event Storming → Event Modeling → Bounded Contexts → C4 (`C3` Components in a Modular Monolith vs. `C2` Containers in a Distributed System)** and Technical Discovery for event-bus/infra specs.

## UX Golden Reference Screenshots (`raw/ux-goldens/`)

Captured directly from `ragavsathish/agent-workload-platform-v2` as immutable visual targets for Kipinä:

- `ux-goldens/awp-v2-client-desktop.png` — Live Voice / Interactive Canvas desktop (`1320×840`): `PiAppHeader` with `[P]` mark + `READY` dot + icon nav, full-bleed `LIVE RESPONSE` canvas, and docked bottom voice bar (`Start when you are ready`, `CONTEXT`, `Compact`, `Start conversation`).
- `ux-goldens/awp-v2-client-mobile.png` — Live Voice mobile (`390×844`): icon-only header nav, full-height `Live response · MCP APP` canvas, and bottom voice dock.
- `ux-goldens/awp-v2-workspace-conversation-desktop.png` — Workspace Conversation desktop (`1320×840`): collapsible `Sessions` sidebar, chronological `USER` / `TOOL` / `ASSISTANT` transcript, and message composer.
- `ux-goldens/awp-v2-workspace-conversation-mobile.png` — Workspace Conversation mobile (`390×844`): compact mobile header, single-column conversation thread, and bottom composer.
- `ux-goldens/awp-v2-workspace-tasks-desktop.png` — Workspace Task Board desktop (`1320×840`): running/pending/completed task cards, active task-routing indicator, progress updates, artifacts, and `New task` flow.
- `ux-goldens/awp-v2-workspace-tasks-mobile.png` — Workspace Task Board mobile (`390×844`): responsive task list and status chips.
- `ux-goldens/awp-v2-journal-review-desktop.png` — Inline Journal Review MCP App inside Voice Canvas (`1320×840`): extracted candidate decision, highlighted transcript quote, confidence score, and review progress.
- `ux-goldens/awp-v2-knowledge-desktop.png` — Personal Knowledge dark desktop (`Journal & knowledge`): editorial header, search + `⌘ K`, left `#` topic rail, dot-grid knowledge map, and right detail card + linked voice source capture.
- `ux-goldens/awp-v2-knowledge-mobile.png` — Personal Knowledge light mobile: crisp light palette, topic chips, map, and note detail card.
- `ux-goldens/awp-v2-diagnostics-desktop.png` — Audio Diagnostics dark desktop (`1320×840`): recorded voice sessions, filter variants (`raw` / `voxlock` / `rnnoise`), waveform, RMS/SNR charts, and VAD timeline.
- `ux-goldens/awp-v2-diagnostics-mobile.png` — Audio Diagnostics mobile (`390×844`): responsive audio diagnostics summary and charts.

## Qualitative Coding Archives (`raw/qda/`, Git LFS)

Immutable REFI-QDA project and codebook exports tracked via Git LFS (`.gitattributes`: `*.qdpx`, `*.qdc`) with matching checksums in `raw/qda/SHA256SUMS`:

- `qda/2026-12-kipina.qdpx` — QualCoder / REFI-QDA project archive for the December 2026 Kipinä dual-coder session synthesis (5 sources, 59 verbatim excerpts, 214 codings, 14 codes, 2 cases, 3 notes: `agreement.md`, `evidence.md`, `synthesis.md`).
- `qda/2026-12-kipina.qdc` — Standalone REFI-QDA codebook export (`2026-12-kipina`).
- `qda/SHA256SUMS` — Immutable SHA-256 digests for the archived QDA artifacts.
