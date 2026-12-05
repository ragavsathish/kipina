# Kipinä Technical Discovery & Spikes (`T1`–`T9`)

This document tracks the **technical spikes and architectural unknowns** surfaced alongside our 6-screen UX Event Modeling workshop (`docs/architecture/discovery-world-simulation.md`). Stack-free domain rules remain in `docs/wiki/`; this document owns implementation tradeoffs and spike exit criteria.

---

## Persistence Strategy: Hybrid SQLite WAL (Approved)

Kipinä Core uses a **Hybrid** persistence model inside a single SQLite WAL database:

1. **Normalized state tables** (`conversations`, `turns`, `tool_activities`, `voice_sessions`, `tasks`, `task_progress`, `knowledge_notes`, `audio_diagnostics`) serve fast, indexed queries and read-model projections.
2. **Append-only `domain_events` audit log** (`seq INTEGER PRIMARY KEY AUTOINCREMENT, event_type TEXT, aggregate_id TEXT, owner_id TEXT, payload TEXT, created_at TEXT`) is written **inside the exact same SQLite transaction** as every state mutation.
3. **Pure Decider Gate (`kipina.decider`)** validates every command against the canonical Given-When-Then rules in `specs/events.edn` before the transaction commits, guaranteeing that runtime behavior and executable Event Model specs never drift.

---

## Technical Spikes by Discovery Screen

| Spike | Screen | Unknown / Risk | Exit Criteria |
|---|---|---|---|
| **T1** | Screen 1 (Conversation) | **Hybrid SQLite WAL transaction boundary** — ensuring normalized tables + `domain_events` append atomically with zero lock contention under concurrent UI polls. | Single-transaction write helper tested under concurrent readers + crash-reopen verifying `domain_events` count matches committed mutations. |
| **T2** | Screen 1 (Conversation) | **Crash-recovery receipts for typed turns & compaction** — transitioning in-flight `turn_id` and `compaction_command_id` rows to `uncertain` / `held` after abrupt restart without duplicating work. | Restart-injection test proves in-flight turn blocks new different messages (`:PendingTurnUnresolved`) and interrupted compaction emits `ContextCompactionHeld`. |
| **T3** | Screen 2 (Live Voice) | **Voice transport & `<300ms` barge-in** — browser mic capture to local/self-hosted STT/TTS while preserving `"Audio stays on this machine"` and immediate audio cutoff on `InterruptVoice`. | Prototype measures barge-in audio stop latency `<300ms` and verifies zero external audio egress. |
| **T4** | Screen 2 & 4 (Canvas / Review) | **MCP App `ui://` sandbox bridge** — rendering `mermaid`, `excalidraw`, `slides`, and `journal-review` inside ClojureDart/Flutter Web + Desktop/Mobile and forwarding user actions as authenticated commands. | Working sandboxed `postMessage` / WebView bridge rendering `ui://journal-review/main.html` and dispatching `ApproveNote` / `RejectNote`. |
| **T5** | Screen 3 (Task Board) | **Durable task worker & monotonic progress stream** — supervising background work (Clojure executor or Pi Durable subprocess) so `TaskProgressRecorded(seq)` resumes cleanly across restarts. | Kill-and-restart test confirms task status and `seq` progress resume without duplicate or lost completion events. |
| **T6** | Screen 3 (Task Board) | **Owner-only artifact download over Tailscale HTTPS** — enforcing `https://*.ts.net` + `Tailscale-User-Login` on `/api/tasks/{id}/artifacts/{name}` with path-traversal protection. | Security test rejects `..` traversal, spoofed `X-Owner`, non-owner requests, and non-Tailscale origins. |
| **T7** | Screen 5 (Knowledge) | **SQLite FTS5 vs Oxigraph/WASM** — validating that SQLite FTS5 + normalized `knowledge_notes` / `note_topics` / `note_edges` replaces `awp-v2`'s browser WASM RDF engine while keeping `impl/` `<1 MB`. | Benchmark confirms `<20ms` keyword + topic search and topic-edge graph projection for 5,000 notes with zero WASM dependency. |
| **T8** | Screen 5 (Knowledge) | **Interactive dot-grid Knowledge Map in ClojureDart/Flutter** — smooth pan/tap topic-note graph on desktop (`1320×840`) and mobile (`390×844`) with zero `RenderFlex` overflow. | Flutter widget test renders 25 nodes + edges across desktop & mobile viewports with tap-to-inspect detail card. |
| **T9** | Screen 6 (Diagnostics) | **Local audio filter pipeline & 5-session ring buffer** — storing `raw` / `voxlock` / `rnnoise` buffers on the host volume with automatic eviction of the oldest session on the 6th completion. | Integration test verifies 6th `StopVoiceSession` emits `AudioDiagnosticEvicted(oldest)` and unlinks old audio files from disk. |

---

