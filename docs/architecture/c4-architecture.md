# Kipinä Architecture — From Discovery Event Modeling to C4 (`C1` / `C2` / `C3`)

- **Audience:** Product Owner (Audience of One) and engineers/agents regenerating `impl/`.
- **Decision / Question Answered:** How do Kipinä's **6 Event-Stormed Bounded Contexts** map cleanly into C4 Architecture (`C1` Context → `C2` Container → `C3` Component), and how does a **Modular Monolith** topology preserve the exact same domain boundaries as a **Distributed** topology?
- **System in Scope:** **Kipinä** — a private, voice-first thinking companion, bi-temporal digital twin with human attribution, and durable task workspace.
- **Grounded in:** `raw/interviews/2026-12-03-owner-discovery-to-c4-methodology-interview.md`, `docs/wiki/why-kipina.md`, `specs/discovery-requirements.feature`, and `spikes/technical-discovery.md`.

---

## 0. The Multi-Mental-Model Progression (Discovery → C4 → Infra)

```mermaid
flowchart LR
  ES["1. Big-Picture Event Storming<br/>Commands -> Domain Events<br/>(Shared human map)"] --> EM["2. Event Modeling Drill-Down<br/>Read Models, Policies, Aggregates,<br/>6 Bounded Contexts"]
  EM --> C4["3. C4 Architecture Model<br/>Bounded Contexts -> C3 Components (Monolith)<br/>OR C2 Containers (Distributed)"]
  C4 --> TD["4. Technical Discovery (Spikes)<br/>Infra spec: In-Memory Bus + SQLite WAL<br/>vs. NATS / DynamoDB Streams"]
```

---

## 1. C1 — System Context

Shows who uses Kipinä and every external system outside Kipinä's boundary.

```mermaid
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

---

## 2. C2 — Container Diagram (Active Modular Monolith Topology)

Zooms into **Kipinä**. Every box is an independently runnable application or data store.

```mermaid
flowchart LR
  OWNER["Authenticated Owner<br/>[Person]"]
  TS["Tailscale Serve<br/>[External System]"]

  subgraph KIPINA_SYS["Kipinä [Software System — Single Private Host]"]
    CLIENT["Kipinä Client<br/>[Container: ClojureDart / Flutter]<br/>Unified Voice, Chat, Tasks,<br/>Knowledge & Catch-Me-Up UI"]
    CORE["Kipinä Core<br/>[Container: Clojure / Babashka]<br/>Modular Monolith: HTTP + WebMCP API,<br/>Pure Decider & 6 Bounded Contexts"]
    DB[("Kipinä Store<br/>[Container: SQLite WAL]<br/>Normalized state tables +<br/>append-only domain_events + note_terms")]
    VOL[("Local Audio Volume<br/>[Container: Host Filesystem]<br/>Private bounded 5-session<br/>diagnostic audio ring buffer")]
  end

  OWNER -->|"Uses unified UI<br/>[HTTPS]"| TS
  TS -->|"Proxies authenticated requests<br/>[HTTP + Tailscale-User-Login]"| CLIENT
  CLIENT -->|"Sends Commands & reads Projections<br/>[JSON / HTTP]"| CORE
  CORE -->|"Commits state + domain_events atomically<br/>[SQLite WAL BEGIN IMMEDIATE]"| DB
  CORE -->|"Writes & evicts diagnostic audio<br/>[Local File I/O]"| VOL
