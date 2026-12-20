# Kipinä Cycle 24 Black-Box Grading Observations & Surprises

1. **Parallel boot contention on `impl/start.sh`**:
   - Running `probe-slice01.mjs`, `probe-slice02.mjs`, and `probe-slice03.mjs` simultaneously in parallel caused all three to hit the 15-second `/health` wait timeout.
   - Running each probe sequentially (and direct `./impl/start.sh`) succeeded cleanly, with `/health` answering `{"ok":true}` in ~5 seconds.

2. **HTTP 201 vs 200 on spoken turns**:
   - `POST /api/voice/:voiceSessionId/turns` returns HTTP `201 Created` (matching `probe-slice02.mjs`'s `200 || 201` helper), whereas `POST /api/conversations/:id/turns` returns HTTP `200 OK`.

3. **Diagnostics metrics for text-only vs audio-filtered voice sessions**:
   - Stopping a voice session that only received REST `POST /api/voice/:id/turns` (no audio uploaded or streamed through the sidecar filter) persists a diagnostic summary with `latencyMs: null`, `suppressionDb: null`, and `droppedChunks: 0`.
   - Stopping any voice session that processed audio via `GET /api/voice/stream` (including `transcript_empty` turns under `PIPECAT_SIM_EMPTY_TRANSCRIPT=1`) persists concrete numeric `latencyMs: 4.2`, `suppressionDb: 6.5`, and `droppedChunks: 0`.

4. **Browser console 401/offline font noise before token unlock**:
   - When opening `/` or `/voice` in headless Chromium without Tailscale Serve headers, the initial unauthenticated background bootstrap fetch returns HTTP `401`, which cleanly surfaces the token unlock banner; offline Google Fonts / favicon requests also log a browser `net::ERR_FILE_NOT_FOUND` / 404 resource console message without any uncaught `pageerror`.

5. **Real-time echo self-barge-in guard vs real barge-in in `/voice`**:
   - Under Playwright Chromium with a valid 3.0s WAV returned from `/api/voice/speech`, injecting speech RMS (`0.35`) immediately (<200ms) after `SPEAKING` began triggered `vad` `speaking` but did **not** prematurely interrupt playback (phase remained `SPEAKING`).
   - Injecting speech RMS after the guard window (at ~800ms into `SPEAKING`) immediately paused the `blob:` audio element (`currentTime: 0.772793s`) and transitioned `#phaseLabel` from `SPEAKING` back to `LISTENING`.
