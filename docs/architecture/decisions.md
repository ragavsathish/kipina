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





