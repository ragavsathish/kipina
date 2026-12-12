# Qualitative Coding Synthesis — Kipinä (`2026-12-kipina`)

> **Methodological grounding:** Built using the QualCoder v2 qualitative coding
> methodology (Saldaña 2021 Two-Cycle Coding, Braun & Clarke 2022 Thematic
> Analysis, Lincoln & Guba 1985 Trustworthiness) and executed end-to-end with
> `agree.py`, `evidence.py`, and `export_qdpx.py` across **two independent model
> families**: **Coder A (`Gemini Flash`)** and **Coder B (`GPT-6 Luna`)**.
>
> For the stack-free product & domain distillation inside the fenced domain
> wiki, see [`docs/wiki/session-synthesis.md`](../wiki/session-synthesis.md).

---

## 1. Study Protocol & Reflexive Positionality (Local Practice Rules 1–6)

- **Corpus (`excerpts.jsonl`):** **59 verbatim excerpts** — **33 human operator turns** (`author: P01`, `written_by: human`) and **26 system/git/surprises/audit/blind-review records** (`author: SYS-KIPINA`, `written_by: agent`).
- **Rule 1 (Count people, not excerpts):** `Y = 1` human participant (`P01`, the operator and product owner). Thirty-three operator prompts represent **1 human voice**, never 33 independent users.
- **Rule 2 (Count agreement, not suggestions):** Consensus counts require **both** `Gemini Flash` and `GPT-6 Luna` to assign the code independently; either-coder counts appear in `[brackets]` only.
- **Rule 3 (The author is not evidence for their own proposal):** `P01` is named as `author` in `claims.json`, so `P01`'s prompts are excluded from claim-support counts; claims `K1`–`K6` rest strictly on **independent system/grader/blind-reviewer/auditor empirical records** (`record only`).
- **Rule 4 (Keep agent text apart):** Human turns (`K-H01`–`K-H33`) and agent/system verification records (`K-A01`–`K-A26`) are strictly separated in `excerpts.jsonl` and `evidence.md`.
- **Rule 5 (Hand-check before trusting):** Manual inspection caught a genuine **sampling boundary artifact**: `K2` (Mattermost/WhatsApp chat retirement) showed `0` agent-record excerpts in `evidence.md` because our `git log -n 28` + `[:20]` commit slice cut off right before commits `37b36aa` (ADR-011 Mattermost alignment), `ed3fab6` (T15 WhatsApp bridge), and `9638941` (Cycle `07` `33/33` Mattermost bridge). We report `evidence.py`'s exact count (`0` in sampled corpus) while noting the out-of-window git evidence transparently.
- **Rule 6 (Quote verbatim):** All human quotes below are copied verbatim from session turns without rewording.

---

## 2. Inter-Coder Reliability (`agree.py`: Gemini Flash vs GPT-6 Luna)

- **Excerpts coded by both:** `59 / 59`
- **Identical code sets (after canonical sorting):** **`38 / 59` (`64%`)**; **21 true disagreements** preserved in `disagreements.jsonl`.
- **15 of 15 codes (100%) achieved Substantial to Near-Perfect agreement (`κ = 0.65–1.00`).**

| Code | Label | Gemini | GPT-6 Luna | % Agree | Cohen's κ | Krippendorff's α | Landis & Koch Band |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `H1` | `SPEC-TIGHTEN-LOOP` | 10 | 11 | 92% | **0.71** | 0.71 | substantial |
| `H2` | `BUY-NOT-BUILD-CHAT` | 4 | 5 | 98% | **0.88** | 0.88 | near-perfect |
| `H3` | `JVM-CLJ-REBIRTH` | 10 | 15 | 92% | **0.75** | 0.75 | substantial |
| `H4` | `FOUR-STAGE-RIGOR` | 14 | 13 | 98% | **0.95** | 0.95 | near-perfect |
| `H5` | `REPO-AGNOSTIC-RAW` | 1 | 1 | 100% | **1.00** | 1.00 | near-perfect |
| `H6` | `SIMULATORS-WORLD` | 5 | 4 | 98% | **0.88** | 0.88 | near-perfect |
| `C1` | `OPERATOR-ACCEPTANCE` | 10 | 14 | 93% | **0.79** | 0.79 | substantial |
| `C2` | `CONCURRENCY-DURABILITY` | 9 | 8 | 98% | **0.93** | 0.93 | near-perfect |
| `C3` | `VOICE-LOCAL-UX` | 8 | 7 | 98% | **0.92** | 0.92 | near-perfect |
| `C4` | `DIGITAL-TWIN-SLICES` | 7 | 8 | 98% | **0.92** | 0.92 | near-perfect |
| `V1` | `STRICTNESS-VS-MOMENTUM` | 3 | 3 | 100% | **1.00** | 1.00 | near-perfect |
| `E+` | `POSITIVE` | 13 | 9 | 93% | **0.78** | 0.78 | substantial |
| `E-` | `FRICTION` | 7 | 9 | 97% | **0.86** | 0.86 | near-perfect |
| `E~` | `MIXED` | 4 | 2 | 97% | **0.65** | 0.65 | substantial |
| `NONE` | `NONE` | 12 | 12 | 97% | **0.90** | 0.90 | near-perfect |