## Completed Spike Results

### Spike `T1` + `T7` — Hybrid SQLite WAL + Bi-Temporal Knowledge + Attribution (`spikes/t1_t7_hybrid_sqlite_fts5.bb`) — **PASSED**
- **Key Discovery:** Ubuntu's system `sqlite3` CLI is compiled **without `ENABLE_FTS5`** (`no such module: fts5`). Switching to a portable, zero-extension **`note_terms(owner_id, term, note_id) WITHOUT ROWID`** inverted index works on 100% of SQLite builds with zero vendored dependencies.
- **Measured Performance (5,003 confirmed notes):** **`0.56 ms`** average search latency (`11.28 ms` for 20 queries — **35× faster** than the `<20 ms` `NFR-05.2` target), `1.20 MB` DB file, `0` bytes vendored code.
- **Proven Domain Queries:** Atomic `BEGIN IMMEDIATE` WAL writes to normalized tables + `domain_events`, bi-temporal superseding (`valid_to` + `supersedes_note_id`), **Human Attribution** (`people` + `sources` + `note_attributions` resolving Chad Fowler & Sami), and **"Catch Me Up"** temporal event query.

### Spike `T10` — ObneyAI Grain Modular Monolith (`spikes/t10_grain_sqlite_spike/`) — **PASSED**
- **Pinned Dependency:** `ObneyAI/grain` (`grain-core-v2` + `grain-event-store-sqlite-v3`) @ `ebfa6762666cd55daa85dc23400e079d9e42e41a` on OpenJDK 21 + Clojure CLI 1.12.7.
- **Technical Discovery Findings:**
  1. **JVM Flags for LMDB on Java 21:** `kv-store-lmdb` requires `-J--add-opens=java.base/java.nio=ALL-UNNAMED -J--add-opens=java.base/sun.nio.ch=ALL-UNNAMED`.
  2. **Runtime Boundary:** Grain runs on **JVM Clojure** (`clojure -M`), not Babashka (`bb`), because it uses `sqlite-jdbc`, `lmdbjava`, `fressian`, and `Integrant`.
  3. **Exact Primitives Verified:** `defevent`, `(defschemas commands ...)`, `defreadmodel`, `defcommand`, `ai.obney.grain.time.interface/now` (`OffsetDateTime` required by `:command/timestamp`), `es/start {:conn {:type :sqlite :database-file ...}}`, and `kv/start (lmdb/->KV-Store-LMDB ...)`.
  4. **Zero-Config Alignment with Kipinä Specs:** Grain itself pairs **Allium** (`*.allium`) for observable behavior with **Event Models** for CQRS topology—matching Kipinä's existing `specs/*.allium` + `specs/discovery-requirements.feature` standard.
- **Measured Passing Proof (`clojure ... -M -m kipina.spike.t10-grain`):**
  - Malformed command rejected by Malli schema (`::anom/incorrect`, `0` events appended) — proves `NFR-06.3`.
  - 7 Slice 04 Digital Twin & Attribution commands (`capture-note`, `approve-note`, `supersede-note`, `attribute-source` for Chad Fowler & Sami) committed to SQLite WAL + LMDB projected in `1124.1 ms` (cold JVM/SQLite init).
  - **Full store shutdown + cold LMDB rebuild from SQLite WAL** matched pre-restart state 100% in **`68.0 ms`** — proves `NFR-06.1`.
  - **Structural `:tenant-id` isolation:** second tenant observed `0` notes from Owner A — proves `NFR-06.2`.

### Spike `T4` — Sandboxed Multimodal Canvas Bridge (`spikes/t4_multimodal_canvas_bridge.py`) — **PASSED**
- **Proved in real Chromium (Playwright):**
  - `iframe sandbox="allow-scripts"` (no `allow-same-origin`) blocks `window.parent.document` access (`SANDBOX_ISOLATED`).
  - Renders **Diagram** (SVG), **Interactive Teacher Slides** (step-through), and **Editable Collaborative Canvas** inside the isolated frame.
  - Typed `postMessage` events (`kipina.canvas.edit`, `kipina.canvas.promote`) round-trip through the host shell to authenticated owner endpoints (`POST /api/canvas/:id/edits` → version `2`, `POST /api/canvas/:id/promote` → proposed `note-1`) without exposing owner tokens to the sandbox.
- **Graduated into:** `docs/plan/05-multimodal-canvas/{spec.feature,affordances.yaml}` (`@item-05-001`..`005`).

---

## Persistence Evaluation: SQLite WAL / Grain vs. Datomic vs. XTDB v2 (2026)

All three backends sit cleanly behind `kipina.ports.event-store/EventStore` (`ADR-008`).

