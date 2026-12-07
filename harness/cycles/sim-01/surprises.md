# Simulators World (`sim-01`) Black-Box Grading Surprises & Observations

**Overall Result:** `6/6` items passed (`1.0` pass rate). No defects or protocol mismatches were found.

## Observations
1. **Clean Extraction & Integrity:** `candidate.tar.gz` matched `candidate.sha256` (`52803aa8dd8d4d9f94227715cf3ff6804e44667a2d551cd5d7f06d8a16e94014`) and extracted cleanly into `/tmp/kipina-sim-01/grading-room/`.
2. **Protocol & Fault-Injection Fidelity:**
   - `llm-sim.mjs` handles both OpenAI (`/v1/chat/completions`) and Anthropic (`/v1/messages`) formats, SSE streaming ending in `data: [DONE]`, OpenAI `tools` -> `tool_calls` (populating the first declared parameter key with the prompt text as valid JSON), `x-request-id` + decrementing `x-ratelimit-remaining-requests` headers, ordered `/_sim/state` request logging, and all fault modes (`rate_limit_429` with `retry-after: 1`, `error_503`, `malformed` truncated JSON, `delayMs`, and `reset: true`).
   - `acp-sim.mjs` implements line-delimited JSON-RPC 2.0 over stdio cleanly across `ok`, `slow` + `session/cancel` (`stopReason: "cancelled"`), `fail` (JSON-RPC `-32000`), and `crash` (exit code `137`).
   - `tailscale-sim.mjs` injects the full Tailscale Serve header triad plus `X-Forwarded-Proto: https` and forwards spoof headers when configured via `/_sim/control`, triggering Kipinä's `401` refusal as expected.
3. **Hermetic Smoke Execution Note:** `fenced/harness/simulators/smoke-simulators.mjs` resolves Kipinä via relative import `../../impl/dist/kipina/main.mjs`. When grading the extracted candidate inside `/tmp/kipina-sim-01/grading-room/`, temporarily symlinking `grading-room/impl` to `fenced/impl` allowed `smoke-simulators.mjs` to execute unmodified against the extracted candidate simulators (with zero `node_modules` in `harness/simulators/`), and the temporary symlink/copy were removed afterward.
