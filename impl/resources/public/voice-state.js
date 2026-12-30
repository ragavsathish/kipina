/* Pure immutable state reducer for Kipinä Voice UI (zero DOM or network I/O) */
window.KipinaVoiceState = (() => {
  const ECHO_GUARD_MS = 400;
  const EMPTY_TRANSCRIPT_HINT = "No speech recognized — still listening";
  const FILTER_LABELS = { voxlock: "VoxLock", rnnoise: "RNNoise" };
  const ACTIVE_PHASES = new Set(["LISTENING", "MUTED", "THINKING", "SPEAKING"]);
  const ANIM_PHASES = new Set(["STARTING…", "THINKING", "SPEAKING"]);
  const PHASE_DOT_CLASS = {
    LISTENING: " danger",
    "STARTING…": " warn",
    THINKING: " warn",
    MUTED: " idle",
  };
  const PHASE_COPY = {
    READY: ["Start when you are ready", "Audio stays on this machine"],
    "STARTING…": ["Starting voice session", "Opening local audio stream"],
    LISTENING: ["Conversation active", "Mute the microphone when privacy is needed"],
    MUTED: ["Microphone muted", "Kipinä remains connected and can still respond"],
    THINKING: ["Kipinä is thinking", "Working on your request"],
    SPEAKING: ["Kipinä is responding", "Response audio is playing"],
  };
  const MODALITY_URIS = {
    diagram: "ui://diagram/main",
    slides: "ui://slides/main",
    canvas: "ui://canvas/main",
    audio_transform: "ui://audio-transform/main",
  };
  const DEFAULT_FLOW_ARTIFACT = {
    title: "Interactive canvas",
    modality: "diagram",
    resourceUri: "ui://diagram/main",
    content: "flowchart TD\n  Voice[Voice] --> Kipina[Kipinä]\n  Kipina --> Wait[Waiting for response]",
  };

  function initialState() {
    return {
      phase: "READY",
      headline: null,
      sub: null,
      dockMode: "idle",
      streaming: false,
      muted: false,
      sessionId: null,
      conversationId: null,
      selectedFilter: "voxlock",
      readiness: {},
      lastFilterMetrics: null,
      playbackStartedAt: 0,
      alert: { message: "", kind: "" },
      filesUsed: [],
      diagnostics: [],
      streamStatus: { label: "Stream idle", kind: "idle" },
      vadState: "quiet",
      micLevelPct: 0,
      canvasSource: "none",
      activeArtifact: null,
      latestSavedMeta: null,
      lastSeenCanvasSig: null,
    };
  }

  function isActivePhase(phase) {
    return ACTIVE_PHASES.has(phase);
  }

  function isSupportedFilter(value) {
    return value === "voxlock" || value === "rnnoise";
  }

  function dotKindForPhase(phase) {
    return PHASE_DOT_CLASS[phase] || "";
  }

  function phaseCopy(state) {
    const [defHeadline, defSub] = PHASE_COPY[state.phase] || PHASE_COPY.READY;
    return [state.headline || defHeadline, state.sub || defSub];
  }

  function restPhase(state) {
    return state.muted ? "MUTED" : "LISTENING";
  }

  function resolveResourceUri(artifact) {
    if (artifact && artifact.resourceUri) return artifact.resourceUri;
    return MODALITY_URIS[artifact && artifact.modality] || "ui://diagram/main";
  }

  function canvasSignature(item) {
    const id = item && (item.canvasId || item.id);
    if (!id) return "";
    const ver = item.currentVersion || item.version || 1;
    return `${id}:${ver}`;
  }

  function canRestoreLastVisual(state) {
    return Boolean(state.latestSavedMeta && state.latestSavedMeta.id) && state.canvasSource === "default";
  }

  function shouldShowResetVisual(state) {
    return state.canvasSource === "saved" || state.canvasSource === "turn";
  }

  function shouldIgnoreEchoVad(state, nowMs) {
    if (state.phase !== "SPEAKING" || state.playbackStartedAt <= 0) return false;
    return nowMs - state.playbackStartedAt < ECHO_GUARD_MS;
  }

  function cleanMetrics(metrics) {
    if (!metrics || typeof metrics !== "object") return null;
    const out = {};
    for (const key of ["latencyMs", "suppressionDb", "droppedChunks"]) {
      const value = metrics[key];
      if (typeof value === "number" && Number.isFinite(value)) out[key] = value;
    }
    return Object.keys(out).length ? out : null;
  }

  function formatStopPayload(state, sid, reason) {
    const payload = { reason: reason || "user-stop" };
    if (sid !== state.sessionId || !state.lastFilterMetrics) return payload;
    return Object.assign(payload, cleanMetrics(state.lastFilterMetrics) || {});
  }

  function formatTurnError(json) {
    const msg = (json && json.error) || "Spoken turn refused.";
    const guidance = json && json.guidance ? ` ${json.guidance}` : "";
    return `${msg}${guidance}`;
  }

  function nextState(state, patch) {
    return { state: Object.assign({}, state, patch), effects: [] };
  }

  function withEffects(state, patch, effects) {
    return { state: Object.assign({}, state, patch), effects };
  }

  function metaFromArtifact(artifact) {
    const id = artifact && (artifact.canvasId || artifact.id);
    if (!id) return null;
    return { id, title: artifact.title || "Interactive canvas" };
  }

  function handleFeaturesLoaded(state, ev) {
    const af = ev.audioFilter || {};
    const readiness = af.readiness || { [af.name || "voxlock"]: Boolean(af.ready) };
    const selectedFilter = af.name || state.selectedFilter;
    return nextState(state, { readiness, selectedFilter });
  }

  function handleVadSpeaking(state, ev, nowMs) {
    if (state.muted) return { state, effects: [] };
    if (shouldIgnoreEchoVad(state, nowMs)) return nextState(state, { vadState: "echo-guard" });
    if (state.phase === "SPEAKING" && state.sessionId) {
      return withEffects(
        state,
        { vadState: "speaking", playbackStartedAt: 0, phase: "LISTENING", headline: null, sub: null },
        [{ type: "STOP_SPEECH" }, { type: "SEND_BARGE_IN", sessionId: state.sessionId }],
      );
    }
    return nextState(state, { vadState: "speaking", phase: "LISTENING", headline: null, sub: null });
  }

  function handleTranscriptReceived(state, ev) {
    const metrics = cleanMetrics(ev.filterMetrics) || state.lastFilterMetrics;
    const usedFilter = ev.inputFilter || state.selectedFilter;
    const msg = `Parakeet (${ev.model || "parakeet"}, ${usedFilter}) transcribed cleanly.`;
    return withEffects(
      state,
      { lastFilterMetrics: metrics, vadState: "quiet", alert: { message: msg, kind: "ok" } },
      [{ type: "SUBMIT_TRANSCRIPT", text: ev.text }],
    );
  }

  function applyTurnVisual(patch, visual, state) {
    if (!visual || !visual.content) return;
    const resourceUri = resolveResourceUri(visual);
    patch.activeArtifact = Object.assign({}, visual, { resourceUri });
    patch.canvasSource = "turn";
    patch.latestSavedMeta = metaFromArtifact(visual) || state.latestSavedMeta;
    patch.lastSeenCanvasSig = canvasSignature(visual) || state.lastSeenCanvasSig;
  }

  function handleTurnSucceeded(state, ev) {
    const data = ev.data || {};
    const patch = { filesUsed: Array.isArray(data.filesUsed) ? data.filesUsed : [] };
    applyTurnVisual(patch, data.canvas || data.presentation, state);
    if (data.reply) return withEffects(state, patch, [{ type: "SPEAK_REPLY", reply: data.reply }]);
    patch.phase = state.streaming ? restPhase(state) : "READY";
    patch.headline = null;
    patch.sub = null;
    return nextState(state, patch);
  }

  function shouldFetchSseCanvas(state, id, sig) {
    if (!id || state.canvasSource === "unauth") return false;
    return sig !== state.lastSeenCanvasSig;
  }

  function handleCanvasSseEvent(state, ev) {
    const id = ev.canvasId || ev.id;
    const sig = canvasSignature(ev);
    if (!shouldFetchSseCanvas(state, id, sig)) return { state, effects: [] };
    return withEffects(state, {}, [{ type: "FETCH_CANVAS_DETAIL", canvasId: id, signature: sig }]);
  }

  function handleCanvasMounted(state, ev) {
    const artifact = ev.artifact;
    const resourceUri = resolveResourceUri(artifact);
    const patch = {
      canvasSource: ev.source || "default",
      activeArtifact: Object.assign({}, artifact, { resourceUri }),
    };
    if (ev.remember !== false) {
      const meta = metaFromArtifact(artifact);
      if (meta) {
        patch.latestSavedMeta = meta;
        patch.lastSeenCanvasSig = canvasSignature(artifact);
      }
    }
    return nextState(state, patch);
  }

  function handleMuteToggle(state) {
    if (!state.streaming) return { state, effects: [] };
    const muted = !state.muted;
    const busy = state.phase === "THINKING" || state.phase === "SPEAKING";
    const patch = { muted };
    if (muted) {
      patch.micLevelPct = 0;
      patch.vadState = "quiet";
    }
    if (!busy) {
      patch.phase = muted ? "MUTED" : "LISTENING";
      patch.headline = null;
      patch.sub = null;
    }
    return nextState(state, patch);
  }

  const HANDLERS = {
    FEATURES_LOADED: handleFeaturesLoaded,
    FEATURES_FAILED: (s) => nextState(s, { readiness: { [s.selectedFilter]: false } }),
    DIAGNOSTICS_LOADED: (s, ev) => nextState(s, { diagnostics: (ev.items || []).slice(0, 5) }),
    FILTER_CHANGED: (s, ev) => nextState(s, { selectedFilter: ev.filter || "voxlock" }),
    CONVERSATION_SET: (s, ev) => nextState(s, { conversationId: ev.conversationId || null }),
    ALERT_SET: (s, ev) => nextState(s, { alert: { message: ev.message || "", kind: ev.kind || "" } }),
    STREAM_STARTING: (s) => nextState(s, {
      muted: false,
      dockMode: "starting",
      phase: "STARTING…",
      headline: null,
      sub: null,
      alert: { message: "", kind: "" },
      playbackStartedAt: 0,
      streamStatus: { label: "Stream connecting", kind: "warn" },
    }),
    SESSION_STARTED: (s, ev) => nextState(s, {
      sessionId: ev.sessionId,
      conversationId: ev.conversationId || s.conversationId,
      selectedFilter: ev.inputFilter || s.selectedFilter,
      lastFilterMetrics: null,
    }),
    STREAM_CONNECTED: (s) => nextState(s, {
      streaming: true,
      dockMode: "connected",
      streamStatus: { label: "Stream ready", kind: "ready" },
      vadState: "quiet",
      phase: "LISTENING",
      headline: null,
      sub: null,
    }),
    STREAM_STATUS: (s, ev) => nextState(s, { streamStatus: { label: ev.label, kind: ev.kind || "idle" } }),
    STREAM_ERROR: (s, ev) => nextState(s, {
      streamStatus: { label: "Stream error", kind: "danger" },
      alert: { message: ev.message || "Voice stream error.", kind: "error" },
      phase: s.streaming ? restPhase(s) : "READY",
      headline: null,
      sub: null,
    }),
    STREAM_CLOSED: (s) => nextState(s, {
      streaming: false,
      muted: false,
      dockMode: "idle",
      streamStatus: { label: "Stream idle", kind: "idle" },
      vadState: "quiet",
      micLevelPct: 0,
      phase: "READY",
      headline: null,
      sub: null,
    }),
    MIC_LEVEL: (s, ev) => {
      const pct = s.muted ? 0 : Math.max(0, Math.min(100, Math.round((Number(ev.level) || 0) * 100)));
      return pct === s.micLevelPct ? { state: s, effects: [] } : nextState(s, { micLevelPct: pct });
    },
    MUTE_TOGGLED: handleMuteToggle,
    VAD_SPEAKING: handleVadSpeaking,
    VAD_QUIET: (s) => nextState(s, { vadState: "quiet" }),
    TURN_COMPLETE: (s) => nextState(s, { phase: "THINKING", headline: null, sub: null }),
    TRANSCRIPT_EMPTY: (s, ev) => nextState(s, {
      lastFilterMetrics: cleanMetrics(ev.filterMetrics) || s.lastFilterMetrics,
      vadState: "quiet",
      alert: { message: EMPTY_TRANSCRIPT_HINT, kind: "" },
      phase: s.streaming ? restPhase(s) : "READY",
      headline: null,
      sub: null,
    }),
    TRANSCRIPT_RECEIVED: handleTranscriptReceived,
    TURN_SUCCEEDED: handleTurnSucceeded,
    TURN_FAILED: (s, ev) => nextState(s, {
      alert: { message: ev.message || "Voice turn failed.", kind: "error" },
      phase: s.streaming ? restPhase(s) : "READY",
      headline: null,
      sub: null,
    }),
    SPEAK_BEGIN: (s) => nextState(s, { playbackStartedAt: 0, phase: "SPEAKING", headline: null, sub: null }),
    PLAYBACK_STARTED: (s, ev) => nextState(s, { playbackStartedAt: ev.startedAt }),
    PLAYBACK_ENDED: (s) => nextState(s, {
      playbackStartedAt: 0,
      vadState: "quiet",
      phase: s.phase === "SPEAKING" ? (s.streaming ? restPhase(s) : "READY") : s.phase,
      headline: null,
      sub: null,
    }),
    PLAYBACK_FAILED: (s, ev) => nextState(s, {
      playbackStartedAt: 0,
      alert: { message: ev.message, kind: "error" },
      phase: s.streaming ? restPhase(s) : "READY",
      headline: null,
      sub: null,
    }),
    SESSION_STOPPED: (s, ev) => nextState(s, {
      lastFilterMetrics: ev.sessionId === s.sessionId ? null : s.lastFilterMetrics,
      sessionId: null,
      phase: "READY",
      headline: null,
      sub: null,
    }),
    CANVAS_UNAUTH: (s) => nextState(s, {
      canvasSource: "unauth",
      activeArtifact: null,
      latestSavedMeta: null,
      lastSeenCanvasSig: null,
    }),
    CANVAS_MOUNTED: handleCanvasMounted,
    CANVAS_META_UPDATED: (s, ev) => {
      const latest = ev.latest;
      return nextState(s, {
        latestSavedMeta: metaFromArtifact(latest),
        lastSeenCanvasSig: canvasSignature(latest),
      });
    },
    CANVAS_SSE_EVENT: handleCanvasSseEvent,
  };

  function reduce(state, event, nowMs = Date.now()) {
    const fn = event && HANDLERS[event.type];
    return fn ? fn(state, event, nowMs) : { state, effects: [] };
  }

  return {
    ECHO_GUARD_MS,
    EMPTY_TRANSCRIPT_HINT,
    FILTER_LABELS,
    ANIM_PHASES,
    DEFAULT_FLOW_ARTIFACT,
    MODALITY_URIS,
    initialState,
    isActivePhase,
    isSupportedFilter,
    dotKindForPhase,
    phaseCopy,
    resolveResourceUri,
    canvasSignature,
    canRestoreLastVisual,
    shouldShowResetVisual,
    formatStopPayload,
    formatTurnError,
    reduce,
  };
})();
