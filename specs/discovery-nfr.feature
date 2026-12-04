@discovery @nfr
Feature: Kipinä Non-Functional Requirements (NFR-01 to NFR-06)
  Measurable Non-Functional Requirements written in EARS + Gherkin format
  and linked to Technical Discovery Spikes (T1-T10) in spikes/technical-discovery.md.

  @NFR-01 @security @spike-T6
  Rule: NFR-01 — Security, owner isolation, and zero-login Tailscale boundary
    @NFR-01.1
    Scenario: Unauthenticated and spoofed X-Owner requests are always rejected
      Given any API, voice, knowledge, diagnostic, or artifact endpoint
      When a caller omits trusted authentication or supplies a spoofed X-Owner header
      Then the system shall return HTTP 401 with zero private data

    @NFR-01.2
    Scenario: Cross-owner access reveals zero existence
      Given a conversation, voice session, task, note, or diagnostic owned by alice
      When bob attempts to read or mutate that resource
      Then the system shall refuse with 404 or domain refusal without leaking existence

    @NFR-01.3
    Scenario: Task artifacts enforce Tailscale HTTPS origin and path safety
      Given a completed task with generated artifacts
      When a client requests an artifact download
      Then the system shall require trusted Tailscale HTTPS identity and reject path traversal

  @NFR-02 @durability @spike-T1 @spike-T2 @spike-T5
  Rule: NFR-02 — Crash-safe hybrid persistence and idempotent recovery
    @NFR-02.1
    Scenario: Normalized state tables and domain_events commit atomically
      Given a valid command accepted by the pure decider
      When the command persists to SQLite WAL
      Then normalized state tables and the append-only domain_events row shall commit in one transaction

    @NFR-02.2
    Scenario: Committed records survive abrupt process termination
      Given committed conversations, turns, tasks, and knowledge notes
      When the service restarts after SIGKILL
      Then 0 committed records shall be lost

    @NFR-02.3
    Scenario: Interrupted turns and compactions enter uncertain or held recovery state
      Given an in-flight typed turn or context compaction interrupted by restart
      When the owner reconnects
      Then the system shall surface uncertain or held status rather than silently re-running side effects

  @NFR-03 @voice-latency @spike-T3 @spike-T9
  Rule: NFR-03 — Low-latency barge-in and local-only audio retention
    @NFR-03.1
    Scenario: Barge-in stops spoken playback within 300ms
      Given an active voice session in speaking state
      When the owner triggers InterruptVoice
      Then spoken audio playback shall stop within 300ms while the session remains listening

    @NFR-03.2
    Scenario: Diagnostic audio remains local-only and bounded to 5 sessions
      Given local microphone diagnostic capture on the private host volume
      When 6 voice sessions complete for an owner
      Then zero audio shall egress externally and the oldest diagnostic shall be evicted and unlinked

  @NFR-04 @usability @spike-T4 @spike-T8
  Rule: NFR-04 — Responsive layout and design-token parity
    @NFR-04.1
    Scenario: Zero horizontal or RenderFlex overflow across viewports
      Given all 6 UI surfaces rendered at 390x844, 768x1024, and 1320x840
      When layout bounds are measured
      Then horizontal overflow shall be 0px and Flutter RenderFlex overflow errors shall be 0

    @NFR-04.2
    Scenario: Design token parity and text contrast
      Given docs/plan/tokens.json in dark default and light modes
      When any screen renders
      Then all colors shall resolve from tokens.json with at least 4.5:1 body text contrast

  @NFR-05 @performance @spike-T7
  Rule: NFR-05 — Lean footprint and fast local queries
    @NFR-05.1
    Scenario: Anti-bloat repository ceiling
      Given the impl directory
      When harness/check-docs.sh runs
      Then zero files larger than 1 MB shall exist under impl/

    @NFR-05.2
    Scenario: Fast owner-scoped personal knowledge search
      Given up to 5000 confirmed knowledge notes for an owner
      When the owner runs a keyword or topic search
      Then p95 query latency shall be under 20ms

  @NFR-06 @event-sourcing @spike-T10
  Rule: NFR-06 — Event-sourced durability, deterministic cold-cache replay, and tenant isolation
    @NFR-06.1
    Scenario: Cold read-model cache rebuilds identically from the event store after restart
      Given confirmed notes, bi-temporal superseding links, and human source attributions committed to the event store
      When the service restarts with an empty read-model cache
      Then replaying the tenant event stream shall reconstruct the exact pre-restart state with zero data loss

    @NFR-06.2
    Scenario: Event store enforces structural tenant isolation across owners
      Given events committed under owner A's tenant boundary
      When owner B queries or replays read models from the same event store
      Then owner B shall observe zero events and zero projected records from owner A

    @NFR-06.3
    Scenario: Every domain command and event validates against declared schemas before commit
      Given a command or domain event whose payload violates its declared schema
      When the command handler processes it
      Then the system shall reject the command and append zero events to the event store

