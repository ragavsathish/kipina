# Architecture Decision Records (ADRs) — What Is Accepted & Why

Every major tie-breaker is recorded here with an explicit **Accepted / Rejected / Deferred** status so future work does not re-open settled debates or re-introduce AWP v2's sprawl.

---

## ADR-001 — Single Primary Stack (Clojure) for `core`
- **Status:** **Accepted**
- **Context:** AWP v2 accumulated 14 languages (Clojure, Python, Dart/Flutter, TypeScript, Ruby, Ansible, Flux, Shell), making local verification slow and fragile.
- **Decision:** Build Slice 01 (`core`) in **Clojure** (Babashka / JVM with Hiccup server-rendered HTML, a tiny progressive WebMCP client dispatcher, and `clojure.test`). If Slice 02 (`voice`) requires Pipecat, run it as a single isolated sidecar talking only over HTTP — capping the entire platform at **≤ 2 runtimes**.
- **Consequences:** Immutable data-first domain core, native alignment with `loyly-clj`, fast startup (`bb` / JVM), and zero bundler step.

## ADR-002 — Embedded SQLite WAL for Durable Idempotency
- **Status:** **Accepted**
- **Context:** Slice 01 requires strict owner isolation, ordered conversation history, `SIGKILL` durability, and race-safe task admission (`UNIQUE(owner_id, request_id)`).
- **Decision:** Store `core` state in a single SQLite database in **WAL mode** (`synchronous = FULL`), keyed by `UNIQUE(owner_id, request_id)` so concurrent identical admissions (`@item-01-007`) are atomic at the storage engine level.
- **Consequences:** Zero external database container to operate; trivial backup and `SIGKILL` recovery verification.

## ADR-003 — All-Clojure UI: Hiccup SSR/WebMCP + ClojureDart (Flutter)
- **Status:** **Partially Superseded by `ADR-011`** (lightweight Web UI kept for Voice/Canvas/Digital Twin; ClojureDart/Flutter client retired in favor of Mattermost Team Edition)
- **Context:** Keeping both backend and client in **Clojure** avoids multi-language drift while still enabling a native/cross-platform Flutter experience when needed. In AWP v2, separate plain-Dart code and `20.8 MB` of vendored HTML bundles slowed verification and bloated git.
- **Decision:** Keep `affordances.yaml` + DTCG `tokens.json` as the single renderer-agnostic UX contract:
  1. **Slice 01 baseline (live today):** Hiccup SSR + progressive WebMCP dispatcher (`impl/src/kipina/ui.clj`) for sub-second startup and instant Playwright/WebMCP verification.
  2. **Rich / native client:** **ClojureDart (`cljd` → Flutter)** consuming the exact same `docs/plan/tokens.json`, `affordances.yaml`, and `core` HTTP API — keeping the entire stack 100% Clojure and keeping Flutter build artifacts out of git (`<1 MB` anti-bloat gate).
- **Consequences:** One language (Clojure) end-to-end, shared domain vocabulary, zero vendored HTML bloat, and independent client qualification without blocking `core` verify speed.

## ADR-004 — Dual Spec Layer: Stamped Gherkin + Allium 3 User Journey
- **Status:** **Accepted**
- **Context:** Gherkin scenarios (`@item-01-001..008`) drive concrete black-box test checklists, while Allium 3 (`specs/owner-workspace.allium`) captures surface-level state invariants and `@guarantee` clauses concisely.
- **Decision:** Keep both in sync and strictly stack-free, grounded in `docs/wiki/index.md` (enforced by `harness/check-docs.sh`).
- **Consequences:** Clear traceability from `docs/wiki/` → `specs/owner-workspace.allium` → `docs/plan/01-*/spec.feature` → `affordances.yaml`.