| Dimension | SQLite WAL + ObneyAI Grain (Active) | Datomic (Local / Pro) | XTDB v2 (v2.2, JUXT) |
| :--- | :--- | :--- | :--- |
| **Bi-temporality (`UR-06`)** | Explicit (`valid_from`/`valid_to` + `domain_events`) | System-time (`d/as-of`) native; valid-time modeled by app | **First-class SQL:2011 bi-temporal** (`VALID_TIME` + `SYSTEM_TIME` automatic on every table, zero triggers/history tables) |
| **Query & Wire Protocol** | SQL + Malli + pure Clojure reducers | Datalog + Pull | **SQL (Postgres wire protocol) + XTQL** + Arrow Flight/ADBC |
| **License & Lock-in** | Open-source (Public Domain + MIT) | Free binary, closed source | **Open-source (MPL 2.0)**, built by JUXT (same team as Allium) |
| **Schema Model** | Malli schemas in code (`defschemas`) | DB-enforced attribute schema | Dynamic/schemaless documents (pairs naturally with Malli) |
| **Single-Host Footprint** | **Tiny** (~1 MB DB, zero extra daemon, `0.56 ms` 5k-note search, `--read-only` OCI works offline) | Small (`Datomic Local` single-JVM; `Pro` needs transactor + peer) | **Heavier** (Apache Arrow columnar engine + LSM/object-store design; best as a dedicated Docker container or embedded JVM node with higher RAM floor) |
| **Fit for Kipinä** | **Best default today** (zero-ops Audience of One, 35× under latency budget) | Great if you want Datalog graph traversal across notes/attributions | **Strongest native bi-temporal fit** for *"What did my Digital Twin believe on date X, given what I knew on date Y?"* — ideal optional adapter behind `EventStore` or read-only bi-temporal mirror (XTDB 2.2 external sources) |

### Recommendation
1. **Keep SQLite WAL + ObneyAI Grain as the primary embedded store** for single-host Audience-of-One simplicity and `<1 MB` / sub-millisecond footprint.
2. **Keep `kipina.ports.event-store/EventStore` (`ADR-008`) as the strict boundary** so either a **`DatomicEventStore`** (Datalog graph queries) or **`XtdbEventStore`** (native SQL:2011 bi-temporal `FOR VALID_TIME AS OF` / `FOR SYSTEM_TIME AS OF` over Postgres wire / `next.jdbc`) can be plugged in without changing any domain service or spec.

### Spike `T11` — Embedded XTDB v2.1.0 for Bounded Context #5 (Digital Twin & Attribution)
- **Status:** **PASSED** (`spikes/t11_xtdb_digital_twin_spike/`, pinning `com.xtdb/xtdb-core` & `com.xtdb/xtdb-api` `2.1.0` with local disk log + storage).
- **Empirical measurements:**
  - **Bi-temporal `UR-06`:** **PASS** — `INSERT` (`_valid_from`), supersede, and retroactive `UPDATE ... FOR PORTION OF VALID_TIME` all worked natively; `FOR SYSTEM_TIME AS OF T1 FOR VALID_TIME AS OF '2026-02-01'` returned the exact pre-correction belief (`"Use microservices"`), latest `Feb 1` returned `"Use Modular Monolith (initial draft)"`, and current returned `"Use Modular Monolith + Grain"` with zero history tables.
  - **Attribution `UR-07` & Catch-Me-Up:** **PASS** — direct query by `attributed_person` and Catch-Me-Up delta via `_system_from > T1`.
  - **`EventStore` port parity (`ADR-008`):** **PASS** — Malli schema rejection, monotonic `:seq`, strict owner isolation, aggregate filter, and replay all passed.
  - **Latency:** Bi-temporal query `p50 = 20.0 ms`, `p95 = 40.0 ms` (vs. `0.56 ms` on SQLite WAL).
  - **Footprint & Startup:** Cold JVM boot `12.8 s`; warm node restart `108.4 ms` + `71.2 ms` async log catch-up; disk `16.8 KB`; **RSS `433–487 MB`** (`heap 112–143 MB` + Arrow off-heap).
  - **Operational gotcha caught:** `xtdb.node/start-node` replays the local log **asynchronously**; any production adapter MUST await log catch-up on boot before serving reads (otherwise immediate post-restart reads can see an incomplete projection).
- **Takeaway for Context #5:** XTDB v2 is **ergonomically superb** for Digital Twin bi-temporality (`UR-06`/`UR-07`) and works cleanly as an opt-in adapter for Context #5 (`:xtdb-v2`), at the cost of `~450 MB` RSS, `+12 s` cold boot, and `~20 ms` query latency vs. SQLite's `<1 ms` and tiny footprint.

