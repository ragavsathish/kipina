# Kipinä Discovery Landscape Research — Digital Twin, Temporal Memory & Voice Assistants (2026)

Grounded in `raw/interviews/2026-12-03-owner-digital-twin-and-craft-interview.md`.
**Goal:** Learn from the 2025–2026 open-source & commercial ecosystem so Kipinä **neither reinvents solved ideas blindly nor imports bloated, rigid frameworks** that sacrifice owner control.

---

## Landscape Comparison Matrix

| System | Category | Best Pattern to Steal for Kipinä | Why NOT Adopt Blindly |
|---|---|---|---|
| **Zep / Graphiti** *(Apache 2.0)* | Bi-temporal Knowledge Graph for Agents | **Bi-temporal edges (`valid_from`, `valid_to`, `recorded_at`)** — invalidate superseded facts instead of overwriting, enabling *"catch me up on what changed over the last 3 days"* temporal briefings. | Heavy Python + external graph DB (Neo4j/Konig) and auto-commits LLM extractions without owner approval. Kipinä can model bi-temporal edges in ~40 lines of SQLite WAL. |
| **Letta (MemGPT)** *(Apache 2.0)* | Stateful Agent Runtime & Tiered Memory | **Sleep-time consolidation** — background jobs reorganize incremental notes into crisp topic summaries & "resume-my-work" briefings while idle (staged as `:proposed` for owner approval). | Takes over the entire agent runtime; Kipinä already has Pi Durable + Clojure Core for background tasks. |
| **Mem0** *(Apache 2.0)* | Hybrid Vector/Graph/KV Memory API | Single-pass additive fact extraction (`ADD` / `UPDATE` / `NOOP`) to avoid replaying full 25k+ token transcripts. | Mutable silent updates without version history or owner review gates. |
| **Memoria** | "Git for AI Agent Memory" | **Auditable, versioned memory transitions** — every memory mutation is an immutable, inspectable event. | Kipinä's **Hybrid SQLite WAL + append-only `domain_events`** already provides this natively. |
| **OpenClaw** *(MIT)* | Local-First Personal Assistant (WhatsApp/Telegram/etc.) | **Zero-friction messaging/voice ingress** on your own hardware (*"just send a voice note like WhatsApp and have controlled actions happen"*). | Text/chat-only; lacks Kipinä's multimodal understanding canvas (Mermaid, teacher slides, Excalidraw co-editing, Playwright visibility, PR-to-music). |
| **Screenpipe** *(Source-available)* | Local-First 24/7 Context Capture | Strictly local private storage with zero cloud lock-in (unlike Limitless/Rewind which moved cloud-only). | Passive 24/7 screen/audio capture conflicts with Kipinä's explicit opt-in consent and owner-curated knowledge model. |
| **Haven** *(Commercial)* | Personal AI Digital Twin | Validates the core thesis: memory-driven personal digital twin preparing daily briefings and acting on the owner's behalf. | Closed cloud startup built for everyone; zero owner fine-tuning, zero engineering learning loop. |
| **Pipecat / LiveKit** | Real-Time Voice Pipelines | Composable VAD → speaker verification (`VoxLock`) → noise suppression (`RNNoise`) → STT/TTS pipeline with `<500ms` conversational turn detection. | Keep as a swappable voice-edge spike (`T3`/`T9`), never tightly coupled to Kipinä's domain core. |

---

## 3 Concrete Architectural Takeaways for Kipinä

1. **Upgrade Personal Knowledge to Bi-Temporal (`valid_from` / `valid_to` + `supersedes_note_id`) in SQLite WAL:**
   - Steals Graphiti's single highest-value idea with zero Neo4j/Oxigraph bloat, directly powering *"What have I been working on and what changed over the last few days?"*
2. **Add a "Sleep-Time Catch-Up Brief" Background Task (Letta pattern):**
   - A durable background job distills recent sessions, tasks, and confirmed notes into a time-bounded **"Catch me up / Onboard me back in"** briefing (presented via voice, slides, or diagram — never mutating confirmed memory without approval).
3. **Keep Messaging / Voice Ingress Pluggable (OpenClaw lesson):**
   - Because Kipinä Core exposes clean owner-authenticated Commands (`SubmitTurn`, `SubmitSpokenTurn`, `AdmitTask`), sending a voice note from a calm web/mobile UI — or later a private messaging bridge — hits the exact same controlled Event Model.
