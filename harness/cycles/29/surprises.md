# Kipinä Cycle 29 Black-Box Grading Surprises & Environment Notes

## 1. Test Suites, Sidecar Tests & Sequential Probes All Passed
- `cd /tmp/kipina-cycle-29/grade-app/impl && ./test.sh` **PASSED**: `Ran 22 tests containing 359 assertions. 0 failures, 0 errors.` (up from 17 tests / 255 assertions in Cycle 28, adding `kipina.mattermost-test`).
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s /tmp/kipina-cycle-29/grade-app/sidecar -p 'test_*.py'` **PASSED**: `Ran 19 tests in 17.198s OK`.
- Sequential harness probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`) from `/tmp/kipina-cycle-29/grade-app/` all **PASSED** (`exit 0`).

## 2. ADR-011 Workspace UI Retirement & Mattermost Bridge (`@item-04-008`)
- `harness/probe-pi-agent.mjs` **PASSED** (`exit 0`, `"probe-pi-agent OK (@item-02-013)"`).
- `harness/probe-mattermost.mjs` **PASSED** (`exit 0`, `"probe-mattermost OK (@item-04-008 + ADR-011)"`).
- `GET /assets/workspace.js` returned HTTP `404` (`{"error":"Not found"}`).
- `POST /api/conversations/:id/voice` with unknown `contextId` returned HTTP `400` (`{"error":"Voice context is not registered.","guidance":"Omit contextId for general voice chat or use a server-registered context."}`).
- Inbound `POST /api/bridge/mattermost/message` routed through `pi-agent-sim` returning `provider: "pi"`, `model: "pi-sim/gpt-5.6-terra"`, and `conversationId`. When `pi-agent-sim` was switched to fail mode (`/_sim/fail`), inbound bridge messages failed closed with HTTP `503` (`runtime: "pi"`, actionable `guidance`) and persisted `0` fabricated turns (`turns_before === turns_after === 4`).
- Both `"approve"` and `"reject"` actions on `POST /api/bridge/mattermost/action` transitioned note status (`confirmed` / `rejected`) and updated the Mattermost post in place (`edit_at > 0`), while unauthenticated status/action/message requests returned `401` and invalid action `"bogus"` returned `400`.
- When `KIPINA_PI_AGENT_URL` was unset, `GET /api/agent/status` returned `{"configured":false,"runtime":"pi","ready":false,"model":null}` and `POST /api/bridge/mattermost/message` succeeded via offline fallback.

## 3. Playwright 12-Matrix & UI Verification (`390x844`, `768x1024`, `1280x800` × `/`, `/voice`, `/canvas`, `/knowledge`)
- All 12 viewport × route checks **PASSED** with:
  - `0` `getUserMedia` calls on initial page load
  - `0` `<script src="/assets/workspace.js">` or `workspace.js` network requests
  - `0` `Workspace` nav tab or `submitTurn` custom chat composer
  - Strictly 4 single-row nav items: `["Voice", "Canvas", "Knowledge", "Chat"]`, with `Chat` linking to `href="https://chat.example.ts.net"`
  - `0px` horizontal overflow (`scrollWidth - innerWidth === 0`) and `0` clipped nav items across mobile, tablet, and desktop
  - `GET /` opens the Voice view directly (`#mic` / `Start voice` present)
- `/knowledge` (`@item-03-004`) verified `#searchKnowledge` submissions (`topic=UX`, `q=Mika`), `#topics` rail clicks (`Architecture`, `All notes`), and note card click populating `#approveNote` / `#rejectNote` `noteId`.
- `/canvas` and `/voice` (`#voiceMcpHost`) (`@item-05-006`) verified `<iframe sandbox="allow-scripts">` with `window.origin === "null"`, `1` `ui/notifications/tool-result` per mount, `ui/notifications/host-context-changed` on `[data-theme-toggle]`, declared `tools/call` `saveCanvasEdit`, and JSON-RPC `-32601` refusal for undeclared `execShell`.
- Note: Using `page.goto(..., wait_until="load")` instead of `networkidle` is recommended because active voice/SSE pages keep background connections or listeners open; also `kipina.css` references an external Google Font (`fonts.gstatic.com`), which is non-blocking offline.

## 4. Pipecat Sidecar Streaming & Refusals (`@item-02-009`..`@item-02-012`)
- Verified `GET /api/voice/features` (`401` unauth, `200` path-free readiness), `POST /api/voice/transcribe` (`400` bogus filter, `503` unready `voxlock` with `readyAlternatives: ["rnnoise"]`, `200` `rnnoise` with `filterMetrics`, `503` Parakeet down with no Whisper fallback), `POST /api/voice/speech` (`401` unauth, `200` `audio/wav` RIFF), `GET /api/voice/diagnostics` (`401` unauth, `[]` cross-owner, bounded to `5` newest-first), and WS `/api/voice/stream` (`404` cross-owner, `503` unready `voxlock`, `409` stopped, `ready`/`vad`/`transcript` with `LocalSmartTurnAnalyzerV3`, and `transcript_empty` under `PIPECAT_SIM_EMPTY_TRANSCRIPT=1`).
- `29` verbatim refusal payloads were captured in `/tmp/kipina-cycle-29/blind-handoff/refusals.json`.