## ADR-005 — Side-Repo Löyly Lean Daily Loop (WIP = 1)
- **Status:** **Accepted** (Full clean-room cycles, OCI 1.1 referrers, and Bayesian MCMC **Deferred**)
- **Context:** Running full clean-room regeneration and Bayesian MCMC on every small edit slows daily iteration; running *no* discovery/senses gate allowed AWP v2 to drift to 51 slices.
- **Decision:** Run `./harness/verify.sh` (~60s incremental loop: Discovery firewall + slice grounding + anti-bloat + side-repo `loyly-clj affordances check` + unit/Playwright/race/SIGKILL probes). Enforce **WIP = 1** (no Slice 02 until Slice 01 is live and accepted).
- **Consequences:** Fast daily feedback without sacrificing architectural discipline.

## ADR-006 — Single-Host `docker-compose.yml` Deployment
- **Status:** **Accepted** (k3d, Flux, Semaphore, Ansible, Grafana **Deferred**)
- **Context:** Infrastructure slices (`39`, `43–50`) consumed half of AWP v2's late history while v1 remained authoritative.
- **Decision:** Deploy Kipinä with one `docker-compose.yml` behind an authenticated reverse proxy / Tailnet until Slices `01–03` retire v1.
- **Consequences:** Deployment stays boring and verifiable; ops complexity is added only after product cutover.

## ADR-007 — Modular Monolith on ObneyAI Grain (`grain-event-store-sqlite-v3`)
- **Status:** **Accepted** (Distributed microservices & external message brokers like NATS/Kafka **Rejected** for Kipinä)
- **Context:** Kipinä is an Audience-of-One personal system modeled via Event Storming and Event Modeling across 6 Bounded Contexts. Running distributed services or external brokers adds operational weight with zero benefit on a single private host, while hand-rolling custom event-store plumbing invites architectural drift across clean-room regenerations.
- **Decision:** Keep Kipinä as a **Modular Monolith** in Clojure using **ObneyAI Grain** (`grain-core-v2` + `grain-event-store-sqlite-v3` + LMDB read-model cache + `grain-event-model`), with each of the 6 Bounded Contexts implemented as a cohesive C3 Component (`service/<context>/`) using Grain's constrained Event Modeling primitives (`defschemas`, `defevent`, `defcommand`, `defreadmodel`, `defquery`, `defprocessor`).
- **Consequences:** Native SQLite WAL event store with tenant isolation, indexed tag filtering, Fressian serialization, and atomic bounded compaction; `:in-memory` store for fast tests; one-line swap to `grain-event-store-postgres-v3` if ever needed, without changing any domain specs or Bounded Context boundaries.

## ADR-008 — Persistence-Agnostic `EventStore` Port (Datomic-Ready)
- **Status:** **Accepted**
- **Context:** Kipinä's bi-temporal Digital Twin (`UR-06`, `UR-07`) and append-only domain event log naturally align with immutable fact stores—whether embedded **SQLite WAL**, **ObneyAI Grain**, or **Datomic** (`datomic.client.api` with `d/transact`, `d/q`, and `d/as-of`). Coupling domain logic directly to SQL would lock Kipinä out of Datomic.
- **Decision:** Define a minimal storage-agnostic port protocol [`kipina.ports.event-store/EventStore`](../../impl/src/kipina/ports/event_store.clj) (`store-kind`, `append-event!`, `read-events`, `rebuild-projections!`) enforced by a shared adapter conformance test suite ([`kipina.event-store-port-test`](../../impl/test/kipina/event_store_port_test.clj)). Ship `SqliteWalEventStore` and `MemoryEventStore` (Datomic tx-log shape) today; a `DatomicEventStore` adapter plugs into the exact same port via Integrant config with zero changes to domain services or specs.
- **Consequences:** Zero vendor lock-in; identical Malli schema validation, owner isolation, temporal filtering, and deterministic replay across SQLite WAL, In-Memory, Grain, and Datomic.

