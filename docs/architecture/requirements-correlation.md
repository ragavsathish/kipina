# Kipinä 4-Layer Discovery Mental Model & Traceability

Kipinä captures Discovery through **four correlated mental models** using **only open standards** (**Gherkin + EARS** `.feature` files and **Allium 3** `.allium` files — zero custom EDN schemas), verified by `./harness/verify.sh` and executed directly by `kipina.event-model-test`:

![Requirements Correlation](diagrams/requirements-correlation.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/architecture/diagrams/requirements-correlation.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 32, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart LR
  UR["1. User Requirements (UR-01..06)<br/>Traditional User Stories<br/>docs/wiki/requirements.md"] --> SR["2. System Requirements (SR-*)<br/>EARS Rules + Gherkin Scenarios<br/>specs/discovery-requirements.feature"]
  SR <--> EM["3. Event Model<br/>Commands / Events / Guarantees<br/>specs/kipina-event-model.allium"]
  NFR["4. Non-Functional Requirements (NFR-01..05)<br/>EARS + Gherkin NFR-ACs<br/>specs/discovery-nfr.feature"] --> SP["Technical Discovery Spikes (T1–T9)<br/>Hybrid SQLite WAL + Runtime Risks<br/>docs/architecture/technical-discovery.md"]
  SR -. "Executed directly by pure decider" .-> DEC["kipina.decider<br/>18 Gherkin GWT scenarios (0 I/O)"]
```

</details>

---

## Functional Correlation Matrix (`UR` ↔ `SR (AC)` ↔ `Event Model`)

| User Need (`UR`) | System Req (`SR`) | Commands (Blue) | Events (Orange) | Read Models (Green) | GWT Scenarios |
|---|---|---|---|---|---|
| **UR-01** Conversation | `SR-01.1` | `StartConversation`, `ResumeSession` | `ConversationStarted`, `SessionResumed` | `WorkspaceView`, `ConversationTranscriptView` | `01-001-unauth` |
| **UR-01** Conversation | `SR-01.2` | `SubmitTurn`, `AbortTurn` | `TurnRecorded`, `ToolActivityRecorded`, `TurnAborted` | `WorkspaceView`, `ConversationTranscriptView` | `01-003-start-and-turn`, `01-002-cross-owner-turn` |
| **UR-01** Conversation | `SR-01.3` | `CompactContext` | `ContextCompacted`, `ContextCompactionHeld` | `WorkspaceView`, `ConversationTranscriptView` | `04-screen1-compaction-hold` |
| **UR-02** Live Voice | `SR-02.1` | `StartVoiceSession`, `ToggleVoiceMute` | `VoiceSessionStarted`, `VoiceMuteToggled` | `VoiceStageView` | `02-001-explicit-voice-start` |
| **UR-02** Live Voice | `SR-02.2` | `SubmitSpokenTurn`, `InterruptVoice`, `StopVoiceSession` | `SpokenTurnRecorded`, `VisualPresentationRendered`, `VoiceTurnInterrupted`, `VoiceSessionStopped` | `WorkspaceView`, `ConversationTranscriptView`, `VoiceStageView` | `02-003-spoken-turn`, `02-004-stopped-voice-refuses-turn`, `04-screen2-barge-in-keeps-voice-open` |
| **UR-03** Task Board | `SR-03.1` | `AdmitTask` | `TaskAdmitted`, `TaskReused`, `TaskConflictRefused` | `WorkspaceView` | `01-005-admit-task`, `01-006-idempotent-reuse`, `01-008-conflict-refusal` |
| **UR-03** Task Board | `SR-03.2` | `AttachTaskRouting`, `DetachTaskRouting`, `RecordTaskProgress`, `NarrateTaskProgress`, `CompleteTask`, `CancelTask` | `TaskRoutingAttached`, `TaskRoutingDetached`, `TaskProgressRecorded`, `TaskProgressNarrated`, `TaskCompleted`, `TaskCanceled` | `WorkspaceView` | `04-screen3-cancel-completed-task-refused` |
| **UR-04** Journal Review | `SR-04.1` | `CaptureNote`, `CorrectNoteEvidence` | `KnowledgeNoteCaptured`, `KnowledgeNoteEvidenceCorrected` | `JournalReviewQueueView`, `PersonalKnowledgeView` | `03-001-capture-proposed`, `04-screen4-correct-evidence-before-approval` |
| **UR-05** Knowledge Base | `SR-05.1` | `ApproveNote`, `RejectNote` | `KnowledgeNoteConfirmed`, `KnowledgeNoteRejected` | `JournalReviewQueueView`, `PersonalKnowledgeView` | `03-002-approve-note`, `03-004-cross-owner-approve-refused`, `04-screen4-re-review-refused` |
| **UR-06** Audio Diagnostics | `SR-06.1` | `SelectAudioFilter`, `StopVoiceSession` | `AudioFilterSelected`, `AudioDiagnosticRecorded`, `AudioDiagnosticEvicted` | `AudioDiagnosticsView` | `04-screen6-stop-voice-evicts-sixth-diagnostic` |

---

## Non-Functional Requirements (`NFR-01` – `NFR-05`) & Measurable ACs

| NFR | Category | Measurable Acceptance Criteria (`NFR-AC-*`) | Linked Spikes |
|---|---|---|---|
| **NFR-01** | Security & Privacy | `NFR-01.1` 401 on unauth & spoofed `X-Owner`; `NFR-01.2` 404/refusal cross-owner isolation; `NFR-01.3` Tailscale `*.ts.net` HTTPS + path-traversal guard on artifacts | `T6` |
| **NFR-02** | Durability & Recovery | `NFR-02.1` Single-tx SQLite WAL normalized tables + `domain_events`; `NFR-02.2` 0 lost committed records on `SIGKILL`; `NFR-02.3` Restart transitions in-flight turn/compaction to `uncertain`/`held` | `T1`, `T2`, `T5` |
| **NFR-03** | Voice Latency & Local Audio | `NFR-03.1` `<300ms` barge-in audio cutoff; `NFR-03.2` Local-only audio volume (zero egress); `NFR-03.3` Bounded 5-session ring buffer with eviction + unlink | `T3`, `T9` |
| **NFR-04** | Responsiveness & Visual Fidelity | `NFR-04.1` `0px` horizontal & `0` RenderFlex overflow across `390`/`768`/`1320`; `NFR-04.2` 100% DTCG `tokens.json` parity (`>= 4.5:1` contrast) | `T4`, `T8` |
| **NFR-05** | Performance & Footprint | `NFR-05.1` Zero files `>1 MB` in `impl/`; `NFR-05.2` `<20ms` p95 search for 5,000 confirmed notes; `NFR-05.3` `<200ms` Event Model & Requirements verification | `T7` |
