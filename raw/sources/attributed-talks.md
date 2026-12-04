# Attributed Learning Sources & Conference Talks (Seed Catalog for `UR-07`)

Curated from the speakers, conferences, and concepts cited across `raw/interviews/2026-12-03-owner-*.md`.
Each entry links a **Person**, **Conference / Series**, **Verified YouTube URL**, and **How it shaped Kipinä**.

---

## 1. Frozen Specs, Throwaway Code & Phoenix Architecture
- **Sami** — *Löyly* (walkthrough & method)
  - *Lineage into Kipinä:* Specifications as the primary durable asset; clean-room regeneration and independent black-box grading (`ragavsathish/loyly`).
- **Chad Fowler** — *Ep. #11: Durable Systems, Disposable Code* (Aug 2026)
  - URL: https://www.youtube.com/watch?v=3SxrSf3W0XQ
  - *Lineage into Kipinä:* Throwaway code, durable system — freeze the specs/boundaries ("DNA") while regenerating code ("cells").
- **Chad Fowler** — *Stop Maintaining Your Code. Start Replacing It* (Mar 2026)
  - URL: https://www.youtube.com/watch?v=n3uEWZ1KT64
  - *Lineage into Kipinä:* Local-first shared data models with replaceable, regenerable interfaces.
- **Chad Fowler** — *Legacy* (GOTO 2014)
  - URL: https://www.youtube.com/watch?v=YruzQgWdv48
  - *Lineage into Kipinä:* Small, decoupled services owning their own data (Phoenix / immutable infrastructure roots).
- **Chad Fowler** — *How Small Can We Make This Problem* (Jul 2024)
  - URL: https://www.youtube.com/watch?v=SVjIRfbKEsU
  - *Lineage into Kipinä:* Slice-sized boundaries that avoid "big rewrites."

## 2. Domain-Driven Design, EventStorming & Event Modeling
- **Alberto Brandolini** — *Event Storming* (DDD Europe 2019)
  - URL: https://www.youtube.com/watch?v=mLXQIYEwK24
  - *Lineage into Kipinä:* *"Merge the people, split the software"* — clean-room Event Storming workshop over Discovery evidence.
- **Alberto Brandolini** — *Event Storming: 50,000 Orange Stickies Later* (GOTO 2018)
  - URL: https://www.youtube.com/watch?v=NGXl1D-KwRI
  - *Lineage into Kipinä:* Big Picture vs. Process-Level Event Storming and exposing red hotspots.
- **Alberto Brandolini** — *Growing and Thriving in a Multi Model World* (DDD Europe 2025)
  - URL: https://www.youtube.com/watch?v=NcGi8w7V54s
  - *Lineage into Kipinä:* Correlating multiple mental models (User Stories, EARS ACs, Event Model, Allium, NFRs).
- **Adam Dymitruk** — *Event Modeling from Beginner to Expert* (YOW! 2023 / GOTO)
  - URL: https://www.youtube.com/watch?v=Pin_B-AbdXE
  - *Lineage into Kipinä:* UI wireframes (`raw/ux-goldens/`) on the top swimlane above Blue Commands → Orange Events → Green Read Models + Given-When-Then specs.
- **Martin Dilger (Nebulit)** — *From Idea to (Event-)Model, to Prototype, to Code* (Jun 2025)
  - URL: https://www.youtube.com/watch?v=6DqaNKxjvko
  - *Lineage into Kipinä:* Vertical slice Event Modeling feeding AI-assisted code generation.

## 3. Clojure, Values & ClojureDart
- **Rich Hickey** — *Simple Made Easy* (Strange Loop 2011)
  - URL: https://www.youtube.com/watch?v=SxdOUGdseq4
  - *Lineage into Kipinä:* De-complecting pure domain decider (`kipina.decider`) from I/O and UI.
- **Rich Hickey** — *The Value of Values* (JaxConf 2012)
  - URL: https://www.youtube.com/watch?v=-6BsiVyC1kM
  - *Lineage into Kipinä:* Immutable event logs and bi-temporal knowledge notes (superseding rather than mutating in place).
