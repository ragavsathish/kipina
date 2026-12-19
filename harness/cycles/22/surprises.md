# Cycle 22 Independent Black-Box Grader Surprises & Observations

1. **In-memory `offerToken` and cold post-restart `barge-in` latency (`@item-02-007`)**:
   - Single-use WebRTC `offerToken` returned by `POST /api/conversations/:id/voice` is stored in Core memory; if Core restarts (`SIGKILL`) between starting a voice session and submitting `POST /api/voice/offer`, the old `X-Voice-Token` is rejected with `401`. Within the same process lifetime, `X-Voice-Token` succeeds (`200` SDP answer with `c=IN IP4 127.0.0.1` and `audioLocalOnly: true`) and replaying the same token returns `401`.
   - On a freshly restarted Core JVM, the very first outbound HTTP call to `POST /api/voice/:id/barge-in` measured `400 ms` wall-clock (JVM HTTP client/route cold start), whereas subsequent barge-in calls consistently measured `11–20 ms` (sampled `[19, 15, 16] ms` in `verdicts.json`), well within the `300 ms` budget.

2. **Conversation turn schema & workspace response shape (`@item-01-009`, `@item-02-003`)**:
   - `GET /api/workspace` returns `{"conversations": [...], "tasks": [...]}` without a top-level `owner` property; owner identity is visible on `GET /api/conversations/:id` (`"owner": "alice"`).
   - `GET /api/conversations/:id` returns turns as `{"role": "owner"|"assistant", "content": "..."}` in chronological order without a `modality` field on the JSON turn object (typed and spoken turns share the same ordered `turns` array and survive `SIGKILL` restarts).

3. **Real `sidecar/pipecat_voice.py --serve` vs `pipecat-sim.mjs` on host grading VM (`@item-02-009`, `@item-02-010`)**:
   - On the host VM outside the Docker image, `python3 sidecar/pipecat_voice.py` reports `rnnoise: false` (`"rnnoise filter runtime unavailable"`) and `voxlock: false` (`"voxlock package unavailable"`), so `POST /api/voice/transcribe` against the real sidecar fails closed with `503` (zero silent filter bypass, zero Whisper fallback).
   - Against the same real `sidecar/pipecat_voice.py --serve` wired to a mock local private MLX broker (`http://127.0.0.1:<port>/v1`), `POST /api/voice/speech` returns `200` (`audio/wav`, `RIFF..WAVE`, 4844 bytes) when the broker is running and `503` (`{"error": "Kokoro speech broker is unavailable."}`) when the broker is stopped, with zero sentinel leakage into Core/sidecar logs or SQLite (`sentinelMatchesInLogs=0`, `sentinelMatchesInSqlite=0`).
   - All `13/13` unit tests in `python3 -m unittest discover -s sidecar -v` passed in `11.58s`.

4. **Shared CSS & client JS assets (`@item-01-003`, `@item-02-008`, `@item-03-003`, `@item-03-004`)**:
   - `/`, `/voice`, and `/knowledge` link `/assets/kipina.css` (`22` unique CSS custom properties referenced, `missingVars=0`) and `/assets/knowledge.js` binds clicked `.note-card` items into `#approveNote [name=noteId]` and `#rejectNote [name=noteId]` while visually distinguishing `.note-card.proposed` (`border-left: 3px solid var(--warning)`) from `.note-card.confirmed` (`border-left: 3px solid var(--accent)`).