## ADR-009 — Open-Standard Semantic Vocabulary for Digital Twin & Attribution (Bounded Context #5)
- **Status:** **Accepted** (Verified by Spike `T12` on `oxigraph 0.5.13`)
- **Context:** Bounded Context #5 (Digital Twin & Attribution) stores long-lived personal beliefs, bi-temporal revisions (`UR-06`), topic taxonomies, and human attribution lineage (`UR-07`). Inventing proprietary predicates (`kip:*`) creates unnecessary schema lock-in and breaks portability across open knowledge-graph tools.
- **Decision:** Adopt established W3C and open-standard vocabularies—**W3C PROV-O** (`prov:Bundle`, `prov:Person`, `prov:wasAttributedTo`, `prov:wasDerivedFrom`, `prov:generatedAtTime`, `prov:invalidatedAtTime`), **Schema.org** (`schema:DigitalDocument`, `schema:text`, `schema:name`, `schema:url`, `schema:about`, `schema:validFrom`, `schema:validThrough`), **W3C SKOS** (`skos:Concept`, `skos:prefLabel`), and **Dublin Core Terms** (`dcterms:source`, `dcterms:replaces`)—specified in [`docs/architecture/vocabulary.md`](vocabulary.md) and [`specs/kipina-context.jsonld`](../../specs/kipina-context.jsonld).
- **Consequences:** Zero custom predicates for Digital Twin exports; every JSON-LD or N-Quads/TriG export is immediately interoperable with Oxigraph, SPARQL 1.1/1.2 engines, and standard semantic tooling regardless of whether the backing store is SQLite WAL, Oxigraph, Datomic, or XTDB v2.

## ADR-010 — Kipinä Core on `.cljc` + Squint CLJS + `@earendil-works/pi-durable` (`node:sqlite`)
- **Status:** **Accepted** (Supersedes JVM-only runtime in `ADR-007` for Cycle 04+; verified by Spike `T13`)
- **Context:** Kipinä's C1 architecture targets **Pi** as its LLM & tool runtime, and Löyly's `harness/pi-durable` already proves `.cljc` pure domain logic + `squint-cljs` Node ESM + `@earendil-works/pi-durable` (`openNodeSqliteStorage`). Spike `T13` demonstrated **`20–36 ms` boot**, **`45 MB` RSS**, atomic SQLite phase checkpointing (`defineTask`), automatic `SIGKILL` crash-safe resume (`267 ms`), and read-only deterministic audit replay (`readOnly: true`).
- **Decision:** Regenerate Kipinä Core (`impl/`) for Cycle 04 on **Node 22 + Squint CLJS (`squint-cljs`) + `@earendil-works/pi-durable` (`node:sqlite`)**, keeping all 6 Event-Stormed Bounded Contexts as cohesive modules (`src/kipina/service/*`), pure domain deciders and W3C semantic serializer (`ADR-009`) in `.cljc`/`.cljs`, and optional **Oxigraph `0.5.13`** sidecar projection (`KIPINA_OXIGRAPH_URL`) for Context #5.
- **Consequences:** Native Pi durability & atomic phase checkpoints in-process; `<70 MB` combined RAM with Oxigraph; sub-50 ms cold boot; single-file SQLite persistence; and 100% alignment with Löyly's active Pi durable driver.

## ADR-011 — Adopt Mattermost Team Edition as Async Chat Frontend & Retire Custom Chat Client
- **Status:** **Accepted** (Verified by Technical Discovery `T14` & live Spike `T14b`)
- **Context:** Building and maintaining a bespoke web/mobile chat UX duplicates mature Slack-class features (threads, push notifications, native iOS/Android/Desktop apps, markdown/code blocks, file uploads) while distracting from Kipinä's real differentiators: low-latency **Voice UX**, bi-temporal **Digital Twin + W3C Attribution**, **Multimodal Canvas**, **Durable ACP Tasks**, and **Repo-Agnostic Raw Capture**. Spike `T14b` measured `mattermost/mattermost-team-edition:10.5.2` + `postgres:16-alpine` at **`209 MiB` total idle RAM**, **`138 ms`** WebSocket round-trip to Kipinä Core, native clickable **Approve / Reject Note** interactive buttons, and clean voice-turn mirroring.
- **Decision:** Adopt **Mattermost Team Edition (MIT)** as Kipinä's optional `--profile chat` async chat frontend in [`docker-compose.yml`](../../docker-compose.yml), wired via a thin decoupled bridge adapter ([`impl/cljs/kipina/bridge/mattermost.cljs`](../../impl/cljs/kipina/bridge/mattermost.cljs)) and backed by a zero-dependency offline twin ([`harness/simulators/mattermost-sim.mjs`](../../harness/simulators/mattermost-sim.mjs)). Retire the custom ClojureDart/Flutter chat client (`impl/client/`), keeping Kipinä's own lightweight web UI focused on **Voice** (`/voice`), **Canvas** (`/canvas`), **Digital Twin** (`/knowledge`, `/briefing`), **Diagnostics** (`/diagnostics`), and a minimal Mattermost-linked `/workspace`.
- **Consequences:** Zero custom mobile/desktop chat UI to maintain; native Mattermost apps on every platform; clickable Digital Twin approvals right inside chat threads; Kipinä Core remains 100% chat-platform-agnostic behind the bridge adapter.

