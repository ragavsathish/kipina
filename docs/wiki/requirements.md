# User Requirements & System Requirements (Discovery)

This page captures Kipinä's traditional **User Needs** (`UR-*`, user story format)
and **System Requirements** (`SR-*`, acceptance criteria) in stack-free language,
grounded in [`raw/README.md`](../../raw/README.md) and correlated 1-to-1 with
the Event Model in `specs/discovery-requirements.feature`, `specs/discovery-nfr.feature`,
and `specs/kipina-event-model.allium`.

## User Requirements (`UR-01` – `UR-06`)

- **UR-01 (Workspace Conversation):** As an authenticated owner, I want to start,
  resume, and converse in durable sessions with visible tool activity and safe
  context compaction, so that I never lose context or corrupt in-flight work.
- **UR-02 (Live Voice Canvas):** As an authenticated owner, I want to explicitly
  start a voice session, mute or barge-in mid-reply, and see live visual
  presentations alongside spoken answers, so that I can collaborate naturally
  without unexpected microphone capture.
- **UR-03 (Workspace Task Board):** As an authenticated owner, I want to delegate
  background tasks safely with retries, follow or listen to progress, attach one
  task to my active conversation, cancel active work, and retrieve outputs
  privately, so that long-running work is reliable and controllable.
- **UR-04 (Inline Journal Review):** As an authenticated owner, I want candidate
  knowledge extracted from conversations to stay in a review queue where I can
  inspect and correct the quoted transcript evidence before approving or
  rejecting it, so that unverified guesses never pollute my personal memory.
- **UR-05 (Personal Knowledge Base):** As an authenticated owner, I want to
  search and explore my confirmed knowledge notes by keyword and topic with
  links back to their source conversations, so that my verified decisions stay
  privately recallable.
- **UR-06 (Audio Diagnostics):** As an authenticated owner, I want to choose my
  input audio filter and review recent local voice-session diagnostics with
  truthful dropped-chunk reporting, so that I can troubleshoot microphone
  quality without unbounded storage growth.

## System Requirements / Acceptance Criteria (`SR-*`)

- **SR-01.1 (UR-01):** Only an authenticated owner may start a new conversation
  or resume an existing conversation belonging to that owner; all other owners
  are isolated.
- **SR-01.2 (UR-01):** Nonempty typed turns and inline tool activity are recorded
  in causal order for the owning conversation; in-flight turns can be aborted,
  and cross-owner submissions are refused.
- **SR-01.3 (UR-01):** Context compaction is idempotent by command identity; if
  interrupted by restart, the session enters a held state for inspection rather
  than silently re-compacting.
- **SR-02.1 (UR-02):** A voice session starts only on explicit owner action for
  an owned conversation, and microphone mute can be toggled without ending the
  session.
- **SR-02.2 (UR-02):** Spoken turns append to the same durable conversation
  history, optional visual presentations render on the live canvas, barge-in
  cancels active speech back to listening, and stopped sessions refuse further
  spoken turns.
- **SR-03.1 (UR-03):** Task admission is idempotent per owner and request
  identity: canonical retries return the same task, and conflicting payloads are
  refused without creating duplicates.
- **SR-03.2 (UR-03):** At most one task attaches to the active conversation
  route (detachable at any time); tasks record ordered progress, support spoken
  narration over progress ranges, expose private output artifacts on completion,
  and refuse cancellation once terminal.
- **SR-04.1 (UR-04):** Newly captured or extracted knowledge notes start in a
  proposed state; while proposed, the owner may correct quoted transcript
  evidence, while other owners are blocked.
- **SR-05.1 (UR-05):** Explicit owner approval promotes a proposed note into
  confirmed personal search and the knowledge map; rejected notes stay excluded,
  and already-reviewed notes refuse re-review.
- **SR-06.1 (UR-06):** Owners may select a preferred input filter; stopping a
  voice session automatically records a private diagnostic summary with truthful
  dropped-chunk counts and evicts the oldest session when a 6th completes.