---

## 3. Claims & Themes Evidence Table (`evidence.py`)

### Claims (`P01` excluded as author per Rule 3)

| Claim | Other People (`Y=1`) | Author (`P01`) | Agent Record (Consensus) | Check by Hand | Verdict (`evidence.py`) |
| :--- | :---: | :---: | :---: | :--- | :--- |
| **K1** Tightening specs & probes after surprises drives convergence across cycles | `0 of 1 [0]` | yes | **`10`** | `K-H06, K-H10, K-H27` | **`record only`** |
| **K2** Retiring custom chat UI for Mattermost + WhatsApp keeps focus on Voice/Twin | `0 of 1 [0]` | yes | `0` *(sampling cutoff; see Rule 5 note)* | `K-H13, K-H15, K-H20` | `no evidence` *(in sampled slice; git `37b36aa`, `ed3fab6`, `9638941` outside slice)* |
| **K3** Rebuilding Kipinä Core on JVM Clojure 1.12 + CodeScene 10 yields clean vertical slices | `0 of 1 [0]` | yes | **`14`** | `K-H26` | **`record only`** |
| **K4** Four-stage verification (Builder + Grader + Blind + Auditor) catches hidden defects | `0 of 1 [0]` | yes | **`12`** | `K-H30` | **`record only`** |
| **K5** Repo-agnostic raw discovery capture backed by deterministic offline simulators | `0 of 1 [0]` | yes | **`1`** | `K-H04, K-H07, K-H09` | **`record only`** |
| **K6** Explicit operator gatekeeping balances strictness against momentum | `0 of 1 [0]` | yes | **`3`** | `K-H24, K-H29, K-H32` | **`record only`** |

### Second-Cycle Themes (`P01` counts as 1 human voice + separate system record)

| Theme (Second-Cycle Pattern Code) | People | Author | Agent Record | Sample Excerpts |
| :--- | :---: | :---: | :---: | :--- |
| **T1 — Iterative Spec-Tightening & Four-Stage Adversarial Verification** (`H1, H4, C2`) | `1 of 1 [1]` (`P01`) | yes | **`18`** | `K-H06, K-H10, K-H27, K-H30` |
| **T2 — Scope Discipline: Buy Chat, Build Local Voice & Digital Twin** (`H2, C3, C4`) | `1 of 1 [1]` (`P01`) | yes | **`14`** | `K-H13, K-H15, K-H20` |
| **T3 — JVM Clojure 1.12 Rebirth & Offline Simulators World** (`H3, H5, H6`) | `1 of 1 [1]` (`P01`) | yes | **`10`** | `K-H04, K-H07, K-H26` |
| **T4 — Human-in-the-Loop Governance: Strictness vs Shipping Momentum** (`C1, V1`) | `1 of 1 [1]` (`P01`) | yes | **`3`** | `K-H28, K-H29, K-H30` |

---

## 4. Longitudinal Cycle Trajectory (`Cycles 01–20` + `sim-01..03`)

