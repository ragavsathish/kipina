# Kipinä Cycle 28 Black-Box Grading Surprises & Environment Notes

## 1. Test Suites, Sidecar Tests & Sequential Probes All Passed
- `cd /tmp/kipina-cycle-28/grade-app/impl && ./test.sh` **PASSED**: `Ran 17 tests containing 255 assertions. 0 failures, 0 errors.` (up from 16 tests / 224 assertions in Cycle 27 with `kipina.agent-test` added).
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s /tmp/kipina-cycle-28/grade-app/sidecar -p 'test_*.py'` **PASSED**: `Ran 19 tests in 17.151s OK`.
- Sequential harness probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`) from `/tmp/kipina-cycle-28/grade-app/` all **PASSED** (`exit 0`).

## 2. Pi Runtime Agent Bridge (`@item-02-013`) & Fixed `probe-pi-agent.mjs`
- Unlike Cycle 27 (where `probe-pi-agent.mjs` failed 404 calling `POST /api/voice/start`), `harness/probe-pi-agent.mjs` now calls `POST /api/conversations/:id/voice` and **PASSED directly** (`exit 0`, `"probe-pi-agent OK (@item-02-013)"`).
- `pi-agent-sim.mjs` `/_sim/requests` confirmed `historyCount` increased `0 -> 2` across `text` -> `voice` turns on the same conversation (`contextId: "loyly"`).
- Wrong `KIPINA_PI_AGENT_TOKEN` failed closed with HTTP `503` (`{"error":"Pi agent runtime is unavailable.","runtime":"pi","guidance":"..."}`) on both `POST /api/conversations/:id/turns` and `POST /api/voice/:id/turns`, appending `0` fabricated turns in SQLite.
- Offline/unconfigured `GET /api/agent/status` returned `200 {"configured":false,"runtime":"pi","ready":false,"model":null}`.

## 3. Cycle 27 `/knowledge` Empty-Param Search/Filter Bug (`@item-03-004`) Resolved
- Cycle 27's sole failure (`@item-03-004`) is fixed in Cycle 28:
  - Direct API `GET /api/knowledge?q=&topic=UX&person=&status=` returned `200` with the matching `UX` note (not `[]`).
  - Playwright `/knowledge` UI testing confirmed `#searchKnowledge` single-field submissions (`topic=UX`, `status=confirmed`, `person=Sami`, `q=Mika`), `#topics` rail buttons (`Architecture`, `All notes`), and note card selection populating `#approveNote`/`#rejectNote` `noteId` all work end-to-end.

## 4. Playwright Browser Verification Notes (`@item-02-008`, `@item-02-012`, `@item-05-006`)
- Across `/`, `/voice`, `/knowledge`, and `/canvas`, `0` `getUserMedia` calls occurred on initial page load.
- On `/voice`, headless Chromium required an in-memory `navigator.mediaDevices.getUserMedia` stub (no hardware microphone in the container) after load to test the explicit `Start voice` click (`READY -> LISTENING`, WS `/api/voice/stream`). Under `pi-agent-sim` fail mode, `#voiceAlert` rendered the Pi `503` guidance and `#phaseLabel` returned cleanly to `LISTENING` without stalling in `THINKING`.
- On `/canvas` and `/voice` (`#voiceMcpHost` via `[data-voice-transform="diagram"]`), MCP Apps mounted inside `<iframe sandbox="allow-scripts">` with `window.origin === "null"`, received exactly `1` `ui/notifications/tool-result` per mount, synced `data-theme` (`dark -> light`) on `[data-theme-toggle]` via `ui/notifications/host-context-changed`, executed declared `tools/call` `saveCanvasEdit` (`v1 -> v2`), and refused undeclared `tools/call` (`execShell`) with JSON-RPC `-32601`.
- Note on observing iframe messages under strict CSP: injecting inline `<script>` into `GET /api/mcp-apps/resource` would conflict with `default-src 'none'`, and overwriting `iframe.contentWindow.postMessage` from the parent throws due to the opaque `"null"` origin; Playwright's `context.add_init_script` captured `window.addEventListener('message', ...)` inside the child frame cleanly without altering CSP.
