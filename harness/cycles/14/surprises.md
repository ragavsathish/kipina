# Kipinä Cycle 14 Grading Surprises & Observations

1. **Empty `KIPINA_ACP_CMD=""` vs. unset `KIPINA_ACP_CMD` (`01-011`)**:
   - Leaving `KIPINA_ACP_CMD` unset works as specified (`status: "completed"`, offline audit agent `"simulated-offline"`).
   - Setting `KIPINA_ACP_CMD=""` (empty string) causes task execution to transition to `"failed"` rather than falling back to offline simulation.

2. **Pre-spawn cancellation race window (`01-012`)**:
   - Once the `acp-sim.mjs` child process (`sh -c ...` + `node ...`) has spawned, `POST /api/tasks/:id/cancel` terminates both processes immediately (verified `< 200–300 ms`), transitions the task to `"cancelled"`, appends a `"cancelled"` audit entry, and persists `"cancelled"` across `SIGKILL` restarts.
   - However, during diagnostic probing, cancelling immediately after `status` flipped to `"running"` (before `sh -c node .../acp-sim.mjs` had spawned) returned `200 {"status":"cancelled"}` while the ACP subprocess still spawned ~1s later and stayed alive as an orphan process.

3. **`allowedTools` placement on Voice endpoints (`02-006`)**:
   - `POST /api/conversations/:id/voice` and `POST /api/voice/:id/turns` both return `allowedTools: ["read", "grep", "find", "ls"]`, and spoken turns cite `filesUsed` from the bound `KIPINA_VOICE_CONTEXTS` repository.
   - `GET /api/voice/:id` returns the raw session record (`id`, `owner_id`, `conversation_id`, `context_id`, `state`, `stop_reason`, `offer_token`, `created_at`) without `allowedTools`.

4. **`GET /voice` vs. `GET /voice/deck-widget.js` controls (`02-008`)**:
   - `GET /voice` renders single-quoted `toolname='startVoiceSession'`, `toolname='submitSpokenTurn'`, and `toolname='stopVoiceSession'` forms, with `Stop voice` styled via `.danger` (`var(--color-danger)`), while `/voice/deck-widget.js` renders the filled mic button (`🎙 Start voice`) and outlined `Stop voice` (`background:transparent;border:1px solid`) with zero `getUserMedia` calls on load.

5. **WebRTC Barge-in Latency (`02-007`)**:
   - `POST /api/voice/:id/barge-in` consistently completed in `16–22 ms` (well within the `300 ms` requirement) against `pipecat-sim.mjs`, returning `state: "listening"` and incrementing `bargeInCount`.