- **Rich Hickey** — *In Context* (Clojure/Conj 2026)
  - URL: https://www.youtube.com/watch?v=P5eO7BNyJao
  - *Lineage into Kipinä:* Clojure values and context-aware design in 2026.
- **Burin Choomnuan** — *ClojureDart + Flutter Single-Atom Pattern* (Clojure/Conj 2026)
  - URL: https://youtu.be/g2BEBwlMc6A
  - *Lineage into Kipinä:* Pure `atom` + `ValueNotifier` architecture powering `impl/client/src/kipina/client/main.cljd`.

## 4. Real-Time Voice Pipelines & Interruption Handling
- **Pipecat** — *How the Pipecat Pipeline Works (Frames & Processors)* (Jun 2026)
  - URL: https://www.youtube.com/watch?v=OpSqLp6a214
  - *Lineage into Kipinä:* Frame-based audio pipeline (VAD → VoxLock/RNNoise filter → STT → LLM → TTS).
- **Pipecat** — *TTS Interruption Handling — Building Voice AI Agents with Pipecat*
  - URL: https://www.youtube.com/watch?v=87RaCxBSq1A
  - *Lineage into Kipinä:* Barge-in (`InterruptVoice`, `Q1`) canceling TTS playback cleanly while keeping `:listening` open.
- **Pipecat** — *Pipecat in 5 Minutes: What It Is and Whether You Need It* (Nov 2026)
  - URL: https://www.youtube.com/watch?v=PsrECPq65Xc
  - *Lineage into Kipinä:* Choosing composable pipelines vs. media servers (`LiveKit`) for Spike `T3`/`T9`.

## 5. C4 Architecture & Functional DDD
- **Simon Brown** — *The C4 model: misconceptions, misuses and mistakes* (DDD Europe 2025)
  - URL: https://www.youtube.com/watch?v=FwG3KGa9-WE
  - *Lineage into Kipinä:* Separate C1 Context, C2 Container, and C3 Component views with explicit protocols and no mixed abstraction levels (`docs/architecture/c4-architecture.md`).
- **Simon Brown** — *The C4 Model – Misconceptions, Misuses & Mistakes* (GOTO 2024)
  - URL: https://www.youtube.com/watch?v=mqoU2C-USP0
  - *Lineage into Kipinä:* Modular Monolith (`C3` Components inside one runtime) vs. Distributed System (`C2` Containers) topology equivalence across the same 6 Bounded Contexts.
- **Simon Brown & Susanne Kaiser** — *The C4 Model: Visualizing Software Architecture* (GOTO 2026)
  - URL: https://www.youtube.com/watch?v=sfqHggWY5Ds
  - *Lineage into Kipinä:* Connecting DDD Bounded Contexts directly to C4 software architecture diagrams.
- **Simon Brown** — *Visualising software architecture with the C4 model*
  - URL: https://www.youtube.com/watch?v=x2-rSnhpw0g
  - *Lineage into Kipinä:* Core C4 zoomable map mental model (`Context → Containers → Components → Code`).
- **Simon Brown** — *C4 models as code* (NDC Oslo 2023)
  - URL: https://www.youtube.com/watch?v=4HEd1EEQLR0
  - *Lineage into Kipinä:* Treating architecture diagrams as versioned, reviewable source-controlled artifacts alongside specs.
- **Marco Emrich** — *Functional Programming and Domain Driven Design — a match in Heaven!* (KanDDDinsky)
  - URL: https://www.youtube.com/watch?v=56j8kLMdkyQ
  - *Lineage into Kipinä:* Expressing domain invariants and illegal-state prevention in typed functional languages (TypeScript / ReasonML) and pure decider functions.
- **Oskar Dudycz** — *Practical Introduction to Event Sourcing* (DDD Europe 2023 — TypeScript / C# / Java workshop)
  - URL: https://event-driven.io/en/speed_up_your_event_sourcing_journey_with_workshops/
  - *Lineage into Kipinä:* Transitioning from OOP aggregates to pure functional deciders (`command + state → events`), projections, and event-bus infrastructure choices.

