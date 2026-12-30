# Cycle 39 Grader Surprises & Observations

## Summary
- **Candidate SHA-256**: `e42076f762041bae8c4b34c955fb1d698f48ced95dfabe1dce3e2f93c446a3c4` (`impl/`, 54 files) — verified untouched before and after grading.
- **Result**: 41/41 active checklist items PASS, 4/4 simplify items PASS, all 11 harness probes PASS, `impl/test.sh` (40 tests / 631 assertions) PASS, sidecar Python tests (18/18) + Go WhatsApp tests (2/2) PASS, and CodeScene `cs check` scored **10.00** on every `.clj`, `.js`, `.py`, and `.go` file across `impl/` and `sidecar/`.

## Observations & Edge Cases
1. **Fenced builder room vs. self-booting probes (`probe-slice01.mjs`, `probe-slice02.mjs`)**:
   `probe-slice01.mjs` and `probe-slice02.mjs` expect both `impl/` and `harness/simulators/` (`acp-sim.mjs`, `pipecat-sim.mjs`) to live under `process.argv[2]`. Because `/tmp/kipina-cycle-39/builder-room/` is a fenced room without `harness/`, running them directly against `builder-room` requires an external symlinked view directory combining `builder-room/{impl,sidecar,docker-compose.yml,Dockerfile}` and `harness/`.
2. **JVM startup latency under CPU contention**:
   When `probe-slice01.mjs` was first run concurrently alongside `cs check`, Python `unittest`, and `go test`, its third `impl/start.sh` cold boot hit the 15-second `/health` timeout. When run without competing CPU load, `probe-slice01.mjs` booted cleanly and passed all checks including the concurrent pre-spawn cancel race (`0` orphan `acp-sim` processes).
3. **Probe ordering for `probe-ux-golden.mjs`**:
   `probe-ux-golden.mjs` asserts that `/` loads initially with `has_saved=False` (no `Last visual` chip) before creating its own canvases to test `Last visual` / `Reset` and `/canvas`. Running `probe-ux-golden.mjs` first on a fresh SQLite DB (prior to `probe-visual-mcp.mjs`, `probe-mattermost.mjs`, and `probe-simplify.mjs`) ensures clean state.
4. **Tailscale SSO / GitLab OAuth2 bridge (`item-04-010`)**:
   Both configured flows (`probe-tailscale-sso.mjs`) and unconfigured fail-closed `503` behavior (separate instance on port `19822` omitting `KIPINA_OAUTH_*`) behave strictly as specified, with `Cache-Control: no-store`, deterministic 48-bit SHA-256 UIDs on `/api/v4/user`, single-use authorization codes, and zero secret leaks across all 9 captured OAuth refusal cases.
5. **SIGKILL durability & WAL integrity (`item-01-004`, `item-01-010`, `item-05-002`)**:
   Sending `SIGKILL` (`kill -9`) to the running Kipinä JVM left SQLite `PRAGMA integrity_check` = `ok` and preserved 100% of committed conversations, turns, tasks, task audit checkpoints, knowledge notes, and canvases across restart.
