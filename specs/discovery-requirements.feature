@discovery @event-model
Feature: Kipinä Event-Sourced Discovery Requirements (UR-01 to UR-06)
  Correlates traditional User Stories (UR-*), EARS System Requirements (SR-*),
  and executable Given-When-Then Event Model transitions against specs/kipina-event-model.allium
  and all 6 awp-v2 golden discovery surfaces in raw/ux-goldens/.

  # ============================================================================
  # UR-01: Workspace Conversation (awp-v2-workspace-conversation-{desktop,mobile}.png)
  # As an authenticated owner, I want to start, resume, and converse in durable
  # sessions with visible tool activity and safe context compaction, so that I
  # never lose context or corrupt in-flight work.
  # ============================================================================

  @UR-01 @SR-01.1
  Rule: SR-01.1 — When an unauthenticated caller sends StartConversation, the system shall refuse with Unauthenticated
    @gwt @01-001-unauth
    Scenario: Unauthenticated StartConversation is refused
      Given no prior events
      When command StartConversation by "<none>" with title "Sneak"
      Then refused with Unauthenticated

  @UR-01 @SR-01.2
  Rule: SR-01.2 — When an authenticated owner submits a nonempty turn on their conversation, the system shall emit TurnRecorded; if another owner submits, the system shall refuse with UnknownConversation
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

  @UR-01 @SR-01.3
  Rule: SR-01.3 — If context compaction is interrupted by restart, then the system shall emit ContextCompactionHeld instead of silently re-compacting
    @gwt @04-screen1-compaction-hold
    Scenario: Interrupted compaction places session in held state
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Deep dive"
      When command CompactContext by "alice" on conversation="conv-1" commandId="cmp-1" interrupted="true"
      Then event ContextCompactionHeld conversation="conv-1" owner="alice" commandId="cmp-1" reason="service-restarted"

  # ============================================================================
  # UR-02: Live Voice Canvas (awp-v2-client-{desktop,mobile}.png)
  # As an authenticated owner, I want to explicitly start a voice session, mute
  # or barge-in mid-reply, and see live visual presentations alongside spoken
  # answers, so that I can collaborate naturally without unexpected mic capture.
  # ============================================================================

  @UR-02 @SR-02.1
  Rule: SR-02.1 — When the owner explicitly starts a voice session on an owned conversation, the system shall emit VoiceSessionStarted in listening state
    @gwt @02-001-explicit-voice-start
    Scenario: Explicit voice session start enters listening state
      Given event ConversationStarted conversation="conv-1" owner="alice" title="Standup"
      When command StartVoiceSession by "alice" on conversation="conv-1"
      Then event VoiceSessionStarted conversation="conv-1" owner="alice" state="listening"

  @UR-02 @SR-02.2
  Rule: SR-02.2 — While a voice session is active, the system shall record spoken turns into the same conversation, support barge-in back to listening, and refuse turns after stop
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
      And event VoiceSessionStopped voiceSession="vs-1" owner="alice" reason="barge-in"
      When command SubmitSpokenTurn by "alice" on voiceSession="vs-1" transcript="Too late"
      Then refused with VoiceSessionStopped

  # ============================================================================
  # UR-03: Workspace Task Board (awp-v2-workspace-tasks-{desktop,mobile}.png)
  # As an authenticated owner, I want to delegate background tasks safely with
  # retries, follow or listen to progress, attach one task to my conversation,
  # cancel active work, and retrieve outputs privately.
  # ============================================================================

  @UR-03 @SR-03.1
  Rule: SR-03.1 — When AdmitTask is called with a requestId, the system shall emit TaskAdmitted once, TaskReused on canonical retry, and TaskConflictRefused on conflicting payload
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

  @UR-03 @SR-03.2
  Rule: SR-03.2 — If a task is already completed or canceled, then the system shall refuse CancelTask with TaskAlreadyTerminal
    @gwt @04-screen3-cancel-completed-task-refused
    Scenario: Completed task refuses cancellation
      Given event TaskAdmitted task="t1" owner="alice" requestId="r1" workspace="kipina" instruction="Verify"
      And event TaskCompleted task="t1" owner="alice"
      When command CancelTask by "alice" on task="t1"
      Then refused with TaskAlreadyTerminal

  # ============================================================================
  # UR-04 & UR-05: Journal Review & Personal Knowledge
  # (awp-v2-journal-review-desktop.png, awp-v2-knowledge-{desktop,mobile}.png)
  # As an authenticated owner, I want extracted notes to stay proposed until I
  # inspect/correct evidence and explicitly approve or reject them, so only
  # verified private knowledge enters my personal search and topic map.
  # ============================================================================

  @UR-04 @SR-04.1
  Rule: SR-04.1 — When a note is captured, the system shall emit KnowledgeNoteCaptured in proposed state and allow evidence correction only while proposed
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

  @UR-05 @SR-05.1
  Rule: SR-05.1 — When the owner approves or rejects a proposed note, the system shall transition it once and refuse re-review or cross-owner review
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

  # ============================================================================
  # UR-06: Audio Diagnostics (awp-v2-diagnostics-{desktop,mobile}.png)
  # As an authenticated owner, I want recent local voice-session diagnostics
  # recorded automatically with a bounded 5-session retention ring buffer.
  # ============================================================================

  @UR-06 @SR-06.1
  Rule: SR-06.1 — When a voice session stops, the system shall record a private audio diagnostic and evict the oldest session if 5 already exist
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
