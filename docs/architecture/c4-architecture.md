# Kipinä Architecture — Modular Monolith on ObneyAI Grain (`C1` / `C2` / `C3`)

- **Audience:** Product Owner (Audience of One) and engineers/agents regenerating `impl/`.
- **Architectural Decision (`ADR-007`):** **Modular Monolith** built on **ObneyAI Grain** (`grain-core-v2` + `grain-event-store-sqlite-v3` + LMDB Read-Model Cache + `grain-event-model`). All **6 Event-Stormed Bounded Contexts** live as cohesive **C3 Components** (`service/<context>/`) inside one `Kipinä Core` container.
- **System in Scope:** **Kipinä** — a private, voice-first thinking companion, bi-temporal digital twin with human attribution, and durable task workspace.
- **Grounded in:** `docs/architecture/decisions.md` (`ADR-007`), `docs/wiki/why-kipina.md`, `specs/discovery-requirements.feature`, and `ragavsathish/loyly` (`docs/wow/discovery.md`).

---

## 1. C1 — System Context

Shows who uses Kipinä and every external system outside Kipinä's boundary.

![C4 C1 Context](diagrams/c4-c1-context.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/architecture/diagrams/c4-c1-context.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 32, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart TB
  OWNER["Authenticated Owner<br/>[Person]<br/>Thinks out loud, reviews knowledge,<br/>delegates & inspects tasks"]

  KIPINA["Kipinä<br/>[Software System]<br/>Voice-first thinking companion,<br/>bi-temporal digital twin & durable workspace"]

  TS["Tailscale Serve<br/>[External System]<br/>Private-network HTTPS proxy &<br/>zero-login owner identity edge"]
  VOICE_EXT["Voice & Audio Pipeline<br/>[External System]<br/>Local STT, TTS, VAD &<br/>VoxLock / RNNoise filtering"]
  LLM["LLM & Tool Runtime (Pi)<br/>[External System]<br/>Conversational turns, multimodal canvas<br/>generation & browser action traces"]
  SOURCES["External Learning Sources<br/>[External System]<br/>YouTube talks, conferences &<br/>attributed teacher links (UR-07)"]
  LOYLY["Löyly Verification Harness<br/>[External System]<br/>Side-repo affordances check,<br/>clean-room grading & probes"]

  OWNER -->|"Talks, reviews & inspects<br/>[HTTPS via Tailnet]"| TS
  TS -->|"Forwards verified identity<br/>[HTTP + Tailscale-User-Login]"| KIPINA
  KIPINA -->|"Streams local audio & TTS<br/>[Local PCM / WebRTC]"| VOICE_EXT
  KIPINA -->|"Dispatches turns & durable tasks<br/>[JSON / Subprocess]"| LLM
  KIPINA -.->|"Stores clickable attribution links<br/>[HTTPS URLs]"| SOURCES
  LOYLY -->|"Runs black-box checks<br/>[HTTP / CLI]"| KIPINA
```

</details>

---

## 2. C2 — Container Diagram (Modular Monolith + ObneyAI Grain)

Zooms into **Kipinä**. Every box is an independently runnable application or storage container on the single private host.

![C4 C2 Containers](diagrams/c4-c2-containers.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/architecture/diagrams/c4-c2-containers.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 32, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart LR
  OWNER["Authenticated Owner<br/>[Person]"]
  TS["Tailscale Serve<br/>[External System]"]

  subgraph KIPINA_SYS["Kipinä [Software System — Single Private Host · Modular Monolith]"]
    CLIENT["Kipinä Client Surfaces<br/>[Container: Mattermost Team Edition + Kipinä Web UI]<br/>Async Chat/Approvals (Mattermost) &<br/>Simplified Voice, Canvas & Digital Twin UI"]
    CORE["Kipinä Core<br/>[Container: Clojure · ObneyAI Grain]<br/>Modular Monolith (Integrant):<br/>grain-core-v2, HTTP + WebMCP API,<br/>Pub/Sub, Todo Processors & 6 Contexts"]
    ESTORE[("Grain Event Store<br/>[Container: grain-event-store-sqlite-v3]<br/>Embedded SQLite WAL, tenant-scoped events,<br/>indexed tags, Fressian & bounded compaction")]
    LMDB[("Grain Read-Model Cache<br/>[Container: LMDB KV Store]<br/>Fast local projections &<br/>note_terms search index")]
    VOL[("Local Audio Volume<br/>[Container: Host Filesystem]<br/>Private bounded 5-session<br/>diagnostic audio ring buffer")]
  end

  OWNER -->|"Uses unified UI<br/>[HTTPS]"| TS
  TS -->|"Proxies authenticated requests<br/>[HTTP + Tailscale-User-Login]"| CLIENT
  CLIENT -->|"Sends Commands & Queries<br/>[JSON / HTTP]"| CORE
  CORE -->|"Appends & tails tenant events<br/>[SQLite WAL / Fressian]"| ESTORE
  CORE -->|"Reads & updates projections<br/>[Local LMDB]"| LMDB
  CORE -->|"Writes & evicts diagnostic audio<br/>[Local File I/O]"| VOL
```

</details>

---

## 3. C3 — Component Diagram (Inside `Kipinä Core` on ObneyAI Grain)

Zooms into the single **`Kipinä Core`** container. Each of the **6 Event-Stormed Bounded Contexts** maps to a cohesive **Grain Service Component** (`defschemas`, `defevent`, `defcommand`, `defreadmodel`, `defquery`, `defprocessor`), validated at boot by **`grain-event-model`** and coordinated via Grain's built-in **Event Bus / Pub-Sub**.

![C4 C3 Components](diagrams/c4-c3-components.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/architecture/diagrams/c4-c3-components.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 32, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart TB
  CLIENT["Kipinä Client [Container]"]

  subgraph CORE_BOX["Kipinä Core [Container: Clojure · ObneyAI Grain Modular Monolith]"]
    AUTH["1. Identity & Access Boundary<br/>[Component: service/auth]<br/>Verifies Tailscale-User-Login / Bearer;<br/>enforces :authorized? & single-owner :tenant-id"]

    CONV["2. Conversation & Context<br/>[Component: service/conversation]<br/>defcommand/defreadmodel:<br/>sessions, turns, uncertain gate, compaction hold"]
    VOICE["3. Live Voice & Canvas<br/>[Component: service/voice]<br/>defcommand/defevent:<br/>opt-in, mute, barge-in (Q1), canvas transforms"]
    TASK["4. Durable Task Delegation<br/>[Component: service/tasks]<br/>defcommand + defprocessor:<br/>idempotent admit, single-route, traces"]
    TWIN["5. Digital Twin & Attribution<br/>[Component: service/digital_twin]<br/>defreadmodel/defquery:<br/>proposed review, bi-temporal supersede, UR-07, Catch-Me-Up"]
    DIAG["6. Audio Diagnostics<br/>[Component: service/diagnostics]<br/>defprocessor:<br/>filter preference & 5-session FIFO eviction"]

    GRAIN["Grain CQRS Engine & Event Bus<br/>[Component: grain-core-v2 + grain-event-model]<br/>Malli defschemas, command/query dispatch,<br/>in-process pub/sub, defprocessor & boot validation"]
  end

  ESTORE[("Grain Event Store<br/>[grain-event-store-sqlite-v3]")]
  LMDB[("Read-Model Cache<br/>[LMDB]")]

  CLIENT -->|"HTTP / WebMCP commands & queries"| AUTH
  AUTH --> CONV & VOICE & TASK & TWIN & DIAG
  CONV & VOICE & TASK & TWIN & DIAG -->|"Emits defevent / runs defreadmodel"| GRAIN
  GRAIN -->|"Appends & tails events"| ESTORE
  GRAIN -->|"Materializes projections"| LMDB
```

</details>

---

## 4. Why ObneyAI Grain Fits Kipinä's Modular Monolith

- **Zero architectural drift:** Grain constrains the expression space to Event Modeling primitives (`defschemas`, `defevent`, `defcommand`, `defreadmodel`, `defquery`, `defprocessor`, `defperiodic`) so both humans and clean-room agents follow the exact same structure.
- **Swappable event store, same code:** Development/tests use Grain's `:in-memory` store; single-host production uses **`grain-event-store-sqlite-v3`** (WAL mode, tenant-scoped events, indexed tag filtering, Fressian serialization, atomic bounded compaction). If Kipinä ever needed multi-node scale, swapping to `grain-event-store-postgres-v3` + `grain-control-plane` is a single dependency and `:conn` map change—zero domain rewrite.
- **Native Todo Processors (`defprocessor`):** Reactive policies surfaced in Event Storming (e.g., `VoiceSessionStopped` → `AudioDiagnosticRecorded` + 5-slot FIFO eviction, `AssistantReplyRecorded` → proposed `KnowledgeNoteCaptured`, durable task polling) map 1:1 to `defprocessor`.
