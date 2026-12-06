# Kipinä Discovery: Event-Sourced World Simulation

This document brings **all 6 `agent-workload-platform-v2` UI surfaces** (`raw/ux-goldens/*.png`) back into Discovery and simulates the entire product world using **Event Sourcing** (Blue **Commands** → Orange **Events** → Green **Read Models** → Gear **Automations**).

Run the live simulation at any time:
```bash
bb harness/simulate-world.bb
```

---

## 1. Screen-to-Event-Model Map (All 6 `awp-v2` Discovery Surfaces)

| # | Discovery Surface | Golden Reference Screenshots (`raw/ux-goldens/`) | Commands (Blue) | Events (Orange) | Read Models (Green) |
|---|---|---|---|---|---|
| 1 | **Workspace Conversation** | `awp-v2-workspace-conversation-desktop.png`, `awp-v2-workspace-conversation-mobile.png` | `StartConversation`, `SubmitTurn`, `CompactContext` | `ConversationStarted`, `TurnRecorded`, `ToolActivityRecorded`, `ContextCompacted` | `SessionList`, `ConversationTranscript`, `ContextUsageMeter` |
| 2 | **Live Voice Canvas** | `awp-v2-client-desktop.png`, `awp-v2-client-mobile.png` | `StartVoiceSession`, `SubmitSpokenTurn`, `InterruptVoice`, `StopVoiceSession` | `VoiceSessionStarted`, `SpokenTurnRecorded`, `VisualPresentationRendered`, `VoiceTurnInterrupted`, `VoiceSessionStopped` | `VoiceStage`, `LiveResponseCanvas` (`MCP APP`) |
| 3 | **Workspace Task Board** | `awp-v2-workspace-tasks-desktop.png`, `awp-v2-workspace-tasks-mobile.png` | `AdmitTask`, `AttachTaskRouting`, `RecordTaskProgress`, `CompleteTask` | `TaskAdmitted`, `TaskReused`, `TaskConflictRefused`, `TaskRoutingAttached`, `TaskProgressRecorded`, `TaskCompleted` | `TaskBoard`, `ActiveTaskRoute` |
| 4 | **Inline Journal Review** | `awp-v2-journal-review-desktop.png` | `CaptureNote`, `ApproveNote`, `RejectNote` | `KnowledgeNoteCaptured`, `KnowledgeNoteConfirmed`, `KnowledgeNoteRejected` | `JournalReviewQueue` (transcript quote + confidence + approve/reject) |
| 5 | **Personal Knowledge Base** | `awp-v2-knowledge-desktop.png`, `awp-v2-knowledge-mobile.png` | `ApproveNote`, `RejectNote`, `SearchKnowledge` | `KnowledgeNoteConfirmed`, `KnowledgeNoteRejected` | `KnowledgeGraph` (topic rail, dot-grid map, detail card, linked voice source) |
| 6 | **Audio Diagnostics** | `awp-v2-diagnostics-desktop.png`, `awp-v2-diagnostics-mobile.png` | *(Automation on `VoiceSessionStopped`)* | `AudioDiagnosticRecorded` | `AudioDiagnosticsDashboard` (waveform, `raw`/`voxlock`/`rnnoise` RMS/SNR, VAD timeline) |

---

## 2. Simulated Owner Day (`t=0 → t=19`, `20` Immutable Events)

![Discovery World Simulation](diagrams/discovery-world-simulation.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/architecture/diagrams/discovery-world-simulation.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 32, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart LR
  subgraph S1["1. Workspace Conversation"]
    C1["StartConversation"]:::cmd --> E1["ConversationStarted"]:::ev
    C2["SubmitTurn"]:::cmd --> E2["TurnRecorded + ToolActivityRecorded"]:::ev
    C18["CompactContext"]:::cmd --> E18["ContextCompacted"]:::ev
  end

  subgraph S2["2. Live Voice Canvas"]
    C5["StartVoiceSession"]:::cmd --> E5["VoiceSessionStarted"]:::ev
    C6["SubmitSpokenTurn"]:::cmd --> E6["SpokenTurnRecorded + VisualPresentationRendered"]:::ev
    C7["InterruptVoice (Barge-in)"]:::cmd --> E7["VoiceTurnInterrupted"]:::ev
    C19["StopVoiceSession"]:::cmd --> E19["VoiceSessionStopped"]:::ev
  end

  subgraph S3["3. Workspace Task Board"]
    C8["AdmitTask (idempotent)"]:::cmd --> E8["TaskAdmitted / TaskReused / TaskConflictRefused"]:::ev
    C11["AttachTaskRouting"]:::cmd --> E11["TaskRoutingAttached"]:::ev
    C12["RecordTaskProgress -> CompleteTask"]:::cmd --> E12["TaskProgressRecorded -> TaskCompleted"]:::ev
  end

  subgraph S45["4 & 5. Journal Review & Knowledge"]
    C14["CaptureNote"]:::cmd --> E14["KnowledgeNoteCaptured (:proposed)"]:::ev
    C15["ApproveNote / RejectNote"]:::cmd --> E15["KnowledgeNoteConfirmed / Rejected"]:::ev
  end

  subgraph S6["6. Audio Diagnostics"]
    E19 -. "Automation" .-> E20["AudioDiagnosticRecorded"]:::ev
  end

  classDef cmd fill:#1d4ed8,stroke:#60a5fa,color:#fff
  classDef ev fill:#c2410c,stroke:#fb923c,color:#fff
```

</details>

---

## 3. Gaps Discovered by Re-Running Discovery Against All `awp-v2` Screenshots

Comparing the full 6-screen simulation against the current 3 implemented slices (`01`–`03`) immediately surfaces **5 candidate Slice 04+ capabilities** to decide whether to promote into Kipinä:

1. **Context Compaction (`CompactContext` → `ContextCompacted`)** — visible as the `CONTEXT` meter + `Compact` button in `awp-v2-client-desktop.png`, with idempotent `x-awp-command-id` and restart-hold safety.
2. **Visual MCP App Presentations (`VisualPresentationRendered`)** — `LIVE RESPONSE · MCP APP` canvas in `awp-v2-client-desktop.png` and `awp-v2-journal-review-desktop.png` (`ui://mermaid/main`, `ui://journal-review/main.html`).
3. **Task Routing & Progress Lifecycle (`TaskRoutingAttached`, `TaskProgressRecorded`, `TaskCompleted`)** — visible in `awp-v2-workspace-tasks-desktop.png` (active route pill, progress narration, downloadable artifacts over Tailscale HTTPS).
4. **Tool Activity Timeline (`ToolActivityRecorded`)** — inline tool call rows in `awp-v2-workspace-conversation-desktop.png`.
5. **Audio Diagnostics (`AudioDiagnosticRecorded`)** — post-session `raw` / `voxlock` / `rnnoise` waveform, SNR/RMS charts, and VAD timeline in `awp-v2-diagnostics-desktop.png`.
