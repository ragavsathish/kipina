@slice-02
Feature: Live voice turn and explicit microphone lifecycle
  As the authenticated workspace owner
  I want to explicitly start a voice session on an active conversation, speak turns into the same durable history, and interrupt or stop listening on demand
  So that spoken interaction stays private, predictable, and never activates the microphone silently.

  @item-02-001
  Scenario: Voice listening starts only after an explicit owner action
    Given an authenticated owner "alice" with an active conversation
    When "alice" opens the workspace or voice screen without clicking start
    Then no microphone capture is requested and no voice session is started
    When "alice" explicitly starts a voice session on that conversation
    Then a listening voice session is created for that conversation

  @item-02-002
  Scenario: Voice sessions enforce authentication and strict owner isolation
    Given an authenticated owner "alice" with a listening voice session
    When an unauthenticated caller attempts to start, speak into, or stop a voice session
    Then the workspace refuses the request without disclosing session state
    When another authenticated owner "bob" attempts to speak into or stop "alice"'s voice session
    Then the workspace refuses "bob" and leaves "alice"'s session intact

  @item-02-003
  Scenario: Spoken turns persist in the same active conversation as typed turns
    Given an authenticated owner "alice" with a conversation containing a typed turn
    And an active listening voice session on that conversation
    When "alice" submits a spoken transcript turn
    Then the spoken turn and its bounded reply are recorded in order in the same conversation
    And the spoken turn survives a server restart

  @item-02-004
  Scenario: Explicit stop or barge-in ends the voice session and refuses further spoken turns
    Given an authenticated owner "alice" with an active voice session
    When "alice" stops the voice session with reason "barge-in"
    Then the voice session transitions to stopped
    When "alice" attempts to submit another spoken turn to the stopped session
    Then the workspace refuses the turn and guides "alice" to start a new voice session

  @item-02-005
  Scenario: Blank spoken transcripts are refused without polluting conversation history
    Given an authenticated owner "alice" with an active voice session
    When "alice" submits a blank spoken transcript
    Then the workspace refuses the turn with a clear message and records no turn

  @item-02-006
  Scenario: Context-bound voice session answers read-only from a server-registered repository with cited files
    Given Kipinä Core has a server-registered read-only voice context "loyly" bound to a repository directory (via "KIPINA_VOICE_CONTEXTS")
    When authenticated owner "alice" starts a voice session with contextId "loyly" and asks a spoken question about that repository
    Then the workspace answers read-only from files inside that registered directory, returns the cited "filesUsed" paths, and exposes the fixed read-only tool allowlist ("read", "grep", "find", "ls") on voice session creation, voice session readback ("GET /api/voice/:voiceSessionId"), and turn responses without re-exposing single-use offer tokens on readback
    When "alice" attempts to start a voice session with an unknown contextId or supplies caller-specified "repoRoot" or "tools" overrides
    Then the workspace refuses the request without disclosing host filesystem state

  @item-02-007
  Scenario: Local voice sidecar supports sub-300ms barge-in under owner isolation while retiring legacy WebRTC offer endpoints
    Given authenticated owner "alice" has an active voice session and "KIPINA_VOICE_SIDECAR_URL" points to the local voice sidecar
    When "alice" triggers barge-in via "POST /api/voice/:voiceSessionId/barge-in" while a reply is speaking
    Then active speech is cancelled within 300 ms, the sidecar barge-in is acknowledged, and the session returns to "listening" ready for the next spoken turn
    When another authenticated owner "bob" or an unauthenticated caller posts to "POST /api/voice/:voiceSessionId/barge-in"
    Then Kipinä refuses with 404 for cross-owner and 401 for unauthenticated callers
    When any caller posts to the retired legacy "POST /api/voice/offer" endpoint
    Then Kipinä returns 404 (WebSocket streaming at "GET /api/voice/stream" is the sole live voice transport)

  @item-02-008
  Scenario: Voice screen exposes explicit local-only controls without auto-capturing the microphone and retires legacy deck widget
    Given Kipinä Core is running with Slice 02 voice enabled
    When the owner opens "GET /" or "GET /voice"
    Then the interface displays explicit start/stop voice controls, status phases, the "Audio stays on this machine" notice, and a cited files area
    And loading the page never requests microphone capture or starts a voice session until the owner explicitly triggers it
    When a caller requests the retired legacy "GET /voice/deck-widget.js" script
    Then Kipinä returns 404

  @item-02-009
  Scenario: Authenticated Compose voice transcription calls private Parakeet broker with no Whisper fallback, no audio persistence, and preserved speech output
    Given Kipinä runs in Docker Compose with the voice sidecar pointed at a private host MLX speech broker
    When an authenticated owner submits a synthetic 16kHz mono 16-bit WAV to "POST /api/voice/transcribe"
    Then Kipinä returns the Parakeet transcription text with provider "parakeet" and neither logs nor persists the submitted audio or transcript
    When an unauthenticated caller posts to "POST /api/voice/transcribe" or "POST /api/voice/speech"
    Then the workspace refuses the request with 401
    When the private MLX speech broker is stopped and the authenticated owner submits a WAV to "POST /api/voice/transcribe"
    Then Kipinä returns 503 with an explicit unavailable error and never falls back to Whisper
    When the private MLX speech broker is running and the authenticated owner posts text to "POST /api/voice/speech"
    Then Kipinä returns a browser-playable WAV synthesized by Kokoro without logging or persisting the audio

  @item-02-010
  Scenario: Voice input routes through the selected Pipecat audio filter (VoxLock or RNNoise), surfaces readiness, and refuses unready or unsupported filters without silent bypass
    Given Kipinä Core is connected to the local voice sidecar supporting selectable input audio filters ("voxlock" target-speaker isolation and "rnnoise" background noise suppression)
    When an authenticated owner reads "GET /api/voice/features"
    Then Kipinä returns the active "audioFilter" name, "ready" boolean, "supported" filter list, per-filter "readiness", and safe path-free readiness reasons without disclosing audio samples, embeddings, or enrollment file paths
    When an authenticated owner starts a voice session or posts a WAV to "POST /api/voice/transcribe" with a ready "inputFilter" ("voxlock" or "rnnoise")
    Then the sidecar filters the audio through that selected input filter (reusing warmed in-memory filter state across turns) before speech transcription and reports "inputFilter" and bounded filter metrics ("latencyMs", "suppressionDb", "droppedChunks") on the response
    When an authenticated owner requests an unsupported "inputFilter" or requests "voxlock" while enrollment sample or pinned model files are missing or unready
    Then Kipinä refuses the request (400 unsupported, 503 unready) without silently bypassing audio filtering, and a 503 refusal states a safe path-free cause, lists any "readyAlternatives" (such as "rnnoise"), and guides the user to switch to a ready filter or provide a valid enrollment sample and check "GET /api/voice/features"
    When an unauthenticated caller calls "GET /api/voice/features"
    Then the workspace refuses the request with 401

  @item-02-011
  Scenario: Stopping a voice session records private audio diagnostics bounded to the 5 most recent sessions per owner
    Given an authenticated owner "alice" has an active voice session with a selected input filter ("voxlock" or "rnnoise") and completes at least one filtered voice turn
    When "alice" stops the voice session
    Then Kipinä records a private audio diagnostic summary for "alice" containing "voiceSessionId", "inputFilter", "durationMs", "droppedChunks", and concrete numeric "latencyMs" and "suppressionDb" filter metrics without storing raw audio bytes, transcripts, or embeddings
    When "alice" queries "GET /api/voice/diagnostics"
    Then Kipinä returns "alice"'s recorded audio diagnostic summaries ordered newest-first
    When another authenticated owner "bob" queries "GET /api/voice/diagnostics" or an unauthenticated caller calls "GET /api/voice/diagnostics"
    Then "bob" sees none of "alice"'s diagnostics and unauthenticated callers are refused with 401
    When "alice" completes 6 voice sessions
    Then Kipinä retains only the 5 most recent audio diagnostic summaries for "alice" and evicts the oldest one

  @item-02-012
  Scenario: Continuous hands-free voice streaming runs Pipecat Silero VAD and Smart Turn v3 after input filtering, recovers cleanly from empty transcripts, and plays replies reliably
    Given Kipinä Core is connected to the local voice sidecar configured with selectable input audio filters ("voxlock" or "rnnoise"), Silero VAD ("stop_secs=0.2"), and "LocalSmartTurnAnalyzerV3"
    When an authenticated owner opens an authenticated WebSocket stream at "GET /api/voice/stream" for an owned listening "voiceSessionId" and ready "inputFilter" and sends 16kHz mono PCM16 speech frames followed by silence
    Then the sidecar filters each chunk through the selected input filter, emits a "vad" ("speaking") event on speech onset for automatic barge-in, detects semantic end-of-turn via "LocalSmartTurnAnalyzerV3", transcribes the filtered utterance via Parakeet with no Whisper fallback, and emits a "transcript" event containing "text", "provider", "inputFilter", "filterMetrics", and "turnDetector" without logging or persisting raw audio or transcripts
    When end-of-turn transcription returns an empty or whitespace-only transcript (for example after filter suppression of background noise)
    Then the sidecar emits a payload-free "transcript_empty" event containing "inputFilter", "turnDetector", and "filterMetrics" so Kipinä Core records those filter metrics and the "/voice" UI returns cleanly from "THINKING" back to "LISTENING" instead of stalling
    When the owner starts hands-free listening in "/voice" via the explicit "Start voice" button
    Then the browser unlocks both audio capture ("AudioContext") and a reusable Kokoro reply audio element within the click gesture (never on page load), displays payload-free live microphone and stream activity feedback, plays Kokoro replies without premature self-barge-in on playback start, and still honors automatic voice barge-in while speaking
    When an unauthenticated caller, another owner "bob", a stopped voice session, or a caller requesting an unsupported or unready "inputFilter" attempts to open "GET /api/voice/stream"
    Then Kipinä refuses the connection (401 unauthenticated, 404 cross-owner, 409 stopped, 400 unsupported, 503 unready with actionable guidance) without opening a stream or bypassing audio filtering

  @item-02-013
  Scenario: Voice and workspace turns route through the configured Pi agent runtime with multi-turn context, read-only tool grounding, status reporting, and fail-closed errors
    Given Kipinä Core has "KIPINA_PI_AGENT_URL" configured pointing to a token-authenticated Pi agent bridge (using "KIPINA_PI_AGENT_TOKEN")
    When an authenticated owner "alice" reads "GET /api/agent/status"
    Then Kipinä returns configured true, runtime "pi", ready status, and model metadata without disclosing tokens, API keys, or host filesystem paths
    When an unauthenticated caller calls "GET /api/agent/status"
    Then Kipinä refuses the request with 401
    When "alice" sends a typed turn in a workspace conversation and then speaks a follow-up turn in an active voice session on the same conversation
    Then Kipinä Core forwards the bounded conversation history, modality ("text" or "voice"), and message to the Pi agent bridge with "X-Pi-Agent-Token"
    And Kipinä returns a real Pi-generated conversational reply (not echoing the user's message), records it in the same durable conversation with "provider" set to "pi" and "model" metadata, and returns cited relative "filesUsed" when a server-registered read-only voice context is bound without ever accepting caller-supplied "repoRoot" or "tools" overrides
    When the configured Pi agent bridge is unavailable or returns an upstream failure while "alice" submits a typed or spoken turn
    Then Kipinä fails closed with 503 and actionable guidance (naming runtime "pi") without silently echoing the prompt or recording a fabricated assistant reply

