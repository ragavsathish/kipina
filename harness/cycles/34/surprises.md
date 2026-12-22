# Kipinä Cycle 34 — Black-Box Grader Observations & Surprises

## Summary
- **Overall Result:** **39 / 39 PASS** across all active Slice 01–05 checklist items (`01-001..01-012`, `02-001..02-013`, `03-001..03-004`, `04-008`, `05-001..05-009`).
- **Automated Suites Executed:**
  - `./impl/test.sh`: 27 tests, 441 assertions, 0 failures, 0 errors.
  - `python3 -m unittest discover -s sidecar -p 'test_*.py'`: 19 tests, 0 failures.
  - All 8 active black-box harness probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`, `probe-pi-agent.mjs`, `probe-mattermost.mjs`, `probe-visual-mcp.mjs`, `probe-ux-golden.mjs`) passed with exit code 0.
  - 62 HTTP/WebSocket/UI refusal scenarios exercised and recorded in `blind-handoff/refusals.json`.

## Notable Surprises & Minor Edge Findings (Non-Blocking for the 39 Active Items, Worth Tracking)

1. **Legacy `run-probes.py` Hardening Probe Mismatches (4/7 failed in `harness/probes/run-probes.py`):**
   - **Malformed JSON returns HTTP 500 on `POST /api/knowledge`:** Sending `"{broken"` or `"\x00\x01\x02"` with `Content-Type: application/json` returned `500` instead of `400`.
   - **Paired `Authorization: Bearer alice-token` + `X-Owner: bob` returns HTTP 200 (as `alice`):** While unauthenticated requests carrying only spoofed headers (`X-Owner`, `X-Forwarded-User`, `X-Tailscale-User`) properly return `401` (satisfying `@item-01-009`), sending a valid `Bearer` token paired with `X-Owner: bob` succeeds as `alice` rather than rejecting the conflicting header with `401` as `run-probes.py` expects.
   - **Retired Slice 04 endpoints (`/api/briefing`, `/api/events`) in `run-probes.py`:** `run-probes.py` still probes `/api/briefing` (returns `404`) and `/api/events` (returns `0` events), causing its `restore-verification` and `load` checks (50/200 errors) to fail because Slice 04 items `04-001..04-007` are outside the active 39-item cut (`04-008` only).

2. **UI Refusal Alert Persistence Inside `.live-canvas` on `/`:**
   - During Playwright testing of `submitSpokenTurn`, triggering a blank-transcript refusal (`"Speak or enter a nonempty transcript before sending."`) rendered the red `[role="alert"]` at the bottom of `.live-canvas`.
   - Submitting a subsequent valid spoken turn mounted the resulting diagram in `#voiceMcpHost`, **without clearing the previous refusal alert**, which pushed the bottom `.voice-dock` slightly past `800px` at `1280×800` until the page reloaded. On a clean turn (no prior refusal alert), `dockBottom` was `786px` (`<= 800px`) with `0px` overflow.

3. **Mobile `/canvas` Visual Polish (`390×844` Light):**
   - In `c34_canvas_mobile_light.png`, `0px` horizontal overflow and full responsiveness hold cleanly, though the `12 VISUALS` metric card sits centered above `+ New visual` and the sidebar preview snippets display raw Mermaid source (`Voice[Browser Voice] --> Filter[VoxLock Filter]...`) truncated with ellipsis in the gallery list cards (while the MCP App stage itself renders cleanly without raw directives or truncation).

4. **Probe DB Isolation Sensitivity (`probe-ux-golden.mjs` vs `probe-visual-mcp.mjs`):**
   - Running `probe-visual-mcp.mjs` before `probe-ux-golden.mjs` against the same SQLite DB leaves an extra `slides` canvas that triggers `probe-ux-golden.mjs` line 237 (`slides` filter expects `count == 1`). Each probe passes cleanly when given a fresh DB.

5. **Artifact Verification:**
   - All 5 Playwright proof screenshots were generated and visually inspected in `/tmp/kipina-cycle-34/shots/`:
     - `c34_voice_after_turn_desktop.png` (1280×800 Dark)
     - `c34_canvas_full_1440_dark.png` (1440×900 Dark)
     - `c34_canvas_expanded_1440_dark.png` (1440×900 Dark)
     - `c34_canvas_full_1440_light.png` (1440×900 Light)
     - `c34_canvas_mobile_light.png` (390×844 Light)