```

---

## 3. C3 — Component Diagram (Inside `Kipinä Core` Modular Monolith)

Zooms into the single **`Kipinä Core`** container. Each of the **6 Event-Stormed Bounded Contexts** maps to a cohesive **C3 Component**, gated by the pure **Decider** and coordinated via an **In-Memory Event Bus** + atomic **Hybrid Store**.

```mermaid
flowchart TB
  CLIENT["Kipinä Client [Container]"]

  subgraph CORE_BOX["Kipinä Core [Container: Clojure / Babashka]"]
    AUTH["1. Identity & Access Boundary<br/>[Component: kipina.auth]<br/>Verifies Bearer / Tailscale-User-Login;<br/>rejects spoofed X-Owner"]
    DEC["Pure Event Decider & In-Memory Bus<br/>[Component: kipina.decider]<br/>Validates Given-When-Then invariants;<br/>emits domain events"]

    CONV["2. Conversation & Context<br/>[Component: kipina.domain]<br/>Sessions, turns, tool chips,<br/>uncertain gate & compaction hold"]
    VOICE["3. Live Voice & Canvas<br/>[Component: kipina.domain]<br/>Explicit opt-in, mute, barge-in,<br/>multimodal canvas transforms"]
    TASK["4. Durable Task Delegation<br/>[Component: kipina.domain]<br/>Idempotent admit, atomic single-route,<br/>progress, narration & action traces"]
    TWIN["5. Digital Twin & Attribution<br/>[Component: kipina.domain]<br/>Proposed review, bi-temporal supersede,<br/>people/sources lineage & Catch-Me-Up"]
    DIAG["6. Audio Diagnostics<br/>[Component: supporting]<br/>Filter preference &<br/>5-session FIFO eviction"]

    STORE["Hybrid WAL Persistence Adapter<br/>[Component: kipina.store]<br/>Atomic normalized tables +<br/>domain_events + note_terms"]
  end

  DB[("Kipinä Store [Container: SQLite WAL]")]

  CLIENT -->|"HTTP / WebMCP commands & queries"| AUTH
  AUTH -->|"Authenticated owner command"| CONV
  AUTH -->|"Authenticated owner command"| VOICE
  AUTH -->|"Authenticated owner command"| TASK
  AUTH -->|"Authenticated owner command"| TWIN
  AUTH -->|"Authenticated owner command"| DIAG

  CONV & VOICE & TASK & TWIN & DIAG -->|"Validates transition & emits events"| DEC
  DEC -->|"Commits normalized state + domain_events"| STORE
  STORE -->|"SQLite WAL transaction"| DB
```

---

## 4. Topology Equivalence Perspective: Modular Monolith (`C3`) vs. Distributed (`C2`)

The **Bounded Contexts never change** when deployment topology changes — only *where* they sit in C4 and *which* event bus Technical Discovery selects:

| Architectural Dimension | Kipinä Today (Modular Monolith) | Distributed Evolution (If Ever Needed) |
|---|---|---|
| **Where Bounded Contexts live in C4** | **C3 Components** inside 1 `Kipinä Core` Container | **C2 Containers** (one deployable service per Bounded Context) |
| **Event Bus (Technical Discovery)** | In-Memory Bus + `domain_events` table in SQLite WAL | External broker container (**NATS**, **Kafka**, or **DynamoDB Streams**) |
| **Data Ownership** | Logical table boundaries inside one SQLite WAL | Separate database container per Bounded Context |
| **Domain Specs & GWT Tests** | **Identical** (`docs/wiki/`, `specs/*.feature`, `specs/*.allium`) | **Identical** (zero spec rewrite) |

---

## 5. Explicit Assumptions & Open Technical Questions

- **Assumption 1 (Audience of One):** Single-host Modular Monolith (`SQLite WAL` + in-memory bus) is optimal for Kipinä's latency (`0.56 ms` 5k-note search), zero-ops simplicity, and `<1 MB` anti-bloat ceiling.
- **Assumption 2 (Explicit Event Intermediary):** Even in the Modular Monolith, all cross-context reactions (e.g., `VoiceSessionStopped` → `AudioDiagnosticRecorded`, `AssistantReplyRecorded` → `KnowledgeNoteCaptured`) flow through explicit domain events rather than hidden table coupling.
- **Open Technical Spikes:** Voice transport & `<300ms` barge-in (`T3`), MCP App canvas bridge (`T4`), and durable background worker supervision (`T5`) remain tracked in `spikes/technical-discovery.md`.
