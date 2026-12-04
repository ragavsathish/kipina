# Kipinä Attributed Learning Sources & Seed Catalog (`UR-07`)

Product-specific learning sources and Digital Twin `UR-07` attribution seed entries
cited in `raw/interviews/2026-12-03-owner-*.md`.

> **General Way-of-Working & Discovery Method Sources:** Event Storming (Alberto Brandolini),
> Event Modeling (Adam Dymitruk, Martin Dilger), C4 Architecture (Simon Brown), Functional DDD &
> Event Sourcing (Marco Emrich, Oskar Dudycz), and Values/Simplicity (Rich Hickey) live upstream
> in **Löyly**: `ragavsathish/loyly` → `docs/wow/discovery.md`.

---

## 1. Kipinä Product Lineage (Cited in Owner Interviews)
- **Sami** — *Löyly* (walkthrough & method)
  - *Lineage into Kipinä:* Specifications as the primary durable asset; clean-room regeneration and independent black-box grading (`ragavsathish/loyly`).
- **Chad Fowler** — *Ep. #11: Durable Systems, Disposable Code* (Aug 2026)
  - URL: https://www.youtube.com/watch?v=3SxrSf3W0XQ
  - *Lineage into Kipinä:* Canonical `UR-07` Digital Twin attribution example (Interview 4) — throwaway code, durable system (DNA vs. disposable cells).
- **Chad Fowler** — *Stop Maintaining Your Code. Start Replacing It* (Mar 2026)
  - URL: https://www.youtube.com/watch?v=n3uEWZ1KT64
  - *Lineage into Kipinä:* Local-first shared data models with replaceable, regenerable interfaces.

## 2. Kipinä Client & Runtime Craft (Clojure & ClojureDart)
- **Rich Hickey** — *In Context* (Clojure/Conj 2026)
  - URL: https://www.youtube.com/watch?v=P5eO7BNyJao
  - *Lineage into Kipinä:* Clojure values and context-aware design in 2026.
- **Burin Choomnuan** — *ClojureDart + Flutter Single-Atom Pattern* (Clojure/Conj 2026)
  - URL: https://youtu.be/g2BEBwlMc6A
  - *Lineage into Kipinä:* Pure `atom` + `ValueNotifier` architecture powering `impl/client/src/kipina/client/main.cljd`.
- **Cameron Barré (ObneyAI)** — *Grain: Event-Sourced CQRS & Event Modeling in Clojure* (`ObneyAI/grain`) & *Why Lisp Thrives In The Age Of AI* (Nov 2026)
  - URL: https://github.com/ObneyAI/grain
  - Talk: https://zencastr.com/z/TfEQmxeI
  - *Lineage into Kipinä:* Constrained Event Modeling DSL (`defcommand`, `defevent`, `defreadmodel`, `defquery`, `defprocessor`) and `grain-event-store-sqlite-v3` powering Kipinä's Modular Monolith (`ADR-007`).

## 3. Real-Time Voice Pipelines & Interruption Handling
- **Pipecat** — *How the Pipecat Pipeline Works (Frames & Processors)* (Jun 2026)
  - URL: https://www.youtube.com/watch?v=OpSqLp6a214
  - *Lineage into Kipinä:* Frame-based audio pipeline (VAD → VoxLock/RNNoise filter → STT → LLM → TTS).
- **Pipecat** — *TTS Interruption Handling — Building Voice AI Agents with Pipecat*
  - URL: https://www.youtube.com/watch?v=87RaCxBSq1A
  - *Lineage into Kipinä:* Barge-in (`InterruptVoice`, `Q1`) canceling TTS playback cleanly while keeping `:listening` open.
- **Pipecat** — *Pipecat in 5 Minutes: What It Is and Whether You Need It* (Nov 2026)
  - URL: https://www.youtube.com/watch?v=PsrECPq65Xc
  - *Lineage into Kipinä:* Choosing composable pipelines vs. media servers (`LiveKit`) for Spike `T3`/`T9`.
