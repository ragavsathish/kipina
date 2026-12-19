# Kipinä Cycle 23 Black-Box Grading Surprises & Observations

1. **Paired Bearer + `X-Owner` spoof header (`@item-01-009` / hardening probe parity)**:
   - Unauthenticated requests with spoofed headers (`X-Owner: alice`, `X-Forwarded-User: alice`, `X-Tailscale-User: alice`) all returned `401 {"error":"Unauthenticated"}`.
   - Requests through `tailscale-sim.mjs` carrying `Tailscale-User-Login: alice` returned `200` with Alice's workspace, and when `tailscale-sim` simultaneously injected `X-Owner: bob`, Core rejected the request with `401`.
   - However, when `Authorization: Bearer alice-token` was paired with `X-Owner: bob`, Core returned `200` (authenticating strictly as `alice` and ignoring `X-Owner: bob` without escalating to `bob`). While this satisfies `@item-01-009`'s spec scenario (no escalation and spoof-only headers refused `401`), note that `harness/probes/run-probes.py` explicitly expects `401` on paired `Bearer + X-Owner` headers.

2. **Turn `modality` omitted on `GET /api/conversations/:id` readback (`@item-02-003`)**:
   - Typed and spoken turns persist in exact chronological order inside the same conversation and survive `SIGKILL` restarts, but `GET /api/conversations/:id` returns turn objects shaped as `{"role":"owner"|"assistant","content":"..."}` without an explicit `modality` (`"text"`/`"voice"`) field.

3. **`GET /api/workspace` omits top-level `owner` key (`@item-01-002`, `@item-01-009`)**:
   - `GET /api/workspace` returns `{"conversations":[...],"tasks":[...]}` (where individual records carry `"owner": "alice"`), rather than a top-level `"owner"` property.

4. **Real `sidecar/pipecat_voice.py --serve` filter runtime absence on devbox (`@item-02-009`, `@item-02-010`)**:
   - On the Linux devbox without native `voxlock` / `rnnoise` filter packages installed, `sidecar/pipecat_voice.py --serve` fails closed on `POST /api/voice/transcribe` with `503` (`"reason": "rnnoise filter runtime unavailable"`, `"readyAlternatives": []`) rather than silently bypassing filtering, while `POST /api/voice/speech` talks to the mock private MLX broker (`200 audio/wav` when running, `503` when stopped) with zero sentinel leaks in logs or SQLite. Full `voxlock`/`rnnoise` filtering and streaming VAD/Smart Turn/Parakeet pipelines were verified via `pipecat-sim.mjs` and all 18 passing tests in `python3 -m unittest discover -s sidecar -v`.
