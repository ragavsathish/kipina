# Kipinä Cycle 27 Black-Box Grading Surprises & Environment Notes

## 1. Initial Grading Sandbox Omission (`docs/` & `harness/`), Resolved on Re-unpack
- During the initial grading pass, `/tmp/kipina-cycle-27/grade-app/` contained only `impl/` without `docs/plan/tokens.json` or `harness/`. Because `kipina.ui` reads `../docs/plan/tokens.json` (which the `Dockerfile` copies alongside `impl/`), `impl/test.sh` initially failed 4 assertions (`FileNotFoundException: ../docs/plan/tokens.json`) and `/`, `/voice`, `/knowledge`, and `/canvas` returned HTTP `500`.
- After the exact same untouched candidate tarball (`687b227c4237d3312bdf0b6d33c5dcc4a06c520f2b0174bc53aa7e2fd99b4570`) was re-unpacked alongside `docs/`, `specs/`, `harness/`, and `sidecar/`:
  - `cd /tmp/kipina-cycle-27/grade-app/impl && ./test.sh` **PASSED**: `Ran 16 tests containing 224 assertions. 0 failures, 0 errors.`
  - `probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, and `probe-slice05.mjs` all **PASSED** when run sequentially from `/tmp/kipina-cycle-27/grade-app/` (note: launching all 4 Clojure probes + `test.sh` concurrently caused 15s `/health` boot timeouts due to JVM CPU contention; running them sequentially succeeded cleanly).
  - Python sidecar unit tests (`python3 -m unittest discover -s /home/antigravity/ragavsathish/kipina/sidecar -p 'test_*.py'`) **PASSED**: `19 / 19 OK`.

## 2. Genuine Functional Bug Caught in `/knowledge` UI Search/Filter (`@item-03-004`)
- While `probe-slice03.mjs` passes on isolated single-parameter API queries (`GET /api/knowledge?status=confirmed`, `?topic=User%20experience`, `?person=Sami`, `?q=Mika`), live Playwright testing on `/knowledge` exposed a real UI/API mismatch:
  - `knowledge.js` builds the search query from `new FormData(searchKnowledge)`, which always sends all 4 parameters including empty strings for unused inputs (`?q=&topic=User%20experience&person=&status=`).
  - The server does not ignore empty-string query parameters, so **every** filter submitted via the `/knowledge` Search bar or `#topics` rail returns `200 {"notes":[]}` (`0` notes):
    - `GET /api/knowledge?q=&topic=User%20experience&person=&status=` -> `0` notes (vs `1` without empty params)
    - `GET /api/knowledge?q=&topic=&person=&status=confirmed` -> `0` notes
    - `GET /api/knowledge?q=UX&topic=&person=&status=` -> `0` notes
    - `GET /api/knowledge?q=&topic=&person=Mika&status=` -> `0` notes
- Initial load of `/knowledge` (no query params) renders all notes and clicking a note card populates `#approveNote` and `#rejectNote` `noteId` inputs cleanly.

## 3. `probe-pi-agent.mjs` Route Mismatch (`POST /api/voice/start` vs `POST /api/conversations/:id/voice`)
- `harness/probe-pi-agent.mjs` fails with HTTP `404` because lines 67 and 89 call `POST /api/voice/start`, whereas `docs/plan/02-live-voice-turn/affordances.yaml` (`StartVoiceSession`) and `harness/probe-slice02.mjs` specify `POST /api/conversations/:id/voice`.
- Testing `@item-02-013` via `POST /api/conversations/:id/voice` verified all requirements:
  - `GET /api/agent/status`: `401` unauthenticated; `{configured:false,runtime:"pi",ready:false,model:null}` without `KIPINA_PI_AGENT_URL`; `{configured:true,runtime:"pi",ready:true,model:"pi-sim/gpt-5.6-terra"}` with `pi-agent-sim`, zero token or host path leaks.
  - Typed turn -> spoken turn on same conversation: `pi-agent-sim` `/_sim/requests` confirmed `historyCount` increased `0 -> 2`, `provider: "pi"`, `model: "pi-sim/gpt-5.6-terra"`, relative `filesUsed`.
  - Fail-closed `503`: Both `POST /api/conversations/:id/turns` and `POST /api/voice/:id/turns` returned `503` naming `runtime: "pi"` with actionable `guidance` and `0` added turns in SQLite (`4 -> 4`) both when `pi-agent-sim` was in fail mode and when `KIPINA_PI_AGENT_TOKEN=wrong`.
  - Playwright `/voice` UI verified `voice.js` displays the `503` guidance in `#voiceAlert` and recovers cleanly to `LISTENING` without stalling in `THINKING` (for both live stream `handleStreamTranscript` and manual `submitSpokenTurn`).

## 4. Playwright MCP Apps (`@item-05-006`) & Voice Streaming (`@item-02-012`) Verification
- `/canvas` and `/voice` mount MCP Apps inside `<iframe sandbox="allow-scripts">` (no `allow-same-origin`) with `window.origin === "null"`.
- Verified JSON-RPC 2.0 `ui/initialize` -> `ui/notifications/initialized` -> `ui/notifications/tool-input` -> **single** `ui/notifications/tool-result` (`count = 1`), Dark/Light theme toggle emitting `ui/notifications/host-context-changed` (updating iframe `data-theme="light"`), declared `saveCanvasEdit` advancing version `v1 -> v2`, and undeclared `tools/call` (`execShell`) refused with JSON-RPC `-32601`.
- On `/api/voice/stream`, `transcript_empty` requires `PIPECAT_SIM_EMPTY_TRANSCRIPT=1` on `pipecat-sim.mjs` (Core forwards `inputFilter` query param, not `simEmpty`). Completing an audio stream turn before stopping populates numeric `latencyMs` (`4.2`) and `suppressionDb` (`6.5`) in `GET /api/voice/diagnostics`.
