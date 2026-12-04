# User Requirements & System Requirements (Synthesized Discovery)

This page synthesizes all four owner discovery interviews ([`why-kipina.md`](why-kipina.md)),
the resolved tensions ([`problem-statements-and-tensions.md`](problem-statements-and-tensions.md)),
the clean-room event storming findings, and the eleven golden visual references
([`raw/README.md`](../../raw/README.md)) into stack-free **User Requirements**
(`UR-01`–`UR-09`, user story format) and **System Requirements** (`SR-*`, EARS
acceptance criteria). Every requirement correlates 1-to-1 with executable
Gherkin scenarios in `specs/discovery-requirements.feature` and invariants in
`specs/kipina-event-model.allium`.

---

## User Requirements (`UR-01` – `UR-09`)

- **UR-01 (Crash-Safe Conversation Companion):** As an authenticated owner, I want
  to start, resume, and converse in durable sessions with visible tool activity,
  explicit crash-recovery gating for uncertain turns, and safe context
  compaction with a clear hold-exit path, so that I never lose context or
  silently corrupt in-flight work.
- **UR-02 (Calm Voice & Explicit Consent):** As an authenticated owner, I want a
  minimal, uncluttered entry screen where I explicitly start a voice session,
  mute or barge-in mid-reply back to listening, and explicitly stop when done,
  so that I can think out loud without typing or unexpected microphone capture.
- **UR-03 (Multi-Modality Understanding & Collaborative Canvas):** As an
  authenticated owner overwhelmed by daily reading, I want my companion to
  transform dense text, code changes, or ideas into whichever modality helps me
  understand right now — flow diagrams, interactive teacher slides, an editable
  collaborative canvas I can directly touch and modify, or creative sensory
  transforms (such as audio/music) — so that I beat fatigue and reach informed
  decisions.
- **UR-04 (Idempotent Delegation & Agent Action Visibility):** As an
  authenticated owner, I want to delegate background tasks safely with
  idempotent retries, attach at most one task to my active conversation route,
  follow or listen to progress, cancel active work, retrieve private outputs,
  and inspect visual traces of what my companion actually did on my behalf, so
  that I maintain confidence and control.
- **UR-05 (Human-in-the-Loop Journal Review):** As an authenticated owner, I
  want candidate knowledge extracted from conversations to stay in a proposed
  review queue where I can inspect and correct the quoted transcript evidence
  before approving or rejecting it, so that unverified guesses never pollute my
  personal memory.
- **UR-06 (Bi-Temporal Digital Twin & Catch-Up Briefings):** As an authenticated
  owner returning after days away, I want my confirmed knowledge to preserve how
  decisions evolved over time (superseding old facts without erasing history)
  and generate time-bounded "catch me up" briefings across recent sessions,
  tasks, and decisions, so that I can re-onboard into my own work in seconds.
- **UR-07 (Human Attribution & Learning Lineage):** As an authenticated owner
  who learns from conference talks and real people, I want every note or
  decision to optionally credit the **person** (name and recognizable face),
  the **talk or source**, and a **clickable external link** connected to my own
  conversations and spikes, so that knowledge keeps real human connection.
- **UR-08 (Private Personal Knowledge Search & Topic Map):** As an authenticated
  owner, I want to search and explore my confirmed knowledge notes by keyword,
  topic tag, person, or time window with links back to source conversations, so
  that my verified decisions stay privately recallable.
- **UR-09 (Supporting — Private Audio Diagnostics & Bounded Retention):** As an
  authenticated owner, I want to select my preferred server-side input filter
  and inspect recent private voice-session diagnostics with truthful
  dropped-chunk reporting and a bounded 5-session ring buffer, so that I can
  tune microphone quality without unbounded storage growth.

---

## System Requirements / EARS Acceptance Criteria (`SR-*`)

- **SR-01.1 (UR-01):** Only an authenticated owner may start or resume their own
  conversations; all other callers are refused without leaking existence.
- **SR-01.2 (UR-01):** Nonempty typed turns and inline tool activity are
  recorded in causal order; cross-owner turns are refused; if a turn is marked
  uncertain after restart, new distinct typed or spoken turns are refused until
  the owner explicitly retries or aborts the uncertain turn.
- **SR-01.3 (UR-01):** Context compaction is idempotent by command identity; if
  interrupted by restart, the session enters a held state until the owner
  explicitly acknowledges and clears the hold.
- **SR-02.1 (UR-02):** A voice session starts only on explicit owner action for
  an owned conversation, supports mute toggle without closing, keeps listening
  on barge-in interruption, and refuses spoken turns after explicit stop.
- **SR-03.1 (UR-03):** The system shall render replies in the requested
  understanding modality (diagram, interactive slides, editable canvas, or
  creative transform) on the live canvas without mutating conversation history,
  and record collaborative owner canvas edits as explicit follow-up context.
- **SR-04.1 (UR-04):** Task admission is idempotent per owner and request
  identity (including deterministic keys for agent-delegated tasks); attaching a
  second task atomically replaces the prior active route; terminal tasks refuse
  cancellation; and agent action traces (e.g. browser steps) are recorded and
  privately inspectable by the owner.
- **SR-05.1 (UR-05):** Captured notes start in a proposed state; evidence quote
  spans may be corrected only while proposed; approval or rejection is one-way
  and refuses re-review or cross-owner access.
- **SR-06.1 (UR-06):** Superseding a confirmed note marks the prior note
  superseded with an end timestamp while preserving full history; requesting a
  catch-up briefing over a time window produces a private summary of recent
  sessions, tasks, and confirmed decisions without mutating memory.
- **SR-07.1 (UR-07):** An owner may register attributed people (name, optional
  face/portrait reference) and external learning sources (title, conference,
  URL) and link them to any owned note or decision, refusing cross-owner links.
- **SR-08.1 (UR-08):** Default personal search and the topic map return only
  active confirmed notes owned by the authenticated caller (excluding proposed,
  rejected, and other owners' notes).
- **SR-09.1 (UR-09):** Stopping a voice session automatically records a private
  audio diagnostic summary with truthful dropped-chunk counts and evicts the
  oldest diagnostic when a 6th session completes for that owner.