## ADR-012 — Promoted JVM Clojure 1.12 Core with CodeScene 10 Discipline (Cycle 13+)
- **Status:** **Accepted** (Promoted in Cycle `13` @ `e31eea4`)
- **Context:** Clean-room Pi builder cycles using `loyly-builder-clj:latest` with the host-fenced CodeScene `code_health_review` MCP tool demonstrated fast, modular, idiomatic JVM Clojure 1.12 (`http-kit`, `ring-core`, `reitit-ring`, `cheshire`, `next.jdbc`, `sqlite-jdbc`, `hiccup`) builds with 100% Code Health `10.00` across every namespace (`acp.clj`, `auth.clj`, `core.clj`, `db.clj`, `server.clj`, `tasks.clj`, `ui.clj`, `core_test.clj`) and pre-computed immutable classpaths for `--read-only` containers.
- **Decision:** Promote the Cycle `13` JVM Clojure 1.12 Slice `01` core to `kipina:main/impl/` and evolve Slices `02+` on JVM Clojure 1.12 with mandatory CodeScene `10.00` verification during every Pi builder cycle.
- **Consequences:** Clean immutable Clojure core, native `ProcessHandle.descendants()` cancellation for ACP subprocesses, zero JS bundler drift, and crisp modular boundaries per slice.

