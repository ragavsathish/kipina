# Kipinä Cycle 21 — Black-Box Grading Observations & Surprises

- **Candidate SHA-256:** `d5f21cf9662da0b5c930155a4e098ffb185eff78b915b60d79a659d323417891`
- **Grader:** Independent black-box Node.js harness ([`grade.mjs`](file:///tmp/kipina-cycle-21/evidence/grade.mjs)) against `impl/start.sh`, `harness/simulators/{pipecat-sim,tailscale-sim,acp-sim,mattermost-sim}.mjs`, `sidecar/pipecat_voice.py --serve` + mock local private MLX broker, and `sidecar/test_pipecat_voice.py`.

## Pass / Fail Summary by Slice (35 Total Items)

| Slice | Pass | Fail | Notes |
| :--- | :---: | :---: | :--- |
| `01-owner-session-task-core` | 12 | 0 | Full auth/isolation, Tailscale proxy, idempotency, race, ACP stdio, crash-resume, cancel + zero orphans |
| `02-live-voice-turn` | 11 | 0 | Explicit voice start, context-bound `filesUsed`, `<50ms` barge-in, WebRTC offer, VoxLock/RNNoise readiness & fail-closed 400/503, 5-session bounded diagnostics, real sidecar + mock MLX broker |
| `03-personal-knowledge-capture` | 4 | 0 | Source-linked proposed notes, owner isolation, approve/reject, keyword/topic/person/status search + SIGKILL persistence |
| `04-digital-twin-and-attribution` | 0 | 8 | Honest baseline gap: Slice 04 endpoints/UI are not implemented in this Cycle 21 candidate |
| **Total** | **27** | **8** | |

## Observed Latencies & Runtime Behavior

- **Core cold boot (`impl/start.sh` -> `GET /health` 200):** ~3.7s (`3699ms` measured).
- **Barge-in (`POST /api/voice/:id/barge-in`):** `44ms` end-to-end through Core -> `pipecat-sim`, well within the `300ms` budget.
- **Abrupt crash (`SIGKILL`) & resume (`@item-01-010`):** A slow `acp-sim` task (`ACP_SIM_MODE=slow`) killed mid-flight while `status="running"` (with 2 audit entries) automatically resumed on restart to `status="completed"` with exact ordered audit phases `accepted -> running -> trace (x4) -> completed` (no duplicated `accepted` or `completed` phases).
- **Pre-spawn & in-flight cancellation (`@item-01-012`):** Cancelling a running slow `acp-sim` task immediately terminated both `acp-sim` processes (`2 -> 0` via `pgrep`), persisted `status="cancelled"` across `SIGKILL` restart, returned `409` on repeat cancel or completed-task cancel, and left `0` orphan processes across `[0, 10, 50]ms` concurrent pre-spawn cancel races.

## API Shapes & Surprises

1. **Sidecar `--serve` CLI flag & host-env filter readiness (`@item-02-009`):**
   - Running `python3 sidecar/pipecat_voice.py` without `--serve` prints the config/readiness JSON and exits `0`; passing `--serve` starts the HTTP server.
   - Because `pipecat-ai[rnnoise]`, `onnxruntime`, and `voxlock` are installed inside the Docker image (`sidecar/Dockerfile`) rather than the bare host Python environment, running `sidecar/pipecat_voice.py --serve` directly on the host reports `readiness: {"voxlock": false, "rnnoise": false}` via Core's `GET /api/voice/features` and fails closed with `503 {"error": "Selected input filter rnnoise is not ready on this host.", "provider": "parakeet"}` on `POST /api/voice/transcribe` instead of bypassing filtering.
   - `POST /api/voice/speech` via Core -> real `sidecar/pipecat_voice.py --serve` -> mock private MLX broker returned `200` (`Content-Type: audio/wav`, `4844` bytes `RIFF...WAVE`) and returned `503 {"error": "Kokoro speech broker is unavailable."}` when the mock MLX broker stopped.
   - Running `python3 -m unittest test_pipecat_voice.py -v` in `sidecar/` verified all 11 unit/live HTTP tests (`OK` in ~9.6s), including `test_parakeet_transcribe_raw_wav_and_no_logging` and `test_stopped_broker_returns_503_without_whisper_fallback`.
   - Zero occurrences of the canary transcript (`CANARY_TRANSCRIPT_918273`), simulated transcript, or WAV `RIFF` headers appeared in Core SQLite, Core stdout/stderr, or sidecar stdout/stderr.
2. **Turn payload & readback shape (`@item-01-003`, `@item-02-003`):**
   - `POST /api/conversations/:id/turns` accepts `{message: "..."}` per `affordances.yaml`.
   - `GET /api/conversations/:id` returns `turns: [{"role": "owner"|"assistant", "content": "..."}]` without a `modality` property on JSON turn objects (though typed and spoken turns persist in order in the same conversation across `SIGKILL` restarts).
3. **Knowledge `GET /api/knowledge/export` route collision (`@item-04-006`):**
   - Because Slice 04 is not implemented, `GET /api/knowledge/export?format=jsonld` matched Slice 03's `/api/knowledge/:id` route with `id="export"` and returned `404 {"error": "Knowledge note was not found for this owner."}` rather than a generic route `404`.
4. **UI tokens (`@item-02-008`, `@item-03-003`):**
   - `GET /`, `GET /voice`, `GET /voice/deck-widget.js`, and `GET /knowledge` all return `200`, define all referenced CSS custom properties (`var(--...)` missing count `= 0`), expose all expected `affordances.yaml` toolnames and headings (`"Cited files: none yet"` on `/voice`), and keep `getUserMedia` strictly inside the explicit click handler (`b.onclick`).

## Honest Assessment of Slice 04 Baseline Gap

- In Cycle 21 (`regen_scope: "C2-slice-02-voxlock-pipecat-on-promoted-clj"`), all 8 Slice 04 items (`item-04-001`..`item-04-008`) are **not implemented** and graded **`fail`**:
  - `POST /api/knowledge/:id/supersede` -> `404 {"error": "Not found"}`
  - `POST /api/knowledge/:id/attributions` -> `404 {"error": "Not found"}`
  - `GET /briefing` and `GET /api/briefing` -> `404`
  - `GET /api/events` -> `404`
  - `GET /api/knowledge/export` -> `404 {"error": "Knowledge note was not found for this owner."}`
  - `GET /api/raw/export` -> `404 {"error": "Not found"}` (when authenticated; `401` when unauthenticated due to global `/api/*` auth middleware)
  - `POST /api/bridge/mattermost/action` -> `401` (Mattermost simulator received `0` posts on proposed note creation)
  - `GET /` lacks `/briefing` link and `GET /knowledge` lacks `supersedeNote`, `attributeNoteSource`, and `exportKnowledge` forms.
