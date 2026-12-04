# Problem Statements and Open Tensions (Discovery)

Grounded in [`raw/README.md`](../../raw/README.md) (`raw/ux-goldens/*.png` and the
pinned v1 evidence archive). This page clusters recurring pains, drafts problem
statements, and exposes contradictions that must be resolved before cutting the
next implementation slice.

## Clustered Recurring Pains & Problem Statements

1. **Silent state drift across surfaces (Conversation, Voice, Tasks, Knowledge):**
   - *Source:* `raw/ux-goldens/awp-v2-workspace-conversation-desktop.png`, `awp-v2-client-desktop.png`, `awp-v2-workspace-tasks-desktop.png`.
   - *Problem statement:* When spoken turns, typed turns, background tasks, and extracted notes maintain separate copies of state, an owner loses continuity across views or sees stale/conflicting status after a reload or restart.
2. **Accidental capture & unverified memory pollution:**
   - *Source:* `raw/ux-goldens/awp-v2-client-desktop.png`, `awp-v2-journal-review-desktop.png`, `awp-v2-knowledge-desktop.png`.
   - *Problem statement:* Auto-starting the microphone or auto-committing AI-extracted notes erodes owner trust; both voice capture and personal memory promotion require explicit owner consent.
3. **Unrecoverable or duplicated work after abrupt restart:**
   - *Source:* `raw/ux-goldens/awp-v2-workspace-tasks-desktop.png`, `awp-v2-workspace-conversation-desktop.png`, pinned v1 task & compaction evidence.
   - *Problem statement:* Retrying a task, typed turn, or context compaction after a transient failure or restart must never duplicate side effects or silently corrupt session history.
4. **Opaque audio failures & unbounded local recordings:**
   - *Source:* `raw/ux-goldens/awp-v2-diagnostics-desktop.png`.
   - *Problem statement:* Without truthful dropped-chunk reporting and bounded retention, microphone issues are hard to diagnose while local diagnostic recordings grow without bound.

## Exposed Contradictions & Resolved Decisions (`Q1`–`Q5`)

| ID | Contradiction / Tension | Sources | Decision (Resolved) |
|---|---|---|---|
| **Q1** | **Barge-in semantics:** Slice 02 stopped the voice session on barge-in vs. live voice UX keeping the session listening. | `docs/plan/02-live-voice-turn/spec.feature` vs `raw/ux-goldens/awp-v2-client-desktop.png` | **Resolved:** Barge-in interrupts speech playback and keeps the voice session `:listening`; only explicit `Stop` closes the session (`VoiceSessionStopped`). Update Slice 02 before next cycle. |
| **Q2** | **Unified workspace vs. split surfaces:** Reference screenshots spanned three separate frontends. | `raw/ux-goldens/awp-v2-*.png` | **Resolved:** Single unified owner client for all 6 surfaces (native views + lightweight canvas for visual presentations). |
| **Q3** | **Local audio privacy wording:** `"Audio stays on this machine"` vs. remote private-network access from phone/laptop. | `raw/ux-goldens/awp-v2-client-desktop.png` | **Resolved:** Privacy boundary & copy state `"Audio stays on your private host"` (zero third-party cloud egress over the owner's private network). |
| **Q4** | **Knowledge store scope:** Reference canvas cited an external graph engine vs. lean single-owner `<1 MB` ceiling. | `raw/ux-goldens/awp-v2-journal-review-desktop.png` | **Resolved:** Self-contained server-authoritative full-text + topic-edge knowledge store; retire external graph engine dependency. |
| **Q5** | **Crash-recovery depth in v1:** Multi-state `uncertain`/`held` recovery vs. simple idempotent retries. | `raw/ux-goldens/awp-v2-workspace-conversation-desktop.png` | **Resolved:** Include full `uncertain`/`held` crash recovery for in-flight typed turns and context compaction in v1 specs. |
