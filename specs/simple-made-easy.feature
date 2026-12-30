@simplify @simple-made-easy
Feature: Simple Made Easy Architecture Convergence (Waves 1-4)
  Guided by Rich Hickey's Simple Made Easy (Strange Loop 2011) and ADR-020,
  Kipinä eliminates accidental complexity, dead cargo, per-request resource
  leaks, direct cross-bridge coupling, imperative frontend state soup, and
  hand-rolled transport framing while preserving 100% of owner capabilities.

  Rule: Wave 1 — Dead cargo is removed and core Clojure infrastructure uses declared data-driven libraries

    @simplify-001
    Scenario: Core Clojure backend uses reitit-ring, next.jdbc, one shared HttpClient, cached static config, and zero dead cargo
      Given the converged Kipinä backend under impl/src/kipina/ and container definitions in docker-compose.yml and Dockerfile
      When static and live checks inspect dependencies, HTTP plumbing, persistence, and retired routes
      Then every dependency declared in impl/deps.edn is actively required in impl/src/ (reitit-ring for declarative routing, next.jdbc for SQLite WAL datasource access, and zero unused libraries)
      And outbound HTTP/WebSocket calls share a single HttpClient in kipina.http with canonical header-ci, query-param, json-response, parse-json-map, and constant-time-eq helpers (zero per-request HttpClient/newBuilder sprawl or duplicated plumbing)
      And static design tokens and file-backed auth tokens are cached rather than slurped on every request
      And dead cargo is absent (no oxigraph Compose service, no fake WebRTC /api/voice/offer SDP echo, no /voice/deck-widget.js, no "Slow" sleep hack in tasks.clj, no 5-line *_ui.clj wrapper namespaces, and no stale Cycle 13/19 Dockerfile metadata)

  Rule: Wave 2 — Conversation turns, bridge side effects, auth policies, and live canvas updates are cleanly decoupled

    @simplify-002
    Scenario: Unified turn orchestrator, declarative route auth policy, decoupled event bus, and authenticated SSE live canvas push replace direct braiding and polling
      Given an authenticated owner, configured Pi agent bridge, Mattermost bridge, and WhatsApp bridge
      When voice, workspace, or Mattermost chat submits a turn or creates a canvas or knowledge note
      Then voice, workspace, and Mattermost turns share one unified turn orchestrator (kipina.turns) with zero duplicated presentation-canvas persistence
      And kipina.voice and kipina.knowledge never import kipina.mattermost directly, communicating instead through an in-process domain event bus (kipina.events)
      And route-level auth policies (:owner, :mattermost, :whatsapp-hmac, :public) are declared as data on reitit routes and enforced by a single middleware
      And GET /api/events refuses unauthenticated callers with 401, streams authenticated text/event-stream updates isolated strictly by owner (bob never receives alice's events), pushes CanvasCreated and CanvasVersionSaved events live to open "/" screens in under 1 second, and voice frontend assets contain zero setInterval canvas polling loops

  Rule: Wave 3 — Browser frontend separates pure state transitions from DOM/IO and diagram renderer supports multiple Mermaid diagram types modularly

    @simplify-003
    Scenario: Voice and Canvas clients isolate pure state reducers from DOM/IO and ui://diagram/main renders flowchart, sequenceDiagram, and stateDiagram-v2 offline under strict CSP
      Given Kipinä's zero-build frontend assets under impl/resources/public/ and sandboxed MCP Apps under impl/resources/mcp-apps/
      When static and browser checks inspect voice, canvas, and diagram assets
      Then voice logic is separated into pure voice-state.js (zero DOM/fetch/WebSocket references), voice-io.js, and voice-view.js, and canvas logic separates pure canvas-state.js from DOM rendering
      And ui://diagram/main renders valid responsive SVGs inside an opaque-origin sandboxed iframe (strict CSP default-src 'none', zero CDN, zero files >1 MB under impl/) for Mermaid flowchart TD/LR, sequenceDiagram, and stateDiagram-v2 inputs

  Rule: Wave 4 — Voice sidecar uses slim, honest async ASGI WebSockets without hand-rolled framing or unused pip extras

    @simplify-004
    Scenario: Python voice sidecar runs natively async Starlette/Uvicorn WebSockets without ws_proto.py, /api/offer, or unused WebRTC/OpenAI extras
      Given the voice sidecar under sidecar/
      When sidecar unit tests, static checks, and Dockerfile inspections run
      Then sidecar/ws_proto.py is absent and sidecar/Dockerfile installs only the required Pipecat audio filter/VAD/SmartTurn and ASGI WebSocket packages (zero openai, runner, or webrtc extras)
      And sidecar/pipecat_voice.py reports honest transport "WebSocketPCM16", removes the fake /api/offer SDP echo, serves GET /health, GET /api/features, POST /api/transcribe, POST /api/speech, POST /api/barge-in, and WebSocket /api/stream natively over async ASGI with zero access logging
      And all sidecar Python unit tests pass with CodeScene 10.00/10.00
