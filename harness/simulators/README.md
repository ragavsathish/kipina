# Kipinä Simulators World (Digital Twin Universe)

Controller-owned, zero-dependency deterministic simulators for all external systems Kipinä talks to — enabling 100% offline, reproducible grading, chaos injection, and hardening probes without API keys or internet egress.

| Simulator | Protocol | Fault / Control Plane |
| :--- | :--- | :--- |
| [`llm-sim.mjs`](llm-sim.mjs) | OpenAI `/v1/chat/completions` + Anthropic `/v1/messages` | `POST /_sim/control` (`mode`: `ok`, `rate_limit_429`, `error_503`, `malformed`, `delayMs`) |
| [`acp-sim.mjs`](acp-sim.mjs) | ACP JSON-RPC 2.0 stdio (`initialize` → `session/new` → `session/prompt` + `session/update`) | Env `ACP_SIM_MODE=ok\|slow\|fail\|crash`, `ACP_SIM_DELAY_MS` |
| [`tailscale-sim.mjs`](tailscale-sim.mjs) | Reverse proxy injecting `Tailscale-User-Login` | `POST /_sim/control` (`userLogin`, `spoofHeader` for negative auth tests) |
| [`mattermost-sim.mjs`](mattermost-sim.mjs) | Mattermost REST API v4 (`/api/v4/system/ping`, `POST/PUT /api/v4/posts`) | `POST /_sim/control` (`reset`, `failStatus`), interactive buttons & in-place edits |
| `oxigraph` (`compose.yml`) | Real `ghcr.io/oxigraph/oxigraph:v0.5.13` SPARQL sidecar | Air-gapped on Compose `default: {internal: true}` |

## Quick Verification

```bash
# 1. Validate air-gapped Compose topology with Löyly sandbox validator
/path/to/loyly/bin/loyly-clj sandbox validate-compose harness/simulators/compose.yml app

# 2. Run end-to-end simulator smoke test against compiled Kipinä
node harness/simulators/smoke-simulators.mjs
```
