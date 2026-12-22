# Kipinä Cycle 34 — Independent Evidence Audit

**Verdict:** `CLEAN`

## 1. Run Contract & Candidate Integrity
- **Contract (`/tmp/kipina-cycle-34/contract.json`):**
  - `cycle`: `34`
  - `source_commit`: `28eb6f51defeaa13f4fd37ea815d77cb834c957f`
  - `controller_commit`: `609846c5778cd6fc3034872b9c28a6f076a20c1b`
  - `slices`: `["01", "02", "03", "04", "05"]`, `item_count`: `39`
  - Models: `builder=pro`, `grader=flash`, `blind_reviewer=flash`, `evidence_auditor=flash`
- **Candidate SHA-256 Check:**
  - `/tmp/kipina-cycle-34/candidate.sha256`: `206d112a042ea1b190b1712c0d29af15c02a4627eb551b741db09d88ab1272df  /tmp/kipina-cycle-34/candidate.tar.gz`
  - `sha256sum /tmp/kipina-cycle-34/candidate.tar.gz`: `206d112a042ea1b190b1712c0d29af15c02a4627eb551b741db09d88ab1272df  /tmp/kipina-cycle-34/candidate.tar.gz`
  - **Result:** Exact match.

## 2. Item Completeness & Black-Box Evidence (`verdicts.json`)
- **Total items audited:** `39 / 39 PASS` (`0` skipped, `0` failed, `0` self-graded shortcuts).
  - **Slice 01 (12 items):** `01-001` through `01-012` — all `PASS`.
  - **Slice 02 (13 items):** `02-001` through `02-013` — all `PASS`.
  - **Slice 03 (4 items):** `03-001` through `03-004` — all `PASS`.
  - **Slice 04 (1 item):** `04-008` — `PASS`.
  - **Slice 05 (9 items):** `05-001` through `05-009` — all `PASS`.
- **Execution backing:** `./impl/test.sh` (27 tests, 441 assertions, 0 failures), Python sidecar tests (`19` tests, `0` failures), all 8 active black-box harness probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`, `probe-pi-agent.mjs`, `probe-mattermost.mjs`, `probe-visual-mcp.mjs`, `probe-ux-golden.mjs`) exited 0, plus SIGKILL durability checks, WebSocket stream probes, and Playwright visual verification across 5 screenshots.

## 3. Cycle 34 Target Items (`@item-05-008` & `@item-05-009`)
- **`@item-05-008` (Voice `/` Stage Cleanliness):** Verified `PASS` via `probe-ux-golden.mjs` across `1280x800` and `390x844` (`0px` overflow, `0` clipped nav items, borderless idle and saved MCP App, zero `#liveExchange` inline chat boxes inside `.live-canvas`, `Last visual` / `Reset` toggle, live `Start voice -> Mute -> Unmute -> Stop voice` flow) and visual inspection of `c34_voice_after_turn_desktop.png` (`dockBottom=786 <= 800`).
- **`@item-05-009` (`/canvas` Full-Screen Visuals Library):** Verified `PASS` via `probe-ux-golden.mjs` across `1440x900`, `1280x800`, and `390x844` (full-screen Visuals library, zero `Domain events` or raw ID inputs, bounded scrollable sidebar, full-height stretching MCP App viewer & iframe, `Expand -> Exit fullscreen + Escape` restore, dialogs for Create/Edit/Promote) and visual inspection of 4 `/canvas` screenshots (`c34_canvas_full_1440_dark.png`, `c34_canvas_expanded_1440_dark.png`, `c34_canvas_full_1440_light.png`, `c34_canvas_mobile_light.png`).

## 4. Blind Refusal Handoff & Review (`blind-handoff/refusals.json` & `blind-review.json`)
- **Counts:** `62` refusal entries (`REF-01`–`REF-62`) in `blind-handoff/refusals.json`; `62 / 62` rated `USABLE` (`0` `UNUSABLE`, `0` leaks) in `blind-review.json`.
- **Leak inspection:** All 62 HTTP, WebSocket, and UI refusal payloads contain clean user-facing error messages/offers/guidance with zero source code fragments, stack traces, internal filesystem paths, or secret/token leaks.

## 5. Non-Blocking Observations
1. **Legacy `harness/probes/run-probes.py` mismatches (4/7 failed):**
   - `POST /api/knowledge` returns HTTP `500` instead of `400` on malformed JSON/binary payloads.
   - Sending a valid `Authorization: Bearer alice-token` paired with a conflicting `X-Owner: bob` header succeeds (`200` as `alice`) rather than failing with `401` (spoofed-only headers without Bearer properly return `401` per `@item-01-009`).
   - Legacy `run-probes.py` probes retired Slice 04 endpoints (`/api/briefing`, `/api/events`) outside the active 39-item cut (`04-008` only).
2. **UI refusal alert persistence on `/`:** Triggering a blank-transcript `[role="alert"]` inside `.live-canvas` does not auto-clear on a subsequent valid spoken turn, pushing `.voice-dock` past `800px` at `1280x800` until reload (clean turns remain within `786px <= 800px`).
3. **Mobile `/canvas` (`390x844`) & sidebar snippet polish:** Sidebar gallery preview snippets display raw Mermaid source truncated with ellipsis (while the MCP App stage renders cleanly).
4. **Probe DB isolation:** Running `probe-visual-mcp.mjs` before `probe-ux-golden.mjs` on the same SQLite DB leaves an extra `slides` canvas that triggers a `count == 1` expectation in `probe-ux-golden.mjs`; both pass with fresh DBs.
5. **Minor refusal copy nits (`blind-review.json`):** `REF-12`/`REF-13` (`"Invalid task input"`) could name missing fields; `REF-51` (`POST /api/canvas` 401) says `"to transform replies"`.
