# Session Synthesis — Distilled Domain Findings (2026-12)

> **Scope note:** This page distills only the **stack-free domain and product
> behavior findings** surfaced by the December 2026 qualitative coding synthesis
> (`Y = 1` owner voice corroborated against 20 empirical verification cycles).
> For the full dual-coder reliability tables, runtime architecture history, and
> cycle-by-cycle engineering record, see
> [`docs/research/2026-12-session-synthesis.md`](../research/2026-12-session-synthesis.md).

## 1. Scope Discipline: Adopt Commodity Chat, Build Differentiators

Rather than maintaining yet another custom multi-user chat interface, Kipinä
separates commodity messaging from its core owner differentiators:

- **External team chat for the owner:** Day-to-day typed chat threads live in a
  dedicated self-hosted team chat surface bridged into Kipinä's workspace so
  messages and tasks stay synchronized without duplicating chat chrome.
- **Personal messaging for sharing:** External sharing with other people flows
  through a personal messaging bridge rather than turning Kipinä into a
  multi-tenant social app.
- **Bespoke focus where understanding happens:** Kipinä invests its custom
  experience exclusively in:
  1. **Calm, explicit live voice** (starting only on explicit owner intent,
     interrupting playback cleanly on barge-in while remaining listening).
  2. **Bi-temporal digital twin & human attribution** (tracking how ideas and
     decisions evolve over time, credited to the real people and talks that
     inspired them, with complete structured-data vocabularies).
  3. **Repo-agnostic raw capture** (ingesting the owner's raw notes, interviews,
     and evidence regardless of which repository or project they belong to).

## 2. Durable Task Cancellation & Concurrency Invariants

Repeated adversarial verification across Sessions & Tasks (`slice 01`) and Live
Voice (`slice 02`) sharpened four non-negotiable domain guarantees:

1. **True cancellation of durable work:** Cancelling an active or just-admitted
   durable task must genuinely stop underlying work — never merely flip a status
   label while background execution continues.
2. **Zero orphaned work under concurrent requests:** Rapid or simultaneous
   cancel requests arriving during task startup must leave zero orphaned worker
   processes behind.
3. **Truthful conflict on terminal state:** Attempting to cancel an already
   completed or already cancelled task must return an explicit conflict response
   with an actionable message, never an unhandled internal error.
4. **No silent placeholder controls:** Every owner-facing interactive control
   (including live voice deck controls and barge-in actions) must perform real
   state transitions end-to-end; stubbed controls or empty action payloads are
   defects.

## 3. Owner Governance & Evidence Discipline

- **Explicit owner consent at every boundary:** Microphone activation, personal
  knowledge promotion from raw transcripts, and acceptance of a newly verified
  release increment all require explicit owner action.
- **Evidence beats headline counts:** A clean checklist pass is necessary but
  not sufficient — independent inspection of anomalies, refusal messages, and
  structured exports remains part of deciding whether an increment is truly
  usable.
- **Epistemic transparency (`Audience of One`):** Because this synthesis draws
  from a single human owner (`Y = 1`), owner preferences are recorded as
  deliberate product direction (`record only`) rather than misrepresented as
  multi-user consensus.

## 4. Open Domain Horizon

- **Completed through Slice `04`:** Authenticated private workspace (`slice 01`),
  explicit live voice & barge-in (`slice 02`), owner-reviewed personal knowledge
  capture (`slice 03`), and bi-temporal digital twin, attribution, repo-agnostic
  raw pull, and team-chat bridging (`slice 04`).
- **Remaining:** Final multimodal understanding canvas (`slice 05`, 5 items)
  plus ensuring every exported attribution person node declares its canonical
  name mapping in its structured-data context.