### Spike `T12` — Oxigraph `0.5.13` (Rust + RocksDB + SPARQL HTTP) for Bounded Context #5
- **Status:** **PASSED** (`spikes/t12_oxigraph_digital_twin_spike/run_spike.py`, `oxigraph 0.5.13` `serve` over standard W3C SPARQL 1.1 HTTP `/query`, `/update`, `/store`).
- **Empirical measurements (head-to-head vs. Spike `T11` XTDB v2.1.0):**
  - **Cold boot:** `221.0 ms` (vs. XTDB `12,754 ms` — **58× faster**).
  - **Memory footprint:** **RSS `20.4–21.4 MB`** (vs. XTDB `433–487 MB` — **22× smaller**).
  - **Bi-temporal `UR-06`:** **PASS** via Named Graphs (`validFrom`/`validTo` + `sysFrom`/`sysTo` metadata per assertion graph) — exact same `Now`, `Feb 1 (latest)`, and `Feb 1 (as of T1)` answers.
  - **Multi-hop `PROV-O` Attribution (`UR-07`) & Catch-Me-Up:** **PASS** — `kip:g_tx4 prov:wasDerivedFrom+ ?ancestor` natively traced multi-hop lineage to `['Rich Hickey', 'Simon Brown']` with URLs; Catch-Me-Up delta returned `3` rows since `T1`.
  - **Open-Standard Export:** **PASS** — `GET /store` exported the entire Digital Twin as `42` W3C N-Quads (`4.1 KB`, zero vendor lock-in).
  - **Query latency (50 HTTP SPARQL runs):** **`p50 = 1.06 ms`, `p95 = 20.25 ms`** (vs. XTDB in-process `p50 = 20.0 ms`, `p95 = 40.0 ms` — **19× faster p50**).
  - **Cold restart:** `169.8 ms` · Disk `216.2 KB` · **immediately consistent** (no async catch-up window).
- **Takeaway for Context #5:** For an Audience-of-One private host, **Oxigraph `0.5` is the standout CQRS Read-Model / Knowledge-Graph companion** for Bounded Context #5 (materialized from SQLite/Grain `domain_events` via `EventStore`): `21 MB` RAM, `1 ms` SPARQL latency, native W3C `PROV-O` multi-hop attribution, and plain N-Quads backup. Choose XTDB v2 only if you want zero temporal modeling inside a single JVM and are happy paying `~450 MB` RSS.

### Spike `T5` — Durable Background Task Worker + Live Action Traces + `SIGKILL` Resume (Bounded Context #4, `UR-04`)
- **Status:** **PASSED** (`spikes/t5_durable_worker_spike/run_spike.py`, exercised live against `Kipinä Core` SQLite WAL HTTP API).
- **Empirical measurements:**
  - **Idempotent admission:** Duplicate `requestId` reused the exact same task ID.
  - **Mid-flight `SIGKILL` (`-9`):** Worker killed after committing step 2 of 3; `2/3` action traces persisted durably in SQLite WAL.
  - **Crash-safe resume & artifact:** Fresh worker inspected committed traces, skipped steps 1–2 with zero duplicates, executed step 3, saved `summary.md` artifact, and completed the task in **`352.7 ms`** (`3/3` unique traces, exact artifact byte parity).
  - **Cancellation propagation:** Canceled task (`status: "canceled"`) detected before routing/execution; worker halted cleanly with `0` steps executed (**`195.0 ms`**).

### Spike `T13` — Squint CLJS + `@earendil-works/pi-durable` (`node:sqlite`)
- **Status:** **PASSED** (`spikes/t13_cljs_pi_durable_spike/`, compiling `cljs/kipina_pi_durable.cljs` via `squint-cljs` `0.16.x` against `@earendil-works/pi-durable` `1.5.1` on Node 22 `node:sqlite`).
- **Empirical measurements:**
  - **Boot latency:** **`20.5–36.0 ms`** (`openNodeSqliteStorage` + `Harness.open`).
  - **Memory footprint:** **RSS `44.9–45.7 MB`** (10× smaller than XTDB v2; pairs cleanly with `21 MB` Oxigraph sidecar for ~67 MB total).
  - **Atomic phase commit + `SIGKILL`:** Phase transition (`execute -> artifact`) + `kipina.durable.audit.v1` entry committed atomically inside one `runtime.commit` SQLite transaction before `SIGKILL`.
  - **Automatic crash-safe resume:** Fresh Node process opened the same SQLite store, resumed directly at `phase=artifact` (zero duplicate phases), and completed in **`266.9 ms`** (including Node cold start).
  - **Read-only audit replay:** `Harness.open(..., {:readOnly true})` replayed exact `[plan -> execute -> artifact]` (`3` atomic entries, `120.0 KB` SQLite file).
- **Takeaway:** Squint CLJS + `@earendil-works/pi-durable` is a **proven, ultra-lightweight (`45 MB` RSS, `~30 ms` boot)** foundation for Bounded Context #4 (and optionally a full Löyly-aligned CLJS Modular Monolith paired with Oxigraph for Context #5), while keeping pure domain logic in `.cljc`.







