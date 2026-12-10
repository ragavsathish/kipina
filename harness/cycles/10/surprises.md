# Kipinä Cycle 10 Black-Box Grading Surprises

1. **`impl/test.sh` fails under `--network none` (2 failures in 18 assertions):**
   Running `/workspace/impl/test.sh` inside `loyly-builder-clj:latest --network none` exited `1` with 2 failures in `kipina.core-test` (`acp-stdio-handshake-traces-and-agent-identity` and `startup-resumes-interrupted-task-with-ordered-audit`), where the test saw `["accepted" "running" "acp-agent" "acp-update"]` without `"completed"`. In live HTTP server testing (`01-010` and `01-011`) with polling, both tasks reliably reached `"completed"`.

2. **Database env var mismatch (`KIPINA_DB` vs `KIPINA_DB_PATH`) and `test.sh` CWD artifact:**
   `impl/start.sh` reads `KIPINA_DB` rather than `KIPINA_DB_PATH` (the env var used by `harness/probes/run-probes.py`). Launching with only `KIPINA_DB_PATH` falls back to `kipina.sqlite` in `/workspace/impl`, which `impl/test.sh` also writes and leaves populated with test data.

3. **No HTTP/UI readback endpoint for conversation turns (`01-003`, `01-004`):**
   `POST /api/conversations` and `POST /api/conversations/:id/turns` return `201`, and `GET /api/workspace` lists conversation metadata (`id`, `owner`, `title`), but neither `GET /api/workspace`, `GET /api/conversations/:id` (`404`), `GET /api/conversations/:id/turns` (`404`), nor `GET /` returns persisted turns or assistant replies.

4. **Static `GET /` affordance shell:**
   `GET /` renders the expected Hiccup/CSS affordance structure (`Kipinä` heading, all 4 form `toolname`s, accessible labels, `role=alert` regions, `tokens.json` CSS variables, and responsive `@media` rules), but contains no `<script>` or dynamic workspace/transcript data.

5. **Paired `Authorization` + `X-Owner` header handling (`01-009`):**
   Spoofed headers alone (`X-Owner`, `X-Forwarded-User`, `X-Tailscale-User`, `X-Auth-User`, `X-Remote-User`, `X-User`) are properly rejected with `401`. Pairing a valid `Bearer alice-token` with `X-Owner: bob` returns `200` scoped to `alice` (safe against privilege escalation, though `harness/probes/run-probes.py` expects strict `401` on paired `X-Owner`).
