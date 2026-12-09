# Technical Discovery `T16`: Live Pipecat Voice Sidecar (`agent-workload-platform`) & "Ask the Deck"

**Date:** 2026-12-09  
**GitHub Issue:** [`ragavsathish/kipina#1`](https://github.com/ragavsathish/kipina/issues/1)  
**Status:** Discovery complete — **Slice 02 remains PARKED** per WIP limit until Slice 01 is live and accepted.  
**Firewall:** Technical Discovery (`spikes/`, outside stack-free `docs/wiki/`).  
**Source Inspected:** `ragavsathish/agent-workload-platform` (`main`, `products/voice-agent/`):
- `apps/edge/bot.py` (`SmallWebRTCTransport`, `DiagnosticSileroVADAnalyzer`, `LocalSmartTurnAnalyzerV3`, `SelectedReplayAudioFilter` / VoxLock)
- `apps/broker/src/voice_agent/speech/presentation/http.py` (Parakeet-v3 MLX STT, Kokoro-82M MLX TTS, `/v1/pi/chat/completions`)
- `apps/pi-agent/voice-agent/{pi-session.ts,voice-http-server.ts}` & `deploy/host-env.example/pi-voice.env`

---

## 1. What to Reuse vs. Leave Out from `agent-workload-platform/products/voice-agent`

| Component in AWP `products/voice-agent` | Decision | Rationale |
| :--- | :---: | :--- |
| **MLX Inference Broker** (`apps/broker`: `parakeet-tdt-0.6b-v3` STT + `Kokoro-82M-bf16` TTS, `streaming_interval=0.5`) | **Reuse (shared host service)** | Native Apple Silicon MLX acceleration; OpenAI-compatible `/v1/audio/transcriptions` and `/v1/audio/speech` endpoints; avoids loading ~1.5 GB of speech models twice. |
| **Pipecat Audio Pipeline** (`apps/edge/bot.py`: `SmallWebRTCTransport`, `SelectedReplayAudioFilter` / VoxLock, `DiagnosticSileroVADAnalyzer(stop_secs=0.2)`, `LocalSmartTurnAnalyzerV3`, barge-in) | **Extract into slim Slice 02 sidecar** | Proven local-only WebRTC + VAD + SmartTurn v3 + `< 300 ms` barge-in with zero cloud media server (no Daily/LiveKit) and zero transcript logging (`logger.remove()`). |
| **AWP Edge Extras** (Gitea, Grafana MCP, Playwright Trace proxy, Journal Review MCP, Song generation, Traefik single-origin coupling, Oxigraph YOLO-mode) | **Leave out** | Product-specific to AWP; would bloat Kipinä's Slice 02 boundary and violate read-only isolation. |
| **AWP `pipecat-pi-voice`** (`apps/pi-agent/voice-agent/`) | **Replace/adapt with context-bound read-only worker** | Currently hard-binds one global `PI_VOICE_CWD` and statically registers writable/AWP extensions (see Q3 below). |

---

## 2. Answers to Issue #1 Open Questions

### Q1: Reuse the existing Pipecat deployment as-is, or run a small dedicated sidecar?
- **Recommendation:** **Hybrid — share the native MLX Speech Broker (`parakeet-v3` + `Kokoro-82M`), run a small dedicated Kipinä Pipecat sidecar** (`--profile voice`, loopback-only behind Kipinä Core HTTP API).
- **Why:**
  - Running the full AWP `voice-edge` + `pipecat-pi-voice` drags in AWP-only routes (Grafana MCP, Gitea, Oxigraph, Wassette, Song gen) and locks the browser to AWP's single Tailscale origin.
  - A slim dedicated Pipecat sidecar (~150 lines of Python reusing `SmallWebRTCTransport` + VoxLock + `DiagnosticSileroVADAnalyzer` + `LocalSmartTurnAnalyzerV3`) points its `OpenAISTTService` / `OpenAITTSService` at the existing MLX Broker and its `OpenAILLMService` at **Kipinä Core** (`POST /api/voice/turn/stream`), preserving the **`≤ 2 runtimes` ADR** and keeping all authorization, context binding, and tool allowlists inside Kipinä Core.

### Q2: How does a browser client in a deck page connect (WebRTC transport, signalling, auth)?
- **Transport & Signalling:** AWP uses Pipecat's **`SmallWebRTCTransport`** — pure browser-native `RTCPeerConnection` with a single HTTP SDP exchange (`POST /api/offer` → SDP answer + ICE candidates). A slide deck page needs **~60 lines of vanilla JS** (`navigator.mediaDevices.getUserMedia({audio: true})` + `RTCPeerConnection` + `DataChannel` for state events `READY | LISTENING | THINKING | SPEAKING` and cited file paths) — zero external SDKs, zero CDN dependencies.
- **Auth & Origin Binding (Important Finding in `bot.py`):**
  - In AWP `bot.py:140` (`resolve_webrtc_identity`), Pipecat's `SmallWebRTCRunnerArguments` do *not* pass HTTP request headers into the runner, so AWP relies on `validate_http_identity` at the HTTP signalling endpoint (strict `Origin` allowlist + Tailscale `tailscale-user-login` header, or loopback-only `local_ingress_identity`).
  - For **"ask the deck"** in Kipinä:
    1. **Same-origin / Tailscale Serve (default):** Kipinä Core proxies `/api/voice/offer` to the loopback Pipecat sidecar after validating Tailscale identity (or loopback origin) and checking a server-registered `context_id`.
    2. **Cross-origin / standalone HTML deck:** Deck calls `POST /api/voice/sessions` with a registered `context_id` (e.g. `"loyly"`) → Kipinä Core mints a **short-lived, single-use signed session token** bound server-side to `{context_id, read_only: true}` → deck passes that token on `POST /api/voice/offer`. Audio stays 100% on-machine/tailnet.

### Q3: Can the `pi` voice worker take a working directory and tool allowlist per session?
- **Current state in AWP (`voice-http-server.ts`, `pi-session.ts`, `broker/http.py`):** **No.**
  - `PI_VOICE_CWD` is read once at startup from `pi-voice.env`.
  - `POST /v1/sessions/new` accepts no body/parameters.
  - `broker/http.py:294` explicitly rejects `tools` in the request (`400 external tools are not accepted by Pi voice`), and `pi-session.ts` statically wires all AWP MCP/Gondolin extensions.
- **Clean Design for Kipinä Slice 02 (Read-Only Guarantee):**
  - **Never accept raw filesystem paths or tool lists from the browser request.**
  - Instead, Kipinä Core holds a static server-side registry mapping `context_id` → `{ repo_root, tool_profile: "read_only" }` (where `"read_only"` is hardcoded server-side to `["read", "grep", "find", "ls"]`).
  - When a voice session starts with `context_id`, Kipinä Core passes `{ session_id, cwd: registry[context_id].repo_root, tools: ["read", "grep", "find", "ls"] }` internally to the Pi worker (or spawns a lightweight per-session read-only `pi` worker bound to that `cwd` and fixed tool allowlist) and streams tokens + cited file paths back to Pipecat TTS and the deck's WebRTC DataChannel.

---

## 3. First Consumer Contract ("Ask the Deck")

- **Deck Header UI:** Status dot + `READY / LISTENING / THINKING / SPEAKING`, filled mic toggle button, outlined **"Stop voice"** button, subtle **"Audio stays on this machine"** indicator, and a collapsible cited-files strip (`files_used: [...]`).
- **Barge-In (`< 300 ms`, T3):** Speaking while TTS is playing triggers `DiagnosticSileroVADAnalyzer` → immediately cancels active TTS playback, aborts in-flight Pi stream (`POST /api/voice/turn/abort`), and transitions deck status to `LISTENING`.
- **Offline Simulation (`harness/simulators/pipecat-sim.mjs`):** For Löyly clean-room cycles, a zero-dep simulator mocks `/api/voice/sessions`, `/api/voice/offer`, and streamed turn/barge-in events so Slice 02 remains 100% testable without MLX hardware.

---

## 4. Next Steps (Parked Until Slice 01 Acceptance)

1. Keep Slice 02 parked until Slice 01 is live and accepted.
2. When Slice 02 opens: graduate this discovery to `ADR-013`, add Slice 02 context-bound read-only voice scenarios to `docs/plan/spec.feature`, and prototype the slim Pipecat `SmallWebRTC` sidecar against a single deck (e.g. `loyly` 3D presentation or narrated Marp deck).
