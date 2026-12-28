(() => {
  const { initTheme, initAuthBanner, getBearerToken, apiFetch, esc, unlockAudio, createPcmStreamer, playSpeech, stopSpeech } = window.Kipina;
  const ECHO_GUARD_MS = 400;
  const EMPTY_TRANSCRIPT_HINT = "No speech recognized — still listening";
  let streamWs = null;
  let streaming = false;
  let muted = false;
  let currentPhase = "READY";
  let sessionId = null;
  let conversationId = null;
  let selectedFilter = "voxlock";
  let readiness = {};
  let lastFilterMetrics = null;
  let playbackStartedAt = 0;
  let detachReplyEnded = null;
  let lastLevelPct = -1;

  const el = (id) => document.getElementById(id);
  const phaseLabel = el("phaseLabel");
  const phaseDot = el("phaseDot");
  const pulseOrb = el("pulseOrb");
  const micBtn = el("mic");
  const micLabel = el("micLabel");
  const muteBtn = el("muteVoiceBtn");
  const muteIcon = el("muteIcon");
  const muteLabel = el("muteLabel");
  const stopBtn = el("stopVoiceBtn");
  const dockHeadline = el("dockHeadline");
  const dockSub = el("dockSub");
  const voiceAlert = el("voiceAlert");
  const filesUsed = el("filesUsed");
  const canvasHeadline = el("canvasHeadline");
  const filterSelect = el("inputFilterSelect");
  const filterBadge = el("filterReadinessBadge");
  const diagList = el("diagnosticsList");
  const voiceActivity = el("voiceActivity");
  const diagDrawer = el("diagnosticsDrawer");
  const openDiagBtn = el("openDiagnosticsBtn");
  const streamStatusPill = el("streamStatusPill");
  const streamStatusDot = el("streamStatusDot");
  const streamStatusLabel = el("streamStatusLabel");
  const vadStatusPill = el("vadStatusPill");
  const micLevelMeter = el("micLevelMeter");
  const micLevelFill = el("micLevelFill");
  const micLevelPct = el("micLevelPct");
  const voiceMcpHost = el("voiceMcpHost");
  const restoreLastVisualBtn = el("restoreLastVisualBtn");
  const resetVisualBtn = el("resetVisualBtn");
  const CANVAS_SYNC_MS = 1500;
  let activeVoiceMcp = null;
  let canvasSource = "none";
  let latestSavedMeta = null;
  let lastSeenCanvasSig = null;
  let canvasSyncTimer = null;
  let canvasSyncInFlight = false;

  const DEFAULT_FLOW_ARTIFACT = {
    title: "Interactive canvas",
    modality: "diagram",
    resourceUri: "ui://diagram/main",
    content: "flowchart TD\n  Voice[Voice] --> Kipina[Kipinä]\n  Kipina --> Wait[Waiting for response]",
  };
  const MODALITY_URIS = {
    diagram: "ui://diagram/main",
    slides: "ui://slides/main",
    canvas: "ui://canvas/main",
    audio_transform: "ui://audio-transform/main",
  };

  const FILTER_LABELS = { voxlock: "VoxLock", rnnoise: "RNNoise" };

  const allPresent = (...els) => els.every(Boolean);

  const MIC_ON_PATHS = '<rect x="9" y="2" width="6" height="12" rx="3"/><path d="M5 10a7 7 0 0 0 14 0"/><path d="M12 19v3"/>';
  const MIC_OFF_PATHS = '<line x1="2" y1="2" x2="22" y2="22"/><path d="M18.89 13.23A7.12 7.12 0 0 0 19 12v-2"/><path d="M5 10v2a7 7 0 0 0 12 5"/><path d="M15 9.34V5a3 3 0 0 0-5.68-1.33"/><path d="M9 9v3a3 3 0 0 0 5.12 2.12"/><line x1="12" y1="19" x2="12" y2="22"/>';
  const PHASE_COPY = {
    READY: ["Start when you are ready", "Audio stays on this machine"],
    "STARTING…": ["Starting voice session", "Opening local audio stream"],
    LISTENING: ["Conversation active", "Mute the microphone when privacy is needed"],
    MUTED: ["Microphone muted", "Kipinä remains connected and can still respond"],
    THINKING: ["Kipinä is thinking", "Working on your request"],
    SPEAKING: ["Kipinä is responding", "Response audio is playing"],
  };
  const ACTIVE_PHASES = new Set(["LISTENING", "MUTED", "THINKING", "SPEAKING"]);
  const ANIM_PHASES = new Set(["STARTING…", "THINKING", "SPEAKING"]);
  const PHASE_DOT_CLASS = {
    LISTENING: " danger",
    "STARTING…": " warn",
    THINKING: " warn",
    MUTED: " idle",
  };

  function setMicLabel(text) {
    if (micLabel) micLabel.textContent = text;
    else micBtn.textContent = text;
  }

  function syncMuteButton() {
    if (!muteBtn) return;
    muteBtn.setAttribute("aria-pressed", String(muted));
    muteBtn.classList.toggle("muted", muted);
    if (muteLabel) muteLabel.textContent = muted ? "Unmute" : "Mute";
    if (muteIcon) muteIcon.innerHTML = muted ? MIC_ON_PATHS : MIC_OFF_PATHS;
  }

  function syncDockControls(mode) {
    const connected = mode === "connected";
    const starting = mode === "starting";
    micBtn.hidden = connected;
    micBtn.disabled = starting;
    setMicLabel(starting ? "Starting…" : "Start voice");
    if (muteBtn) muteBtn.hidden = !connected;
    if (stopBtn) stopBtn.hidden = !connected;
  }

  function isActivePhase(phase) {
    return ACTIVE_PHASES.has(phase);
  }

  function syncVoiceActivity(phase) {
    if (!voiceActivity) return;
    const show = streaming || isActivePhase(phase);
    voiceActivity.hidden = !show;
    voiceActivity.classList.toggle("active", show);
  }

  function setStreamStatus(label, kind = "idle") {
    if (voiceActivity) {
      const active = kind !== "idle" || isActivePhase(currentPhase);
      voiceActivity.classList.toggle("active", active);
      voiceActivity.hidden = !active;
    }
    if (!allPresent(streamStatusPill, streamStatusDot, streamStatusLabel)) return;
    const dotClass = kind === "ready" ? "" : ` ${kind}`;
    const pillClass = kind === "idle" ? "" : ` ${kind}`;
    streamStatusLabel.textContent = label;
    streamStatusDot.className = "status-dot" + dotClass;
    streamStatusPill.className = "activity-pill" + pillClass;
  }

  function setVadIndicator(state) {
    if (!vadStatusPill) return;
    if (state === "speaking") {
      vadStatusPill.textContent = "VAD: speaking";
      vadStatusPill.className = "activity-pill speaking";
      return;
    }
    if (state === "echo-guard") {
      vadStatusPill.textContent = "VAD: echo guard";
      vadStatusPill.className = "activity-pill warn";
      return;
    }
    vadStatusPill.textContent = "VAD: quiet";
    vadStatusPill.className = "activity-pill";
  }

  function setMicLevel(level) {
    if (!allPresent(micLevelMeter, micLevelFill, micLevelPct)) return;
    const pct = Math.max(0, Math.min(100, Math.round((Number(level) || 0) * 100)));
    if (pct === lastLevelPct) return;
    lastLevelPct = pct;
    micLevelMeter.setAttribute("aria-valuenow", String(pct));
    micLevelFill.style.width = `${pct}%`;
    micLevelPct.textContent = `${pct}%`;
  }

  const pcmStreamer = createPcmStreamer({
    onChunk(buf) {
      if (muted) return;
      if (streamWs && streamWs.readyState === WebSocket.OPEN) streamWs.send(buf);
    },
    onLevel(level) {
      setMicLevel(muted ? 0 : level);
    },
  });

  async function postJson(url, body) {
    const res = await apiFetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    const json = await res.json().catch(() => ({}));
    return { res, json };
  }

  function dotKindForPhase(phase) {
    return PHASE_DOT_CLASS[phase] || "";
  }

  function syncOrbState(phase) {
    if (!pulseOrb) return;
    pulseOrb.classList.toggle("listening", phase === "LISTENING");
    pulseOrb.classList.toggle("thinking", phase === "THINKING");
    pulseOrb.classList.toggle("speaking", phase === "SPEAKING");
    pulseOrb.classList.toggle("muted", phase === "MUTED");
    pulseOrb.classList.toggle("active", ANIM_PHASES.has(phase));
  }

  function setPhase(phase, headline, sub) {
    currentPhase = phase;
    phaseLabel.textContent = phase;
    const [defHeadline, defSub] = PHASE_COPY[phase] || PHASE_COPY.READY;
    dockHeadline.textContent = headline || defHeadline;
    if (dockSub) dockSub.textContent = sub || defSub;
    syncOrbState(phase);
    phaseDot.className = "status-dot" + dotKindForPhase(phase);
    syncVoiceActivity(phase);
  }

  function setAlert(msg, kind = "") {
    voiceAlert.textContent = msg || "";
    voiceAlert.className = "alert-msg" + (kind ? ` ${kind}` : "");
  }

  function updateFilterBadge() {
    const label = FILTER_LABELS[selectedFilter] || selectedFilter;
    const isReady = readiness[selectedFilter];
    if (isReady === true) {
      filterBadge.textContent = `${label} · READY`;
      filterBadge.className = "filter-badge ready";
    } else if (isReady === false) {
      filterBadge.textContent = `${label} · UNREADY`;
      filterBadge.className = "filter-badge unready";
    } else {
      filterBadge.textContent = `${label} · UNKNOWN`;
      filterBadge.className = "filter-badge";
    }
  }

  function isSupportedFilter(value) {
    return value === "voxlock" || value === "rnnoise";
  }

  function syncFilterInputs(value) {
    selectedFilter = value || "voxlock";
    if (filterSelect && isSupportedFilter(selectedFilter)) {
      filterSelect.value = selectedFilter;
    }
    const formInput = document.querySelector("#startVoiceSession [name=inputFilter]");
    if (formInput) formInput.value = selectedFilter;
    updateFilterBadge();
  }

  function syncForms() {
    document.querySelector("#startVoiceSession [name=conversationId]").value = conversationId || "";
    document.querySelector("#startVoiceSession [name=inputFilter]").value = selectedFilter;
    document.querySelector("#submitSpokenTurn [name=voiceSessionId]").value = sessionId || "";
    document.querySelector("#stopVoiceSession [name=voiceSessionId]").value = sessionId || "";
  }

  function formatMetric(label, val, unit) {
    if (typeof val !== "number" || !Number.isFinite(val)) return "";
    const rounded = Math.round(val * 100) / 100;
    return `<span>${label}: ${esc(rounded)}${unit}</span>`;
  }

  function renderDiagnosticRow(item) {
    const filter = FILTER_LABELS[item.inputFilter] || item.inputFilter || "unknown";
    const shortId = String(item.voiceSessionId || "").slice(0, 8);
    const metrics = [
      `<span>Duration: ${esc(item.durationMs ?? 0)} ms</span>`,
      `<span>Dropped: ${esc(item.droppedChunks ?? 0)}</span>`,
      formatMetric("Latency", item.latencyMs, " ms"),
      formatMetric("Suppression", item.suppressionDb, " dB"),
    ].filter(Boolean).join("");
    return `<div class="diag-row">
      <div><strong>${esc(filter)}</strong> · <span style="color:var(--text-muted)">${esc(shortId)}</span></div>
      <div class="diag-meta">${metrics}</div>
    </div>`;
  }

  function renderDiagnostics(items) {
    if (!items.length) {
      diagList.innerHTML = `<div class="rail-empty">No audio diagnostics recorded yet.</div>`;
      return;
    }
    diagList.innerHTML = items.slice(0, 5).map(renderDiagnosticRow).join("");
  }

  async function loadVoiceFeatures() {
    try {
      const res = await apiFetch("/api/voice/features");
      if (!res.ok) {
        readiness = { [selectedFilter]: false };
        updateFilterBadge();
        return;
      }
      const af = (await res.json()).audioFilter || {};
      readiness = af.readiness || { [af.name || "voxlock"]: Boolean(af.ready) };
      if (af.name) syncFilterInputs(af.name);
      else updateFilterBadge();
    } catch (_err) {
      updateFilterBadge();
    }
  }

  async function loadDiagnostics() {
    const res = await apiFetch("/api/voice/diagnostics");
    const json = await res.json();
    if (!res.ok) throw new Error(json.error || "Sign in as the workspace owner to view audio diagnostics.");
    const items = json.diagnostics || [];
    renderDiagnostics(items);
    return items.length;
  }

  async function hydrateOnAuth() {
    await loadVoiceFeatures();
    await loadDiagnostics().catch(() => {});
    await hydrateMainCanvas();
  }

  async function resolveConversationId() {
    if (conversationId) return conversationId;
    const ws = await apiFetch("/api/workspace");
    if (ws.ok) {
      const convs = (await ws.json()).conversations || [];
      if (convs.length) {
        conversationId = convs[convs.length - 1].id;
        return conversationId;
      }
    }
    const { res, json } = await postJson("/api/conversations", { title: "Voice session" });
    if (!res.ok) throw new Error("Sign in required to start a voice session.");
    conversationId = json.id;
    return conversationId;
  }

  function voiceSessionPayload() {
    const ctxInput = document.querySelector("#startVoiceSession [name=contextId]");
    const filterInput = document.querySelector("#startVoiceSession [name=inputFilter]");
    const ctx = ctxInput ? ctxInput.value.trim() : "";
    const inputFilter = filterInput ? filterInput.value.trim() : selectedFilter;
    const payload = {};
    if (ctx) payload.contextId = ctx;
    if (inputFilter) payload.inputFilter = inputFilter;
    return payload;
  }

  async function ensureVoiceSession() {
    if (sessionId) return sessionId;
    const convId = await resolveConversationId();
    const { res, json } = await postJson(`/api/conversations/${encodeURIComponent(convId)}/voice`, voiceSessionPayload());
    if (!res.ok) throw new Error(json.error || "Unable to start voice session.");
    sessionId = json.voiceSessionId || json.id;
    lastFilterMetrics = null;
    if (json.inputFilter) syncFilterInputs(json.inputFilter);
    syncForms();
    return sessionId;
  }

  function renderExchange(data) {
    if (!filesUsed) return;
    const files = (data && data.filesUsed) || [];
    filesUsed.innerHTML = files.length
      ? "Cited files: " + files.map((f) => `<span class="badge">${esc(f)}</span>`).join(" ")
      : "";
  }

  function formatTurnError(json) {
    const msg = json?.error || "Spoken turn refused.";
    const guidance = json?.guidance ? ` ${json.guidance}` : "";
    return `${msg}${guidance}`;
  }

  async function submitTranscript(transcript) {
    const sid = await ensureVoiceSession();
    const { res, json } = await postJson(`/api/voice/${encodeURIComponent(sid)}/turns`, { transcript });
    if (!res.ok) {
      const msg = formatTurnError(json);
      setAlert(msg, "error");
      if (currentPhase === "THINKING") returnToIdleOrListening();
      throw new Error(msg);
    }
    renderExchange(json);
    maybeAutoMountCanvas(json);
    return json.reply || "";
  }

  function captureFilterMetrics(metrics) {
    if (!metrics || typeof metrics !== "object") return;
    lastFilterMetrics = {
      latencyMs: metrics.latencyMs,
      suppressionDb: metrics.suppressionDb,
      droppedChunks: metrics.droppedChunks,
    };
  }

  function restPhase() {
    return muted ? "MUTED" : "LISTENING";
  }

  function returnToIdleOrListening() {
    setPhase(streaming ? restPhase() : "READY");
  }

  function clearReplyEnded() {
    if (detachReplyEnded) {
      detachReplyEnded();
      detachReplyEnded = null;
    }
  }

  function handleReplyEnded() {
    detachReplyEnded = null;
    playbackStartedAt = 0;
    setVadIndicator("quiet");
    if (currentPhase === "SPEAKING") returnToIdleOrListening();
  }

  function attachReplyEnded(audio) {
    clearReplyEnded();
    playbackStartedAt = Date.now();
    audio.addEventListener("ended", handleReplyEnded, { once: true });
    detachReplyEnded = () => audio.removeEventListener("ended", handleReplyEnded);
  }

  function handlePlaybackFailure(err) {
    clearReplyEnded();
    playbackStartedAt = 0;
    const detail = err?.name === "NotAllowedError"
      ? "Browser blocked audio playback — click Start voice to re-enable replies."
      : (err?.message || "Kokoro speech playback failed.");
    setAlert(`Reply ready, but audio playback failed: ${detail}`, "error");
    returnToIdleOrListening();
  }

  async function speakReply(reply) {
    if (!reply) {
      returnToIdleOrListening();
      return;
    }
    playbackStartedAt = 0;
    setPhase("SPEAKING");
    try {
      const audio = await playSpeech(reply, { onStart: attachReplyEnded });
      if (!audio) {
        clearReplyEnded();
        playbackStartedAt = 0;
      }
    } catch (err) {
      handlePlaybackFailure(err);
    }
  }

  function buildStreamUrl(sid) {
    const proto = location.protocol === "https:" ? "wss:" : "ws:";
    const params = new URLSearchParams({ voiceSessionId: sid, inputFilter: selectedFilter });
    const token = getBearerToken();
    if (token) params.set("token", token);
    return `${proto}//${location.host}/api/voice/stream?${params.toString()}`;
  }

  function stopLocalStream() {
    streaming = false;
    muted = false;
    const ws = streamWs;
    streamWs = null;
    try { pcmStreamer.stop(); } catch (_e) {}
    if (ws && ws.readyState < WebSocket.CLOSING) ws.close();
    syncMuteButton();
    syncDockControls("idle");
    setStreamStatus("Stream idle", "idle");
    setVadIndicator("quiet");
    setMicLevel(0);
  }

  function shouldIgnoreEchoVad() {
    if (currentPhase !== "SPEAKING" || playbackStartedAt <= 0) return false;
    return Date.now() - playbackStartedAt < ECHO_GUARD_MS;
  }

  async function handleVadSpeaking() {
    if (muted) return;
    if (shouldIgnoreEchoVad()) {
      setVadIndicator("echo-guard");
      return;
    }
    setVadIndicator("speaking");
    if (currentPhase === "SPEAKING" && sessionId) {
      clearReplyEnded();
      playbackStartedAt = 0;
      stopSpeech();
      setPhase("LISTENING");
      try { await postJson(`/api/voice/${encodeURIComponent(sessionId)}/barge-in`, {}); } catch (_e) {}
      return;
    }
    setPhase("LISTENING");
  }

  function handleEmptyTranscript(msg) {
    captureFilterMetrics(msg.filterMetrics);
    setVadIndicator("quiet");
    setAlert(EMPTY_TRANSCRIPT_HINT, "");
    returnToIdleOrListening();
  }

  async function handleStreamTranscript(msg) {
    const text = (msg.text || "").trim();
    if (!text) {
      handleEmptyTranscript(msg);
      return;
    }
    captureFilterMetrics(msg.filterMetrics);
    const usedFilter = msg.inputFilter || selectedFilter;
    setVadIndicator("quiet");
    setAlert(`Parakeet (${msg.model || "parakeet"}, ${usedFilter}) transcribed cleanly.`, "ok");
    try {
      const reply = await submitTranscript(text);
      await speakReply(reply);
    } catch (err) {
      setAlert(err.message || "Voice turn failed.", "error");
      returnToIdleOrListening();
    }
  }

  function handleVadEvent(msg) {
    if (msg.state === "speaking") return void handleVadSpeaking();
    if (msg.state === "quiet") setVadIndicator("quiet");
  }

  function handleStreamError(msg) {
    setStreamStatus("Stream error", "danger");
    setAlert(msg.error || "Voice stream error.", "error");
    returnToIdleOrListening();
  }

  const STREAM_EVENT_HANDLERS = {
    ready: () => setStreamStatus("Stream ready", "ready"),
    vad: handleVadEvent,
    turn_complete: () => setPhase("THINKING"),
    transcript_empty: handleEmptyTranscript,
    transcript: handleStreamTranscript,
    error: handleStreamError,
  };

  function handleStreamEvent(raw) {
    let msg;
    try { msg = JSON.parse(raw); } catch (_e) { return; }
    const handler = msg && STREAM_EVENT_HANDLERS[msg.type];
    if (handler) handler(msg);
  }

  function openVoiceSocket(sid) {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(buildStreamUrl(sid));
      streamWs = ws;
      let opened = false;
      ws.onopen = () => { opened = true; resolve(ws); };
      ws.onmessage = (e) => { if (typeof e.data === "string") handleStreamEvent(e.data); };
      ws.onerror = () => {
        setStreamStatus("Stream error", "danger");
        if (!opened) reject(new Error("Unable to open voice stream WebSocket."));
        else setAlert("Voice stream connection interrupted.", "error");
      };
      ws.onclose = () => {
        if (streamWs !== ws) return;
        stopLocalStream();
        if (currentPhase !== "READY") setPhase("READY");
      };
    });
  }

  function resetAudioBeforeConnect() {
    clearReplyEnded();
    playbackStartedAt = 0;
    stopSpeech();
    unlockAudio();
    setAlert("");
  }

  async function beginHandsFreeStream() {
    resetAudioBeforeConnect();
    muted = false;
    syncMuteButton();
    syncDockControls("starting");
    setPhase("STARTING…");
    setStreamStatus("Stream connecting", "warn");
    try {
      const sid = await ensureVoiceSession();
      await openVoiceSocket(sid);
      await pcmStreamer.start();
      streaming = true;
      syncDockControls("connected");
      setStreamStatus("Stream ready", "ready");
      setVadIndicator("quiet");
      setPhase("LISTENING");
    } catch (err) {
      stopLocalStream();
      setAlert(err.message || "Microphone or stream unavailable.", "error");
      setPhase("READY");
    }
  }

  function applyMuteState() {
    syncMuteButton();
    if (muted) {
      setMicLevel(0);
      setVadIndicator("quiet");
    }
    const busy = currentPhase === "THINKING" || currentPhase === "SPEAKING";
    if (!busy) setPhase(muted ? "MUTED" : "LISTENING");
  }

  function toggleMute() {
    if (!streaming) return;
    muted = !muted;
    applyMuteState();
  }

  async function stopSessionAndRefresh(sid, reason) {
    const { res, json } = await postJson(
      `/api/voice/${encodeURIComponent(sid)}/stop`,
      buildStopPayload(sid, reason)
    );
    if (!res.ok) return json.error || "Unable to stop voice session.";
    if (sid === sessionId) lastFilterMetrics = null;
    sessionId = null;
    syncForms();
    await hydrateOnAuth();
    return null;
  }

  micBtn.onclick = () => { if (!streaming) beginHandsFreeStream(); };
  if (muteBtn) muteBtn.onclick = toggleMute;

  if (openDiagBtn && diagDrawer) {
    openDiagBtn.onclick = async () => {
      diagDrawer.open = true;
      diagDrawer.scrollIntoView({ behavior: "smooth", block: "nearest" });
      try { await loadDiagnostics(); } catch (_e) {}
    };
  }

  stopBtn.onclick = async () => {
    clearReplyEnded();
    playbackStartedAt = 0;
    stopSpeech();
    stopLocalStream();
    if (sessionId) {
      const err = await stopSessionAndRefresh(sessionId, "user-stop");
      if (err) setAlert(err, "error");
    }
    setPhase("READY");
  };

  if (filterSelect) {
    filterSelect.onchange = () => syncFilterInputs(filterSelect.value);
  }
  const formFilterInput = document.querySelector("#startVoiceSession [name=inputFilter]");
  if (formFilterInput) {
    formFilterInput.onchange = () => {
      selectedFilter = formFilterInput.value.trim() || "voxlock";
      updateFilterBadge();
    };
  }

  function bindToolForm(formId, handler) {
    el(formId).onsubmit = async (e) => {
      e.preventDefault();
      const form = e.currentTarget;
      const alertEl = form.querySelector("[role=alert]");
      try {
        alertEl.textContent = await handler(form);
      } catch (err) {
        alertEl.textContent = err.message || "Action failed.";
      }
    };
  }

  function buildStopPayload(sid, reason) {
    const payload = { reason: reason || "user-stop" };
    if (sid !== sessionId || !lastFilterMetrics) return payload;
    for (const key of ["latencyMs", "suppressionDb", "droppedChunks"]) {
      const value = lastFilterMetrics[key];
      if (typeof value === "number" && Number.isFinite(value)) payload[key] = value;
    }
    return payload;
  }

  bindToolForm("startVoiceSession", async (f) => {
    conversationId = f.conversationId.value.trim();
    selectedFilter = f.inputFilter.value.trim() || selectedFilter;
    sessionId = null;
    lastFilterMetrics = null;
    await ensureVoiceSession();
    return `Voice session ${sessionId} listening on ${conversationId}.`;
  });

  bindToolForm("submitSpokenTurn", async (f) => {
    sessionId = f.voiceSessionId.value.trim() || sessionId;
    await submitTranscript(f.transcript.value);
    return "Spoken turn recorded.";
  });

  bindToolForm("stopVoiceSession", async (f) => {
    const sid = f.voiceSessionId.value.trim() || sessionId;
    const { res, json } = await postJson(
      `/api/voice/${encodeURIComponent(sid)}/stop`,
      buildStopPayload(sid, f.reason.value)
    );
    if (!res.ok) return json.error || "Unable to stop voice session.";
    if (sid === sessionId) lastFilterMetrics = null;
    sessionId = null;
    syncForms();
    setPhase("READY");
    await hydrateOnAuth();
    return `Stopped voice session ${sid}.`;
  });

  bindToolForm("readVoiceDiagnostics", async () => {
    await loadVoiceFeatures();
    const count = await loadDiagnostics();
    return `Loaded ${count} audio diagnostic summaries.`;
  });

  function resolveResourceUri(artifact) {
    if (artifact && artifact.resourceUri) return artifact.resourceUri;
    return MODALITY_URIS[artifact && artifact.modality] || "ui://diagram/main";
  }

  function setCanvasHeadline(title) {
    if (canvasHeadline) canvasHeadline.textContent = title || "Interactive canvas";
  }

  function destroyActiveMcp() {
    if (!activeVoiceMcp) return;
    activeVoiceMcp.destroy();
    activeVoiceMcp = null;
  }

  function svgFallbackNode(tag, attrs, text) {
    const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
    Object.keys(attrs || {}).forEach((k) => node.setAttribute(k, String(attrs[k])));
    if (text) node.textContent = text;
    return node;
  }

  function buildUnauthFlowSvg() {
    const svg = svgFallbackNode("svg", {
      class: "unauth-flow-svg",
      viewBox: "0 0 280 220",
      role: "img",
      "aria-label": "Voice to Kipinä waiting for unlock",
    });
    const labels = ["Voice", "Kipinä", "Waiting for response"];
    labels.forEach((label, i) => {
      const y = 14 + i * 74;
      svg.appendChild(svgFallbackNode("rect", {
        x: 36, y, width: 208, height: 44, rx: 8,
        fill: "var(--surface-raised)", stroke: "var(--border-strong)",
      }));
      svg.appendChild(svgFallbackNode("text", {
        x: 140, y: y + 26, "text-anchor": "middle",
        fill: "var(--text)", "font-size": "12.5",
      }, label));
      if (i < labels.length - 1) {
        svg.appendChild(svgFallbackNode("line", {
          x1: 140, y1: y + 44, x2: 140, y2: y + 70,
          stroke: "var(--accent)", "stroke-width": "1.8",
        }));
      }
    });
    return svg;
  }

  function syncCanvasHeaderButtons() {
    const showingVisual = canvasSource === "saved" || canvasSource === "turn";
    if (resetVisualBtn) resetVisualBtn.hidden = !showingVisual;
    if (restoreLastVisualBtn) {
      const canRestore = Boolean(latestSavedMeta && latestSavedMeta.id) && canvasSource === "default";
      restoreLastVisualBtn.hidden = !canRestore;
    }
  }

  function canvasSignature(item) {
    const id = item && (item.canvasId || item.id);
    if (!id) return "";
    const ver = item.currentVersion || item.version || 1;
    return `${id}:${ver}`;
  }

  function rememberSavedCanvas(artifact) {
    const id = artifact && (artifact.canvasId || artifact.id);
    if (!id) return;
    latestSavedMeta = { id, title: artifact.title || "Interactive canvas" };
    lastSeenCanvasSig = canvasSignature(artifact);
  }

  function stopCanvasSync() {
    if (!canvasSyncTimer) return;
    clearInterval(canvasSyncTimer);
    canvasSyncTimer = null;
  }

  function renderUnauthFallback() {
    if (!voiceMcpHost) return;
    stopCanvasSync();
    destroyActiveMcp();
    canvasSource = "unauth";
    latestSavedMeta = null;
    lastSeenCanvasSig = null;
    setCanvasHeadline("Interactive canvas");
    syncCanvasHeaderButtons();
    const wrap = document.createElement("div");
    wrap.className = "unauth-canvas-fallback";
    const note = document.createElement("p");
    note.className = "unauth-canvas-note";
    note.textContent = "Unlock workspace above to mount the live sandboxed MCP App.";
    wrap.append(buildUnauthFlowSvg(), note);
    voiceMcpHost.textContent = "";
    voiceMcpHost.appendChild(wrap);
  }

  function handleMountError(err) {
    if (err && err.status === 401) {
      renderUnauthFallback();
      return;
    }
    setAlert((err && err.message) || "Unable to mount MCP App.", "error");
  }

  function mountVoiceArtifact(artifact, source = "turn") {
    if (!voiceMcpHost || !window.KipinaMcpHost) return;
    destroyActiveMcp();
    canvasSource = source;
    const resourceUri = resolveResourceUri(artifact);
    const payload = Object.assign({}, artifact, { resourceUri });
    setCanvasHeadline(payload.title || "Interactive canvas");
    syncCanvasHeaderButtons();
    activeVoiceMcp = window.KipinaMcpHost.mount(voiceMcpHost, {
      resourceUri,
      artifact: payload,
      onCommand: (_tool, data, ok) => {
        if (ok) setAlert(data.message || "Canvas command saved.", "ok");
      },
      onError: handleMountError,
    });
  }

  function maybeAutoMountCanvas(data) {
    const visual = data && (data.canvas || data.presentation);
    if (!visual || !visual.content) return;
    rememberSavedCanvas(visual);
    mountVoiceArtifact(visual, "turn");
  }

  async function fetchJsonOrUnauth(url) {
    const res = await apiFetch(url);
    if (res.status === 401) return { unauth: true, data: null };
    if (!res.ok) return { unauth: false, data: null };
    return { unauth: false, data: await res.json().catch(() => null) };
  }

  function firstCanvas(list) {
    const items = list.data ? list.data.canvases : null;
    if (!Array.isArray(items) || !items.length) return null;
    return items[0];
  }

  function hasValidContent(detail) {
    if (!detail.data) return false;
    return Boolean(detail.data.content);
  }

  function canPollCanvasSync() {
    if (document.hidden || canvasSyncInFlight) return false;
    return canvasSource !== "unauth";
  }

  function isNewCanvas(latest, signature) {
    if (!latest || !latest.id) return false;
    return signature !== lastSeenCanvasSig;
  }

  function applyLatestMeta(latest) {
    latestSavedMeta = latest && latest.id ? { id: latest.id, title: latest.title || "Interactive canvas" } : null;
    lastSeenCanvasSig = canvasSignature(latest);
    syncCanvasHeaderButtons();
  }

  async function mountSyncedCanvas(latest, signature) {
    const detail = await fetchJsonOrUnauth(`/api/canvas/${encodeURIComponent(latest.id)}`);
    if (detail.unauth) return renderUnauthFallback();
    if (!hasValidContent(detail)) return;
    if (lastSeenCanvasSig === signature) return;
    latestSavedMeta = { id: latest.id, title: latest.title || "Interactive canvas" };
    lastSeenCanvasSig = signature;
    mountVoiceArtifact(detail.data, "saved");
  }

  async function checkLatestCanvas() {
    const list = await fetchJsonOrUnauth("/api/canvas");
    if (list.unauth) return renderUnauthFallback();
    const latest = firstCanvas(list);
    if (lastSeenCanvasSig === null) return applyLatestMeta(latest);
    const sig = canvasSignature(latest);
    if (isNewCanvas(latest, sig)) await mountSyncedCanvas(latest, sig);
  }

  async function pollCanvasSync() {
    if (!canPollCanvasSync()) return;
    canvasSyncInFlight = true;
    try {
      await checkLatestCanvas();
    } catch (_err) {
      // Quietly ignore transient background sync failures.
    } finally {
      canvasSyncInFlight = false;
    }
  }

  function shouldStartCanvasSync() {
    if (canvasSyncTimer || !voiceMcpHost) return false;
    return canvasSource !== "unauth";
  }

  function startCanvasSync() {
    if (!shouldStartCanvasSync()) return;
    canvasSyncTimer = setInterval(pollCanvasSync, CANVAS_SYNC_MS);
  }

  async function refreshLatestSavedMeta() {
    try {
      const list = await fetchJsonOrUnauth("/api/canvas");
      if (list.unauth) {
        renderUnauthFallback();
        return;
      }
      applyLatestMeta(firstCanvas(list));
      startCanvasSync();
    } catch (_err) {
      syncCanvasHeaderButtons();
      startCanvasSync();
    }
  }

  function applySavedVisualResult(detail) {
    if (detail.unauth) return renderUnauthFallback();
    if (detail.data && detail.data.content) {
      rememberSavedCanvas(detail.data);
      mountVoiceArtifact(detail.data, "saved");
    } else {
      setAlert("Saved visual could not be loaded.", "error");
    }
  }

  async function restoreLastVisual() {
    const id = latestSavedMeta && latestSavedMeta.id;
    if (!id) return;
    try {
      applySavedVisualResult(await fetchJsonOrUnauth(`/api/canvas/${encodeURIComponent(id)}`));
    } catch (err) {
      setAlert(err?.message || "Unable to load saved visual.", "error");
    }
  }

  function hydrateMainCanvas() {
    if (!voiceMcpHost) return Promise.resolve();
    if (canvasSource === "none" || canvasSource === "unauth") {
      mountVoiceArtifact(DEFAULT_FLOW_ARTIFACT, "default");
    }
    return refreshLatestSavedMeta();
  }

  function resetVoiceCanvas() {
    mountVoiceArtifact(DEFAULT_FLOW_ARTIFACT, "default");
  }

  if (restoreLastVisualBtn) restoreLastVisualBtn.onclick = restoreLastVisual;
  if (resetVisualBtn) resetVisualBtn.onclick = resetVoiceCanvas;

  initTheme();
  initAuthBanner(() => {
    setAlert("Unlocked.", "ok");
    hydrateOnAuth();
  });
  hydrateOnAuth();
})();