```mermaid
flowchart LR
  S0["Early JS/Squint<br/>Cycles 01–07<br/>(33/33, ADR-011 Mattermost)<br/>+ sim-01..03 (6/6)"] --> S1["JVM Clojure Rebirth<br/>Slice 01: Cycles 08–13<br/>9/11 → 10/12 → 11/12<br/>PROMOTED (Cycle 13)"]
  S1 --> S2["Slice 02 Live Voice<br/>Issue #1: Cycles 14–18<br/>20/20 → 19/20 → 20/20<br/>PROMOTED (Cycle 16, #1 closed)"]
  S2 --> S3["Slice 03 Knowledge<br/>Cycle 19: 24/24 PASS<br/>4/4 Blind · ACCEPTABLE<br/>PROMOTED (13/13 CS-10)"]
  S3 --> S4["Slice 04 Digital Twin<br/>Cycle 20: 32/32 PASS<br/>6/6 Blind · 18/18 CS-10<br/>Awaiting Acceptance"]
```

| Era | Cycles | Scope | Score Trajectory | Promoted | Code Health | GHCR OCI 1.1 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Discovery & Squint/CLJS** | `01`–`07`, `sim-01..03` | Slices `01–05`, Mattermost, Simulators | `14/14` → `33/33`, `sim 6/6` | `03, 04, 05, 06, sim-01, sim-03` | `mattermost.cljs` `10.00` | `cycle-03..07` pushed |
| **Slice 01 JVM Clojure 1.12** | `08`–`13` | `01-owner-session-task-core` (12 items) | `9/11` → `10/11` → `10/12` → `11/12` | **Cycle `13`** (`e31eea4`, waiver `01-012`) | `8/8` `.clj` at `10.00` | `cycle-13` pushed |
| **Slice 02 Live Pipecat Voice** | `14`–`18` | Slices `01+02` (20 items, Issue `#1`) | `20/20` → `19/20` → **`20/20`** → `19/20` → `18/20` | **Cycle `16`** (`8a754d6`, **Issue `#1` closed**) | `11/11` `.clj` at `10.00` | `cycle-14, 16` pushed |
| **Slice 03 Knowledge Capture** | `19` | Slices `01–03` (24 items) + `02-008` polish | **`24/24` PASS**, `4/4 USABLE`, **`ACCEPTABLE`** | **Cycle `19`** (`0cb9dd2`) | `13/13` `.clj` at `10.00` | `cycle-19` (`latest`) pushed |
| **Slice 04 Digital Twin & Bridge** | `20` | Slices `01–04` (32 items) | **`32/32` PASS**, `6/6 USABLE` | *Pending acceptance* | `18/18` `.clj` at `10.00` | `cycle-20` pushed |

---

## 5. Second-Cycle Pattern, Axial & Versus Analysis

### T1 — Iterative Spec-Tightening & Four-Stage Adversarial Verification (Strongest Empirical Cluster: `H4 κ = 0.95`, `C2 κ = 0.93`)

The decisive inflection point in the Kipinä session came when the operator stopped accepting headline scores at face value:

- **Operator (`K-H30`):** `"Was the evidence read and graded"`
- **What happened immediately after `K-H30`:** Reading Cycle `14`'s `surprises.md` exposed three hidden flaws beneath a `20/20` pass (`01-012` pre-spawn cancel race, `01-011` empty `KIPINA_ACP_CMD=""`, `02-006` `offer_token` on `GET`). Adding a **Fresh Blind Refusal Reviewer** + **Independent Evidence Auditor** turned every subsequent cycle (`15`–`20`) into a four-stage gauntlet that caught:
  - Cycle `15` (`19/20`, `K-A12`/`K-A22`): concurrent `Promise.all` pre-spawn cancel leaking 2 orphan `acp-sim.mjs` processes.
  - Cycle `16` (`20/20`, `K-A23`): `--color-primary` undefined in `/voice` `:root` + stray trailing `"` on `GET /`.
  - Cycle `17` (`19/20`, `K-A07`): stubbed `deck-widget.js` missing explicit-click WebRTC wiring.
  - Cycle `18` (`18/20`): empty `POST /api/barge-in` body dropping `voiceSessionId` on `pipecat-sim.mjs`.
  - Cycle `19` (`24/24`, `K-A24`): **first `ACCEPTABLE` independent evidence audit** (`0` blocking gaps, `4/4 USABLE`).
  - Cycle `20` (`32/32`, `K-A25`): 1-line JSON-LD `@context` omission (`"name": "schema:name"`).

### T2 — Scope Discipline: Buy Chat, Build Differentiators (`H2 κ = 0.88`, `C3 κ = 0.92`, `C4 κ = 0.92`)

Early packaging questions (`"Flutter"`, `"Hows it packaged"`) pivoted sharply into radical scope pruning:

