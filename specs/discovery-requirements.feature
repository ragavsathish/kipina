@discovery @event-model
Feature: Kipinä Synthesized Discovery Requirements (UR-01 to UR-09)
  Correlates all 4 Owner Discovery Interviews (raw/interviews/), 11 awp-v2 golden
  screenshots (raw/ux-goldens/), resolved tensions (Q1-Q5), and clean-room Event
  Storming findings into EARS System Requirements (Rule: SR-*) and 25 executable
  Given-When-Then Event Model scenarios executed directly by kipina.decider.

  # ============================================================================
  # UR-01: Crash-Safe Conversation Companion
  # ============================================================================

  @UR-01 @SR-01.1
  Rule: SR-01.1 — When an unauthenticated caller sends StartConversation, the system shall refuse with Unauthenticated
    @gwt @01-001-unauth
    Scenario: Unauthenticated StartConversation is refused
      Given no prior events
      When command StartConversation by "<none>" with title "Sneak"
      Then refused with Unauthenticated

  @UR-01 @SR-01.2
  Rule: SR-01.2 — When a turn is submitted on an owned conversation, the system shall record it unless an uncertain turn blocks new distinct messages until retried or aborted
    @gwt @01-003-start-and-turn
    Scenario: Owner submits a text turn on their own conversation
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Release prep"
      When command SubmitTurn by "alice" on conversation="conv-1" message="Summarize today's open tasks"
      Then event TurnRecorded conversation="conv-1" owner="alice" modality="text" message="Summarize today's open tasks"

    @gwt @01-002-cross-owner-turn
    Scenario: Cross-owner turn submission is refused
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Private"
      When command SubmitTurn by "bob" on conversation="conv-1" message="Intrusion"
      Then refused with UnknownConversation

    @gwt @04-uncertain-turn-blocks-new-message
    Scenario: Uncertain turn blocks a new distinct message until retried or aborted
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Recovery"
      And event TurnMarkedUncertain conversation="conv-1" owner="alice" turnId="t-1"
      When command SubmitTurn by "alice" on conversation="conv-1" message="Different message"
      Then refused with PendingTurnUnresolved

    @gwt @04-uncertain-turn-abort-clears-gate
    Scenario: Aborting an uncertain turn clears the conversation recovery gate
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Recovery"
      And event TurnMarkedUncertain conversation="conv-1" owner="alice" turnId="t-1"
      When command AbortTurn by "alice" on conversation="conv-1" turnId="t-1"
      Then event TurnAborted conversation="conv-1" owner="alice" turnId="t-1"

  @UR-01 @SR-01.3
  Rule: SR-01.3 — If context compaction is interrupted by restart, then the system shall emit ContextCompactionHeld until the owner acknowledges and clears the hold
    @gwt @04-screen1-compaction-hold
    Scenario: Interrupted compaction places session in held state
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Deep dive"
      When command CompactContext by "alice" on conversation="conv-1" commandId="cmp-1" interrupted="true"
      Then event ContextCompactionHeld conversation="conv-1" owner="alice" commandId="cmp-1" reason="service-restarted"

    @gwt @04-screen1-compaction-hold-exit
    Scenario: Owner acknowledges held compaction to clear the hold
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Deep dive"
      And event ContextCompactionHeld conversation="conv-1" owner="alice" commandId="cmp-1" reason="service-restarted"
      When command AcknowledgeCompactionHold by "alice" on conversation="conv-1" commandId="cmp-1"
      Then event CompactionHoldCleared conversation="conv-1" owner="alice" commandId="cmp-1"

  # ============================================================================
  # UR-02: Calm Voice & Explicit Consent
  # ============================================================================

  @UR-02 @SR-02.1
  Rule: SR-02.1 — When the owner explicitly starts voice, the system shall listen, support barge-in back to listening, and refuse spoken turns after explicit stop
    @gwt @02-001-explicit-voice-start
    Scenario: Explicit voice session start enters listening state
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Standup"
      When command StartVoiceSession by "alice" on conversation="conv-1"
      Then event VoiceSessionStarted conversation="conv-1" owner="alice" state="listening"

    @gwt @02-003-spoken-turn
    Scenario: Spoken turn appends to the owning conversation
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Standup"
      And event VoiceSessionStarted voiceSession="vs-1" conversation="conv-1" owner="alice" state="listening"
      When command SubmitSpokenTurn by "alice" on voiceSession="vs-1" transcript="Draft release checklist"
      Then event SpokenTurnRecorded voiceSession="vs-1" conversation="conv-1" owner="alice" modality="voice" transcript="Draft release checklist"

    @gwt @04-screen2-barge-in-keeps-voice-open
    Scenario: Barge-in interrupts speech without closing the voice session
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Voice"
      And event VoiceSessionStarted voiceSession="vs-1" conversation="conv-1" owner="alice" state="listening"
      And event SpokenTurnRecorded voiceSession="vs-1" conversation="conv-1" owner="alice" modality="voice" transcript="Explain"
      When command InterruptVoice by "alice" on voiceSession="vs-1"
      Then event VoiceTurnInterrupted voiceSession="vs-1" owner="alice"

    @gwt @02-004-stopped-voice-refuses-turn
    Scenario: Stopped voice session refuses further spoken turns
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Standup"
      And event VoiceSessionStarted voiceSession="vs-1" conversation="conv-1" owner="alice" state="listening"
      And event VoiceSessionStopped voiceSession="vs-1" owner="alice" reason="owner-stop"
      When command SubmitSpokenTurn by "alice" on voiceSession="vs-1" transcript="Too late"
      Then refused with VoiceSessionStopped

  # ============================================================================
  # UR-03: Multi-Modality Understanding & Collaborative Canvas (Interview Part 1)
  # ============================================================================

  @UR-03 @SR-03.1
  Rule: SR-03.1 — When the owner requests a visual or creative transformation or edits a collaborative canvas, the system shall emit the presentation or edit event without mutating conversation history
    @gwt @05-modality-transform-slides
    Scenario: Owner transforms dense PR material into interactive teacher slides
      Given event ConversationStarted conversation="conv-1" owner="alice" title="PR Review"
      When command TransformModality by "alice" on conversation="conv-1" modality="slides" sourceRef="pr-42"
      Then event ModalityTransformed conversation="conv-1" owner="alice" modality="slides" sourceRef="pr-42"

    @gwt @05-collaborative-canvas-edit
    Scenario: Owner edits a collaborative Excalidraw canvas element with the companion
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Architecture"
      And event ModalityTransformed conversation="conv-1" owner="alice" modality="canvas" sourceRef="arch-v1"
      When command SubmitCanvasEdit by "alice" on conversation="conv-1" summary="Split voice transport from core decider"
      Then event CanvasEditRecorded conversation="conv-1" owner="alice" summary="Split voice transport from core decider"

  # ============================================================================
  # UR-04: Idempotent Durable Delegation & Agent Action Visibility
  # ============================================================================

  @UR-04 @SR-04.1
  Rule: SR-04.1 — When tasks are admitted, routed, canceled, or produce browser traces, the system shall enforce idempotency, atomic single-route replacement, terminal protection, and private action visibility
    @gwt @01-005-admit-task
    Scenario: New task request is admitted
      Given no prior events
      When command AdmitTask by "alice" requestId="req-1" workspace="main" instruction="Check release notes"
      Then event TaskAdmitted owner="alice" requestId="req-1" workspace="main" instruction="Check release notes"

    @gwt @01-006-idempotent-reuse
    Scenario: Canonical retry reuses existing task without duplication
      Given event TaskAdmitted task="task-1" owner="alice" requestId="req-1" workspace="main" instruction="Check release notes"
      When command AdmitTask by "alice" requestId="req-1" workspace=" main " instruction="  Check release notes  "
      Then event TaskReused task="task-1" owner="alice" requestId="req-1"

    @gwt @01-008-conflict-refusal
    Scenario: Conflicting payload on same requestId is refused
      Given event TaskAdmitted task="task-1" owner="alice" requestId="req-1" workspace="main" instruction="Check release notes"
      When command AdmitTask by "alice" requestId="req-1" workspace="main" instruction="Deploy to staging"
      Then event TaskConflictRefused owner="alice" requestId="req-1"

    @gwt @04-screen3-atomic-route-replace
    Scenario: Attaching a second task atomically replaces the prior active route
      Given event TaskAdmitted task="t1" owner="alice" requestId="r1" workspace="kipina" instruction="First"
      And event TaskAdmitted task="t2" owner="alice" requestId="r2" workspace="kipina" instruction="Second"
      And event TaskRoutingAttached task="t1" owner="alice"
      When command AttachTaskRouting by "alice" on task="t2"
      Then event TaskRoutingDetached task="t1" owner="alice"
      And event TaskRoutingAttached task="t2" owner="alice"

    @gwt @04-screen3-cancel-completed-task-refused
    Scenario: Completed task refuses cancellation
      Given event TaskAdmitted task="t1" owner="alice" requestId="r1" workspace="kipina" instruction="Verify"
      And event TaskCompleted task="t1" owner="alice"
      When command CancelTask by "alice" on task="t1"
      Then refused with TaskAlreadyTerminal

    @gwt @05-agent-action-trace-recorded
    Scenario: Browser action taken by the agent is recorded for owner visibility
      Given event TaskAdmitted task="t1" owner="alice" requestId="r1" workspace="kipina" instruction="Inspect staging UI"
      When command RecordAgentActionTrace by "alice" on task="t1" summary="Opened staging checkout and captured screenshot"
      Then event AgentActionTraceRecorded task="t1" owner="alice" summary="Opened staging checkout and captured screenshot"

  # ============================================================================
  # UR-05, UR-06, UR-07, UR-08: Review, Bi-Temporal Digital Twin & Attribution
  # ============================================================================

  @UR-05 @SR-05.1
  Rule: SR-05.1 — When notes are captured, corrected, approved, or rejected, the system shall enforce the proposed gate, one-way finality, and owner isolation
    @gwt @03-001-capture-proposed
    Scenario: Captured note starts in proposed state
      Given no prior events
      When command CaptureNote by "alice" title="Tailscale Serve" summary="Zero-login auth via proxy header"
      Then event KnowledgeNoteCaptured owner="alice" title="Tailscale Serve" status="proposed"

    @gwt @04-screen4-correct-evidence-before-approval
    Scenario: Owner corrects quoted transcript evidence while note is proposed
      Given event KnowledgeNoteCaptured note="n1" owner="alice" title="Labels" summary="Review first" status="proposed"
      When command CorrectNoteEvidence by "alice" on note="n1" quote="Use reviewed labels" start="58" end="77"
      Then event KnowledgeNoteEvidenceCorrected note="n1" owner="alice" quote="Use reviewed labels"

    @gwt @03-002-approve-note
    Scenario: Owner approves a proposed note into confirmed knowledge
      Given event KnowledgeNoteCaptured note="note-1" owner="alice" title="Tailscale Serve" summary="Zero-login" status="proposed"
      When command ApproveNote by "alice" on note="note-1"
      Then event KnowledgeNoteConfirmed note="note-1" owner="alice"

    @gwt @03-004-cross-owner-approve-refused
    Scenario: Cross-owner note approval is refused
      Given event KnowledgeNoteCaptured note="note-1" owner="alice" title="Private" summary="Secret" status="proposed"
      When command ApproveNote by "bob" on note="note-1"
      Then refused with UnknownNote

    @gwt @04-screen4-re-review-refused
    Scenario: Already confirmed note refuses subsequent rejection
      Given event KnowledgeNoteCaptured note="n1" owner="alice" title="Labels" summary="Review first" status="proposed"
      And event KnowledgeNoteConfirmed note="n1" owner="alice"
      When command RejectNote by "alice" on note="n1"
      Then refused with NoteAlreadyReviewed

  @UR-06 @SR-06.1
  Rule: SR-06.1 — When a confirmed note is superseded by newer understanding, the system shall preserve the prior note with a superseded link rather than overwriting history
    @gwt @06-bitemporal-supersede-note
    Scenario: Newer decision supersedes an earlier confirmed note without erasing history
      Given event KnowledgeNoteCaptured note="n1" owner="alice" title="Barge-in stops voice" summary="Old rule" status="proposed"
      And event KnowledgeNoteConfirmed note="n1" owner="alice"
      When command SupersedeNote by "alice" on note="n1" newNote="n2" title="Barge-in keeps voice listening" summary="Resolved Q1"
      Then event KnowledgeNoteSuperseded note="n1" owner="alice" supersededBy="n2"
      And event KnowledgeNoteCaptured note="n2" owner="alice" title="Barge-in keeps voice listening" status="proposed"

  @UR-07 @SR-07.1
  Rule: SR-07.1 — When the owner attributes a note to a person and external source link, the system shall record human attribution lineage for owned notes only
    @gwt @07-human-attribution-lineage
    Scenario: Owner credits Chad Fowler and Phoenix Architecture talk on a confirmed note
      Given event KnowledgeNoteCaptured note="n1" owner="alice" title="Frozen specs, throwaway code" summary="Phoenix architecture" status="proposed"
      And event KnowledgeNoteConfirmed note="n1" owner="alice"
      When command AttributeNoteSource by "alice" on note="n1" person="Chad Fowler" source="Phoenix Architecture (Conference Talk)" url="https://youtube.com/watch?v=phoenix"
      Then event NoteAttributionRecorded note="n1" owner="alice" person="Chad Fowler" source="Phoenix Architecture (Conference Talk)"

  # ============================================================================
  # UR-09: Supporting — Private Audio Diagnostics & 5-Session Retention
  # ============================================================================

  @UR-09 @SR-09.1
  Rule: SR-09.1 — When a voice session stops, the system shall record a private audio diagnostic and evict the oldest session if 5 already exist
    @gwt @04-screen6-stop-voice-evicts-sixth-diagnostic
    Scenario: Stopping a 6th voice session evicts the oldest diagnostic
      Given event ConversationStarted conversation="c1" owner="alice" title="Audio"
      And event VoiceSessionStarted voiceSession="vs-6" conversation="c1" owner="alice" state="listening"
      And event AudioDiagnosticRecorded diag="d1" owner="alice"
      And event AudioDiagnosticRecorded diag="d2" owner="alice"
      And event AudioDiagnosticRecorded diag="d3" owner="alice"
      And event AudioDiagnosticRecorded diag="d4" owner="alice"
      And event AudioDiagnosticRecorded diag="d5" owner="alice"
      When command StopVoiceSession by "alice" on voiceSession="vs-6" reason="done"
      Then event VoiceSessionStopped voiceSession="vs-6" owner="alice" reason="done"
      And event AudioDiagnosticRecorded diag="diag-vs-6" owner="alice"
      And event AudioDiagnosticEvicted diag="d1" owner="alice"