## ADR-013 — Slice 02 Live Pipecat `SmallWebRTCTransport` Voice Sidecar & Context-Bound Read-Only "Ask the Deck"
- **Status:** **Accepted** (Graduated from Technical Discovery `T16` & [`ragavsathish/kipina#1`](https://github.com/ragavsathish/kipina/issues/1))
- **Context:** Kipinä's Slice 02 voice experience needs active listening (streaming STT, Silero VAD + LocalSmartTurn v3 turn detection, streamed TTS, and `< 300 ms` barge-in) with local-only audio and a first consumer ("Ask the Deck") where a narrated slide deck asks questions aloud about its source repository without ever granting write tools or accepting arbitrary filesystem paths from the browser.
- **Decision:**
  1. **Hybrid sidecar (`--profile voice`, `<= 2` runtimes):** Share the host's native MLX Speech Broker (`parakeet-tdt-0.6b-v3` STT + `Kokoro-82M-bf16` TTS) and run a slim loopback-only Kipinä Pipecat sidecar (`sidecar/pipecat_voice.py`: `SmallWebRTCTransport` + VoxLock + `DiagnosticSileroVADAnalyzer` + `LocalSmartTurnAnalyzerV3`) behind Kipinä Core's HTTP API (`KIPINA_VOICE_SIDECAR_URL`).
  2. **Core-fronted WebRTC signalling & auth:** Kipinä Core owns authentication, origin validation, and short-lived single-use session tokens (`POST /api/voice/offer` proxied to the loopback sidecar).
  3. **Server-registered read-only contexts:** Kipinä Core maintains a static server-side context registry (`KIPINA_VOICE_CONTEXTS`, mapping `contextId -> repoRoot`) with a fixed read-only tool profile (`["read", "grep", "find", "ls"]`). Caller-supplied filesystem paths or tool allowlists are always refused. Answers return cited `filesUsed` strictly inside the bound repository.
  4. **Embeddable "Ask the Deck" widget:** Kipinä Core serves a zero-dependency vanilla JS header widget (`GET /voice/deck-widget.js`) plus `/voice` UI displaying status dot (`READY / LISTENING / THINKING / SPEAKING`), filled mic button, outlined `"Stop voice"`, `"Audio stays on this machine"`, and cited `filesUsed`, with zero automatic mic capture on load.
  5. **Offline simulator:** Ship [`harness/simulators/pipecat-sim.mjs`](../../harness/simulators/pipecat-sim.mjs) so clean-room cycles and black-box graders verify WebRTC SDP offer/answer, `< 300 ms` barge-in, and read-only context answering with zero MLX hardware or internet access.
- **Consequences:** Audio never leaves the owner's machine/tailnet; zero cloud media SDKs; read-only safety enforced structurally in Kipinä Core; any narrated HTML deck gains live interruptible Q&A via one `<script>` tag.

## ADR-014 — Pipecat Input Audio Filter (`VoxLock` Target-Speaker Isolation & `RNNoise`) + Bounded Audio Diagnostics
- **Status:** **Accepted** (Slice `02`, `@item-02-010`, `@item-02-011`)
- **Context:** In a shared or television-lit room, raw microphone audio forwarded straight to Parakeet STT produces false turns from background speech. AWP v2 proved `voxlock[pipecat]==1.1.0` as an opt-in server-side Pipecat `audio_in_filter` alongside `RNNoiseFilter` as the rollback alternative, with immutable ONNX artifact pinning and payload-free post-session audio diagnostics.
- **Decision:**
  1. **Real Pipecat input audio filter pipeline (`sidecar/`):** Install `pipecat-ai[openai,rnnoise,runner,silero,webrtc]` and `voxlock[pipecat]==1.1.0` inside `kipina-voice`. Route both `SmallWebRTCTransport` streams (`/api/offer`) and HTTP WAV transcription requests (`/api/transcribe`) through the selected server-side filter (`voxlock` or `rnnoise`) before VAD/STT — never silently bypassing filtering.
  2. **Reproducible offline model delivery:** Download `enroll.onnx` (`86645cba23f207def0b31a6e74a615d3b7a813b4fdf957c53b3af2905ba2ffd3`) and `chunk_int8.onnx` (`f0d2b0aaf95affe8894ea008d0105be4f5f5354f7244835534c31b1a7dd4699a`) from `arbazsiddiqui/voxlock` revision `a50f4e1d109301d4b6f61dec57ebb1a61e7d8f03` at image build time, verify SHA-256 digests, write `/app/models/voxlock/provenance.json`, and run with `HF_HUB_OFFLINE=1`.
  3. **Owner voice sample secret:** Mount the owner's `>= 3s` mono 16 kHz PCM16 WAV sample read-only into `kipina-voice` at `/run/secrets/voxlock-voice-sample` (mode `0600`, gitignored). Never log, persist, or expose sample paths, audio bytes, or speaker embeddings.
  4. **Explicit readiness & fail-closed selection (`GET /api/voice/features`):** Surface `audioFilter: {name, ready, supported, readiness, reasons}` cleanly without leaking secrets or filesystem paths. Unsupported filter names return `400`; requesting an unready filter returns `503` with a path-free cause, `readyAlternatives`, `offers`, and actionable next-step guidance — never silently dropping back to unfiltered audio.
  5. **Warm in-memory filter caching:** Keep the enrolled `VoxLock` ONNX session and owner speaker embedding warm in memory (keyed by sample mtime/size and protected by a per-filter lock) so per-turn filtering stays fast (`< 300 ms`) rather than paying multi-second ONNX model reload latency on every turn.
  6. **Bounded private audio diagnostics (`GET /api/voice/diagnostics`):** Stopping a voice session persists a payload-free diagnostic summary (`voiceSessionId`, `inputFilter`, `durationMs`, `droppedChunks`, concrete numeric `latencyMs`/`suppressionDb` from the session's filtered turns) private to its owner, bounded to the 5 most recent sessions per owner (6th evicts the oldest).
- **Consequences:** Real Pipecat + VoxLock target-speaker isolation protects Kipinä on Apple Silicon with fast warm inference and clear user refusals while remaining 100% testable offline via [`harness/simulators/pipecat-sim.mjs`](../../harness/simulators/pipecat-sim.mjs) during Löyly clean-room cycles.

## ADR-015 — Authenticated WebSocket Voice Streaming (`/api/voice/stream`) with Origin-AWP Pipecat Turn Detection
- **Status:** **Accepted** (Slice `02`, `@item-02-012`)
- **Context:** Origin AWP runs `VoxLock`/`RNNoise` → `DiagnosticSileroVADAnalyzer(VADParams(stop_secs=0.2))` → `LocalSmartTurnAnalyzerV3` (`smart-turn-v3.2-cpu.onnx`, 16 kHz, 3 s max-silence fallback) over `SmallWebRTCTransport` + `network_mode: service:tailscale`. Kipinä runs behind host `tailscale serve --bg http://127.0.0.1:8921` with zero published ports on `kipina-voice` and no separate Tailscale container.
- **Decision:**
  1. **Authenticated Core-proxied WebSocket (`/api/voice/stream`):** `kipina-core` authenticates the owner (`Tailscale-User-Login` or `Bearer` token), verifies ownership & active `listening` state of `voiceSessionId`, validates `inputFilter` (`400` unsupported / `503` unready with actionable guidance), and proxies the WebSocket upgrade to internal `ws://kipina-voice:18940/api/stream` (attaching `X-Voice-Sidecar-Token`).
  2. **Origin-AWP Pipecat Turn Detection inside `kipina-voice`:** Each stream processes continuous 20 ms 16 kHz mono PCM16 binary frames in memory through:
     `Selected Pipecat Audio Filter (VoxLockFilter or RNNoiseFilter)` → `DiagnosticSileroVADAnalyzer(VADParams(stop_secs=0.2))` (scalar float confidence cast) → `LocalSmartTurnAnalyzerV3` → `Parakeet-v3 STT` (zero Whisper fallback, zero audio/transcript logging or persistence).
  3. **Hands-free turn & barge-in events:** On VAD speech onset, `kipina-voice` emits `{"type":"vad","state":"speaking"}` so the browser cancels any active Kokoro playback immediately (`< 300 ms` voice barge-in). On `LocalSmartTurnAnalyzerV3` `EndOfTurnState.COMPLETE` (or 3 s max-silence fallback after speech), `kipina-voice` transcribes the already-filtered speech buffer and emits `{"type":"transcript", "text", "provider", "model", "inputFilter", "filterMetrics", "turnDetector":"LocalSmartTurnAnalyzerV3"}`.
  4. **Offline simulator parity:** [`harness/simulators/pipecat-sim.mjs`](../../harness/simulators/pipecat-sim.mjs) implements zero-dep RFC 6455 WebSocket `/api/stream` with deterministic energy VAD, `flush`/`barge_in` control frames, `turn_complete`, and `transcript_empty` simulation so clean-room cycles grade `@item-02-012` offline.
  5. **Browser reliability & empty-transcript recovery:** When Parakeet returns an empty/blank transcript after `turn_complete`, `kipina-voice` emits `{"type":"transcript_empty", "inputFilter", "turnDetector":"LocalSmartTurnAnalyzerV3", "filterMetrics"}` so `kipina-core` records the filter metrics and `/voice` returns cleanly from `THINKING` back to `LISTENING`. On explicit `"Start voice"` click (never on page load), `/voice` synchronously unlocks both `AudioContext` (resumed before streaming) and a single reusable Kokoro `Audio` element (preventing Brave/Safari `NotAllowedError` inside async WebSocket callbacks), guards against initial speaker-echo self-barge-in while preserving real voice barge-in, and renders payload-free live mic/stream activity feedback.
- **Consequences:** Hands-free conversational turn detection, reliable Kokoro reply playback, empty-transcript recovery, and automatic voice barge-in work natively over Tailscale Serve HTTPS (desktop & mobile) with zero extra Tailscale nodes, zero published sidecar ports, and sub-second end-of-speech latency because VoxLock filters audio incrementally in real time during speech.

## ADR-016 — Slice 05 Multimodal Canvas & First-Party MCP Apps Host (`ui://` Sandboxed Iframe + JSON-RPC 2.0 `postMessage`)
- **Status:** **Accepted** (Slice `05`, `@item-05-001`..`@item-05-006`)
- **Context:** Original AWP renders interactive visual modalities (Mermaid diagrams, Marp slide decks, editable canvases) inside `/voice`'s `Interactive canvas` using the MCP Apps standard (`@modelcontextprotocol/ext-apps` JSON-RPC 2.0 over `window.postMessage` + `host-context-changed` theme sync). Kipinä's Slice 05 (`05-multimodal-canvas`) specifies owner-scoped multimodal artifacts (`diagram`, `slides`, `canvas`, `audio_transform`), append-only version lineage, isolated sandbox execution, and 1-click insight promotion to personal knowledge.
- **Decision:**
  1. **Durable append-only canvas storage in Kipinä Core (SQLite):** Add `canvases`, `canvas_versions`, and `domain_events` tables in `kipina.db` / `kipina.canvas`. `POST /api/canvas` creates version `1` and appends a `CanvasCreated` domain event; `POST /api/canvas/:id/edits` appends version `N+1` without mutating earlier versions and appends `CanvasVersionSaved`; `POST /api/canvas/:id/promote` captures a `proposed` knowledge note linked to `source_conversation_id` and the canvas artifact and appends `CanvasInsightPromoted`. All routes enforce strict owner isolation (`401` unauthenticated, `404` cross-owner, `400` unsupported modality naming all 4 supported modalities or blank title/content).
  2. **First-party `ui://` MCP Apps served by Kipinä Core:** Expose `GET /api/mcp-apps` (authenticated catalog) and `GET /api/mcp-apps/resource?uri=ui://...` (authenticated HTML with `Content-Type: text/html; charset=utf-8` and `Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;`) for four zero-CDN first-party apps: `ui://diagram/main`, `ui://slides/main`, `ui://canvas/main`, and `ui://audio-transform/main`.
  3. **Zero-dependency MCP Apps Host (`impl/resources/public/mcp-app-host.js`):** Mounts any first-party `ui://` resource inside an opaque-origin `<iframe sandbox="allow-scripts">` (never `allow-same-origin`) via `srcdoc`, implements standard MCP Apps JSON-RPC 2.0 `postMessage` (`ui/initialize`, `ui/notifications/initialized`, `ui/notifications/tool-input`, `ui/notifications/tool-result`, `ui/notifications/host-context-changed`, `ui/notifications/size-changed`), and gates `tools/call` strictly to declared owner canvas commands (`saveCanvasEdit`, `promoteCanvasInsight`) proxied over authenticated Core HTTP endpoints.
  4. **Embedded in `/canvas` and `/voice`'s `Interactive canvas`:** Provide `/canvas` with full WebMCP `<form toolname="...">` affordances (`transformReply`, `saveCanvasEdit`, `readCanvas`, `promoteCanvasInsight`) and AWP Pi Design System responsive layout, plus embed the same MCP App host directly inside `/voice`'s `Interactive canvas` so spoken turns can switch cleanly into interactive Diagrams, Slides, or Editable Canvases without leaving `/voice` (keeping the idle `/voice` stage clean).
- **Consequences:** Full MCP Apps interoperability with zero external build chains, zero third-party CDNs, zero extra containers, true opaque-origin iframe isolation, and durable SQLite version lineage across restarts.