- **Operator (`K-H13`, `K-H15`, `K-H20`):** `"I don’t want to build yet another chat ux. like our simplified voice ux - for chat can we do a deep reserach for open source slack equivalent that has first class integration"` → `"Mattermost"` → `"mattermost is for me, wjatsapp is how i share"`
- **Outcome:** Retired the custom Flutter/ClojureDart chat UI ([`ADR-011`](../architecture/decisions.md)), adopted Mattermost Team Edition (`--profile chat` + `mattermost-sim.mjs` verified in `04-008`), captured personal WhatsApp share/listen architecture (`T15`), and focused Kipinä's bespoke UX strictly on **Local Pipecat WebRTC Voice (`Ask the Deck`)**, **Bi-Temporal Digital Twin + W3C Attribution**, and **Repo-Agnostic Raw Capture** (`"I want to ingest my raw via kipina , doesn't matter what repo"`, `bin/kipina-pull-raw` verified in `04-007`).

### T3 — JVM Clojure 1.12 Rebirth & Offline Simulators World (`H3 κ = 0.75`, `H6 κ = 0.88`)

- **Operator (`K-H07`, `K-H08`, `K-H26`, `K-H27`):** `"I meant to spec the world and cycle"`, `"Use realistic mock where possible"`, `"Are wht not use clj stack"`, and `"Yes and also cancel that actual cancels the durable task completely"`.
- **Outcome:** Deterministic offline simulators (`acp-sim.mjs`, `pipecat-sim.mjs`, `mattermost-sim.mjs`, `tailscale-sim.mjs`, `llm-sim.mjs`) enabled 100% `--network none` black-box grading, while pivoting Kipinä Core from Squint/JS to **JVM Clojure 1.12** ([`ADR-012`](../architecture/decisions.md)) scaled cleanly from `6` `.clj` files (Cycle `08`) to **`18 / 18` `.clj` files at CodeScene `10.00`** (Cycle `20`) running under `--read-only --tmpfs /tmp:rw,exec`.

### T4 — Versus (`V1 κ = 1.00`): Strictness vs Shipping Momentum

Two paired quotes capture the defining human-in-the-loop tension of the entire session:

- **Velocity pull (`K-H28`):** `"I think we are too strict let’s promote"` (waiving Cycle `13`'s `500` vs `409` on completed-task cancel to unblock Slice `02`, then fixing it cleanly in Cycle `14`).
- **Rigor pull (`K-H30`):** `"Was the evidence read and graded"` (refusing to rubber-stamp Cycle `14`'s `20/20` without reading `surprises.md`, directly triggering the concurrent cancel race discovery in Cycle `15`).
- **Structural lesson from Cycles `16`–`19`:** Rebuilding Slice `02` from scratch on top of Cycle `13` in Cycles `17`–`18` caused fresh regressions (`19/20`, `18/20`), whereas **promoting verified `20/20` Cycle `16` first** and building incrementally on top of it immediately yielded **one-shot `24/24 ACCEPTABLE` (Cycle `19`)** and **one-shot `32/32` (Cycle `20`)**.

---

## 6. Trustworthiness, Emergent Codes & Next Horizon

- **In Vivo Emergent Codes (agreed by both coders on `K-H18`, `K-H25`):** `Spec and harness cleanup` (`"Also clean up spec and Hrness"`) and `Clean whole-slice implementation` (`"Let’s do clean whole slice"`) — both worth promoting into v2 of the codebook.
- **Remaining Kipinä Work (5 items left to 100%):**
  1. Explicit operator acceptance of **Cycle `20`** (`Slices 01–04`, `32/32 PASS`, `6/6 USABLE`, `18/18` CodeScene `10.00`).
  2. **Final Slice `05` (`05-multimodal-canvas`, `5` items → `37 / 37`)** + the 1-line JSON-LD `@context` `"name": "schema:name"` fix from Cycle `20`'s [`harness/cycles/20/evidence-audit.md`](../../harness/cycles/20/evidence-audit.md).
- **REFI-QDA Archive (Git LFS under `raw/qda/`):** [`2026-12-kipina.qdpx`](../../raw/qda/2026-12-kipina.qdpx) · [`2026-12-kipina.qdc`](../../raw/qda/2026-12-kipina.qdc) · [`SHA256SUMS`](../../raw/qda/SHA256SUMS)
