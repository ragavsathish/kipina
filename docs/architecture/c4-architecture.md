# Kipinä Architecture (C4 Context & 3-Container Map)

Kipinä separates **domain truth** (`docs/wiki/`, `docs/plan/`, `specs/`) from **implementation architecture** (`docs/architecture/`, `impl/`). Only **3 bounded contexts** exist, and WIP is capped at **1 active slice at a time**.

## System Context & Bounded Containers

```mermaid
flowchart LR
    OWNER(["Authenticated Owner<br/>Browser / PWA"])

    subgraph KIPINA["Kipinä Platform (Single Docker Compose Host)"]
        CORE["1. core (Active — Slice 01)<br/>Owner Auth · Durable Sessions<br/>Idempotent Task Admission<br/>WebMCP + DTCG UI · SQLite WAL"]
        VOICE["2. voice (Parked — Slice 02)<br/>Explicit Mic Start · Live Voice Sidecar<br/>Routes turns into core API"]
        KNOW["3. knowledge (Parked — Slice 03)<br/>Completed-Turn Extraction<br/>Owner Search & Fact Approval"]
    end

    LOYLY["Side-Repo Verification Harness<br/>(loyly-clj: affordances, Playwright,<br/>100-race protocol, SIGKILL probes)"]

    OWNER -->|"HTTPS (verified owner auth)"| CORE
    OWNER -.->|"Explicit mic click (Slice 02)"| VOICE
    VOICE -.->|"HTTP turn/task API"| CORE
    CORE -.->|"Completed turn events (Slice 03)"| KNOW
    LOYLY -.->|"Black-box probes (zero repo footprint)"| CORE
```

## Strict Boundary Rules

1. **`core` owns identity, sessions, and tasks:** `voice` and `knowledge` never read or mutate `core`'s SQLite file directly — they talk only through `core`'s declared HTTP/WebMCP API.
2. **One web surface:** Every action in `affordances.yaml` is rendered once as a native `<form toolname="...">` and registered once as a WebMCP tool through a single shared client dispatcher.
3. **Zero vendored bundles:** No compiled HTML/JS bundles >1 MB are committed into `impl/` (enforced by `harness/check-docs.sh`).
4. **Side-repo verification:** Heavy verification tools (Playwright, concurrency stress, hardening probes, optional OCI/Bayesian tools) stay in the sibling `loyly` repository so `kipina` stays lean.
