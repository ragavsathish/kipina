# Kipinä Event Model

An **Event Model** (UI → Command → Domain Event → Read Model) across all 3 C4
contexts (`core`, `voice`, `knowledge`). Every vertical slice is either a
**state-change slice** (`Command -> Event(s)`) or a **state-view slice**
(`Event(s) -> Read Model`), making slices independently verifiable without
re-cycling untouched slices.

Canonical machine-readable schema: [`specs/events.edn`](../../specs/events.edn)  
Behavioral invariants: [`specs/kipina-event-model.allium`](../../specs/kipina-event-model.allium)

## 1. End-to-End Timeline (Left → Right)

![Event Model](diagrams/event-model.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/architecture/diagrams/event-model.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 32, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart LR
  subgraph UI["1. Client Surfaces (ClojureDart / WebMCP)"]
    U1["Workspace / Tailnet Entry"]
    U2["Chat Composer"]
    U3["Tasks Composer"]
    U4["Voice Stage (Explicit Start / Barge-in)"]
    U5["Journal & Knowledge Review"]
  end

  subgraph CMD["2. Commands (Blue)"]
    C1["StartConversation"]
    C2["SubmitTurn"]
    C3["AdmitTask"]
    C4["StartVoiceSession"]
    C5["SubmitSpokenTurn"]
    C6["StopVoiceSession"]
    C7["CaptureNote"]
    C8["ApproveNote / RejectNote"]
  end

  subgraph EVT["3. Immutable Domain Events (Orange · events.edn)"]
    E1["ConversationStarted"]
    E2["TurnRecorded (text)"]
    E3["TaskAdmitted / TaskReused / TaskConflictRefused"]
    E4["VoiceSessionStarted"]
    E5["SpokenTurnRecorded (voice)"]
    E6["VoiceSessionStopped"]
    E7["KnowledgeNoteCaptured (proposed)"]
    E8["KnowledgeNoteConfirmed / KnowledgeNoteRejected"]
  end

  subgraph RM["4. Read Models / Projections (Green)"]
    R1["WorkspaceView (sessions + tasks)"]
    R2["ConversationTranscriptView (TEXT + VOICE)"]
    R3["VoiceStageView (phase + active session)"]
    R4["PersonalKnowledgeView (notes + topics + search)"]
  end

  U1 --> C1 --> E1 --> R1
  U2 --> C2 --> E2 --> R2
  U3 --> C3 --> E3 --> R1
  U4 --> C4 --> E4 --> R3
  U4 --> C5 --> E5 --> R2
  U4 --> C6 --> E6 --> R3
  U5 --> C7 --> E7 --> R4
  U5 --> C8 --> E8 --> R4
```

</details>

## 2. Slice Matrix (Given / When / Then)

| Slice | Context | Command (When) | Domain Event(s) (Then) | Read Model(s) Updated | Items |
| --- | --- | --- | --- | --- | --- |
| **01** | `core` | `StartConversation` | `ConversationStarted` | `WorkspaceView`, `ConversationTranscriptView` | `@item-01-001`, `@item-01-002`, `@item-01-003`, `@item-01-004`, `@item-01-009` |
| **01** | `core` | `SubmitTurn` | `TurnRecorded` (`modality: "text"`) | `ConversationTranscriptView`, `WorkspaceView` | `@item-01-002`, `@item-01-003`, `@item-01-004` |
| **01** | `core` | `AdmitTask` | `TaskAdmitted` \| `TaskReused` \| `TaskConflictRefused` | `WorkspaceView` | `@item-01-005`, `@item-01-006`, `@item-01-007`, `@item-01-008` |
| **02** | `voice` | `StartVoiceSession` | `VoiceSessionStarted` | `VoiceStageView` | `@item-02-001`, `@item-02-002` |
| **02** | `voice` | `SubmitSpokenTurn` | `SpokenTurnRecorded` (`modality: "voice"`) | `ConversationTranscriptView`, `VoiceStageView` | `@item-02-003`, `@item-02-005` |
| **02** | `voice` | `StopVoiceSession` | `VoiceSessionStopped` | `VoiceStageView` | `@item-02-004` |
| **03** | `knowledge` | `CaptureNote` | `KnowledgeNoteCaptured` (`status: "proposed"`) | `PersonalKnowledgeView` | `@item-03-001`, `@item-03-002` |
| **03** | `knowledge` | `ApproveNote` | `KnowledgeNoteConfirmed` (`status: "confirmed"`) | `PersonalKnowledgeView` | `@item-03-002`, `@item-03-003`, `@item-03-004` |
| **03** | `knowledge` | `RejectNote` | `KnowledgeNoteRejected` (`status: "rejected"`) | `PersonalKnowledgeView` | `@item-03-002`, `@item-03-003`, `@item-03-004` |

## 3. Why This Eliminates Full-System Re-Cycling

- Each slice declares its exact **input command**, **emitted events**, and **subscribed read models** in `specs/events.edn`.
- Adding Slice 03 (`CaptureNote`, `ApproveNote`, `RejectNote`) adds **zero** mutations to Slice 01 or Slice 02 events — it only references `conversation_id` by ID.
- `./harness/check-event-model.bb` validates the entire graph in `<100ms` on every `verify.sh` run.
