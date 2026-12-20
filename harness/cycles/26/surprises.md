# Kipinä Cycle 26 — Black-Box Grading Surprises & Observations

1. **`POST /api/voice/offer` authentication vs single-use `offerToken` (`@item-02-007`)**:
   - Authenticated owner calls (`Authorization: Bearer <ownerToken>`) to `POST /api/voice/offer` succeed with `200` and return the SDP answer from the local Pipecat sidecar (`audioLocalOnly: true`).
   - However, unauthenticated calls supplying only the single-use `offerToken` (tested via `Authorization: Bearer <offerToken>`, `X-Voice-Offer-Token`, query parameter `?offerToken=...`, and JSON body `offerToken`) returned `401 {"error":"Unauthenticated"}` rather than redeeming the single-use `offerToken` standalone. `GET /api/voice/:voiceSessionId` correctly omits `offerToken` from readback (`offerToken_present=False`).

2. **`GET /api/knowledge?person=...` exact match vs `?q=...` substring search (`@item-03-004`)**:
   - Filtering by `?person=Dr.%20Tuomas` returns the matching note (`200`), whereas `?person=Tuomas` returns `{"notes":[]}` (exact person string match). Keyword search `?q=Tuomas` performs substring matching and returns the note attributed to `Dr. Tuomas`.

3. **Duplicate topic tag on promoted canvas note (`@item-05-004`)**:
   - Promoting a canvas of modality `"canvas"` via `POST /api/canvas/:id/promote` returned `topics: ["canvas", "canvas"]` on `GET /api/knowledge` and `GET /api/knowledge/:id` readback (the modality `"canvas"` plus default `"canvas"` tag appear without deduplication), while `sourceCanvasId` and `conversationId` provenance are both faithfully preserved.

4. **Snake-case vs camelCase key naming on `POST /api/tasks` (`@item-01-005`..`@item-01-008`)**:
   - `POST /api/tasks` returns `"request_id"` in snake_case (e.g. `{"id":...,"request_id":"req-1",...}`), whereas Canvas, Voice, and Knowledge endpoints consistently return camelCase (`canvasId`, `conversationId`, `voiceSessionId`, `sourceCanvasId`).

5. **`item-02-011` diagnostic metrics require a filtered audio turn (`latencyMs` / `suppressionDb`)**:
   - Completing a voice session with only text-based `POST /api/voice/:id/turns` records `"latencyMs": null, "suppressionDb": null` in `GET /api/voice/diagnostics`. Completing a filtered audio turn via WebSocket `/api/voice/stream` (with `inputFilter=rnnoise`) records concrete numeric metrics (`"latencyMs": 4.2, "suppressionDb": 6.5, "droppedChunks": 0`) and preserves the 5-session newest-first ring buffer.

6. **Python sidecar fail-closed behavior on bare Linux without native filter packages (`@item-02-009`, `@item-02-010`)**:
   - Running `python3 sidecar/pipecat_voice.py --serve` directly on the grading host (outside Docker) honestly reports `"readiness":{"voxlock":false,"rnnoise":false}` with path-free reasons (`"voxlock package unavailable"`, `"rnnoise filter runtime unavailable"`) and refuses `POST /api/voice/transcribe` with `503` without silently bypassing filtering or falling back to Whisper. Ready filter execution (`rnnoise` / `voxlock`), WebRTC offers, and WebSocket `LocalSmartTurnAnalyzerV3` streaming were verified against `harness/simulators/pipecat-sim.mjs`, and all 19 sidecar unit tests (`python3 -m unittest discover -s sidecar -v`) passed including `test_stream_empty_transcript_emits_metrics_without_logging` and `test_stopped_broker_returns_503_without_whisper_fallback`.

7. **Clean idle stage vs live-turn transform on `/voice` (`@item-05-006`)**:
   - On `/voice` initial load, `#voiceMcpHost` and `[data-voice-transform]` buttons are hidden (clean idle stage) and `getUserMedia` / `AudioContext` are invoked 0 times. Only after explicit `#mic` click (which unlocks `AudioContext` in the click gesture) and a live spoken turn do the transform buttons become visible and mount the opaque-origin `<iframe sandbox="allow-scripts">` inside `#voiceMcpHost`.

8. **Playwright font CORS warning when injecting global `Authorization` headers**:
   - Setting `Authorization` globally on all browser requests triggers a CORS preflight console error on external Google Fonts (`fonts.gstatic.com`); scoping the header via `page.route("http://127.0.0.1:<port>/**", ...)` keeps third-party asset fetches clean.
