/* Voice DOM projection and event wiring built on pure KipinaVoiceState + KipinaVoiceIO */
(() => {
  const S = window.KipinaVoiceState;
  const IO = window.KipinaVoiceIO;
  const { initTheme, initAuthBanner, esc } = window.Kipina;

  const el = (id) => document.getElementById(id);
  const dom = {
    phaseLabel: el("phaseLabel"),
    phaseDot: el("phaseDot"),
    pulseOrb: el("pulseOrb"),
    micBtn: el("mic"),
    micLabel: el("micLabel"),
    muteBtn: el("muteVoiceBtn"),
    muteIcon: el("muteIcon"),
    muteLabel: el("muteLabel"),
    stopBtn: el("stopVoiceBtn"),
    dockHeadline: el("dockHeadline"),
    dockSub: el("dockSub"),
    voiceAlert: el("voiceAlert"),
    filesUsed: el("filesUsed"),
    canvasHeadline: el("canvasHeadline"),
    filterSelect: el("inputFilterSelect"),
    filterBadge: el("filterReadinessBadge"),
    diagList: el("diagnosticsList"),
    voiceActivity: el("voiceActivity"),
    streamStatusPill: el("streamStatusPill"),
    streamStatusDot: el("streamStatusDot"),
    streamStatusLabel: el("streamStatusLabel"),
    vadStatusPill: el("vadStatusPill"),
    micLevelMeter: el("micLevelMeter"),
    micLevelFill: el("micLevelFill"),
    micLevelPct: el("micLevelPct"),
    voiceMcpHost: el("voiceMcpHost"),
    restoreLastVisualBtn: el("restoreLastVisualBtn"),
    resetVisualBtn: el("resetVisualBtn"),
  };

  const MIC_ON_PATHS = '<rect x="9" y="2" width="6" height="12" rx="3"/><path d="M5 10a7 7 0 0 0 14 0"/><path d="M12 19v3"/>';
  const MIC_OFF_PATHS = '<line x1="2" y1="2" x2="22" y2="22"/><path d="M18.89 13.23A7.12 7.12 0 0 0 19 12v-2"/><path d="M5 10v2a7 7 0 0 0 12 5"/><path d="M15 9.34V5a3 3 0 0 0-5.68-1.33"/><path d="M9 9v3a3 3 0 0 0 5.12 2.12"/><line x1="12" y1="19" x2="12" y2="22"/>';

  let state = S.initialState();
  let streamWs = null;
  let activeMcp = null;
  let mountedArtifactRef = null;
  let sseConn = null;
  let detachReplyEnded = null;

  function canSendAudioChunk() {
    if (state.muted || !streamWs) return false;
    return streamWs.readyState === WebSocket.OPEN;
  }

  const pcmStreamer = IO.createPcmStreamer({
    onChunk: (buf) => { if (canSendAudioChunk()) streamWs.send(buf); },
    onLevel: (level) => dispatch({ type: "MIC_LEVEL", level }),
  });

  function dispatch(event) {
    const res = S.reduce(state, event, Date.now());
    state = res.state;
    render(state);
    res.effects.forEach(runEffect);
  }

  function setText(node, text) {
    if (node) node.textContent = text;
  }

  function setInputVal(selector, value) {
    const node = document.querySelector(selector);
    if (node) node.value = value;
  }

  function renderMuteControl(s) {
    if (dom.muteBtn) {
      dom.muteBtn.hidden = s.dockMode !== "connected";
      dom.muteBtn.setAttribute("aria-pressed", String(s.muted));
      dom.muteBtn.classList.toggle("muted", s.muted);
    }
    setText(dom.muteLabel, s.muted ? "Unmute" : "Mute");
    if (dom.muteIcon) dom.muteIcon.innerHTML = s.muted ? MIC_ON_PATHS : MIC_OFF_PATHS;
  }

  function renderDock(s) {
    const connected = s.dockMode === "connected";
    const starting = s.dockMode === "starting";
    const micCopy = starting ? "Starting…" : "Start voice";
    dom.micBtn.hidden = connected;
    dom.micBtn.disabled = starting;
    if (dom.micLabel) dom.micLabel.textContent = micCopy;
    else dom.micBtn.textContent = micCopy;
    renderMuteControl(s);
    if (dom.stopBtn) dom.stopBtn.hidden = !connected;
  }

  function streamPillPresent() {
    if (!dom.streamStatusPill || !dom.streamStatusDot) return false;
    return Boolean(dom.streamStatusLabel);
  }

  function renderStreamPill(streamStatus) {
    if (!streamPillPresent()) return;
    const kind = streamStatus.kind;
    dom.streamStatusLabel.textContent = streamStatus.label;
    dom.streamStatusDot.className = "status-dot" + (kind === "ready" ? "" : ` ${kind}`);
    dom.streamStatusPill.className = "activity-pill" + (kind === "idle" ? "" : ` ${kind}`);
  }

  const VAD_COPY = {
    speaking: ["VAD: speaking", "activity-pill speaking"],
    "echo-guard": ["VAD: echo guard", "activity-pill warn"],
    quiet: ["VAD: quiet", "activity-pill"],
  };

  function renderVadAndMeter(s) {
    if (dom.vadStatusPill) {
      const [label, cls] = VAD_COPY[s.vadState] || VAD_COPY.quiet;
      dom.vadStatusPill.textContent = label;
      dom.vadStatusPill.className = cls;
    }
    if (!dom.micLevelMeter) return;
    dom.micLevelMeter.setAttribute("aria-valuenow", String(s.micLevelPct));
    if (dom.micLevelFill) dom.micLevelFill.style.width = `${s.micLevelPct}%`;
    setText(dom.micLevelPct, `${s.micLevelPct}%`);
  }

  function activityVisible(s) {
    if (s.streaming || S.isActivePhase(s.phase)) return true;
    return s.streamStatus.kind !== "idle";
  }

  function renderActivity(s) {
    if (dom.voiceActivity) {
      const show = activityVisible(s);
      dom.voiceActivity.hidden = !show;
      dom.voiceActivity.classList.toggle("active", show);
    }
    renderStreamPill(s.streamStatus);
    renderVadAndMeter(s);
  }

  function badgeView(label, isReady) {
    if (isReady === true) return [`${label} · READY`, "filter-badge ready"];
    if (isReady === false) return [`${label} · UNREADY`, "filter-badge unready"];
    return [`${label} · UNKNOWN`, "filter-badge"];
  }

  function renderFilterAndForms(s) {
    const label = S.FILTER_LABELS[s.selectedFilter] || s.selectedFilter;
    if (dom.filterBadge) {
      const [text, cls] = badgeView(label, s.readiness[s.selectedFilter]);
      dom.filterBadge.textContent = text;
      dom.filterBadge.className = cls;
    }
    if (dom.filterSelect && S.isSupportedFilter(s.selectedFilter)) dom.filterSelect.value = s.selectedFilter;
    setInputVal("#startVoiceSession [name=conversationId]", s.conversationId || "");
    setInputVal("#startVoiceSession [name=inputFilter]", s.selectedFilter);
    setInputVal("#submitSpokenTurn [name=voiceSessionId]", s.sessionId || "");
    setInputVal("#stopVoiceSession [name=voiceSessionId]", s.sessionId || "");
  }

  function formatMetric(label, val, unit) {
    if (typeof val !== "number" || !Number.isFinite(val)) return "";
    return `<span>${label}: ${esc(Math.round(val * 100) / 100)}${unit}</span>`;
  }

  function renderDiagnosticRow(item) {
    const filter = S.FILTER_LABELS[item.inputFilter] || item.inputFilter || "unknown";
    const shortId = String(item.voiceSessionId || "").slice(0, 8);
    const metrics = [
      `<span>Duration: ${esc(item.durationMs ?? 0)} ms</span>`,
      `<span>Dropped: ${esc(item.droppedChunks ?? 0)}</span>`,
      formatMetric("Latency", item.latencyMs, " ms"),
      formatMetric("Suppression", item.suppressionDb, " dB"),
    ].filter(Boolean).join("");
    return `<div class="diag-row"><div><strong>${esc(filter)}</strong> · <span style="color:var(--text-muted)">${esc(shortId)}</span></div><div class="diag-meta">${metrics}</div></div>`;
  }

  function renderDiagnostics(s) {
    if (!dom.diagList) return;
    dom.diagList.innerHTML = s.diagnostics.length
      ? s.diagnostics.map(renderDiagnosticRow).join("")
      : `<div class="rail-empty">No audio diagnostics recorded yet.</div>`;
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
    ["Voice", "Kipinä", "Waiting for response"].forEach((label, i) => {
      const y = 14 + i * 74;
      svg.appendChild(svgFallbackNode("rect", {
        x: 36, y, width: 208, height: 44, rx: 8,
        fill: "var(--surface-raised)", stroke: "var(--border-strong)",
      }));
      svg.appendChild(svgFallbackNode("text", {
        x: 140, y: y + 26, "text-anchor": "middle",
        fill: "var(--text)", "font-size": "12.5",
      }, label));
      if (i < 2) {
        svg.appendChild(svgFallbackNode("line", {
          x1: 140, y1: y + 44, x2: 140, y2: y + 70,
          stroke: "var(--accent)", "stroke-width": "1.8",
        }));
      }
    });
    return svg;
  }

  function destroyMcp() {
    if (activeMcp) {
      activeMcp.destroy();
      activeMcp = null;
    }
    mountedArtifactRef = null;
  }

  function mountFallbackStage() {
    if (sseConn) { sseConn.close(); sseConn = null; }
    destroyMcp();
    const wrap = document.createElement("div");
    wrap.className = "unauth-canvas-fallback";
    const note = document.createElement("p");
    note.className = "unauth-canvas-note";
    note.textContent = "Unlock workspace above to mount the live sandboxed MCP App.";
    wrap.append(buildUnauthFlowSvg(), note);
    dom.voiceMcpHost.textContent = "";
    dom.voiceMcpHost.appendChild(wrap);
  }

  function shouldMountArtifact(artifact) {
    if (!artifact || !window.KipinaMcpHost) return false;
    return artifact !== mountedArtifactRef;
  }

  function mountStageArtifact(artifact) {
    destroyMcp();
    mountedArtifactRef = artifact;
    activeMcp = window.KipinaMcpHost.mount(dom.voiceMcpHost, {
      resourceUri: artifact.resourceUri,
      artifact,
      onCommand: (_tool, data, ok) => {
        if (ok) dispatch({ type: "ALERT_SET", message: data.message || "Canvas command saved.", kind: "ok" });
      },
      onError: (err) => {
        if (err && err.status === 401) dispatch({ type: "CANVAS_UNAUTH" });
        else dispatch({ type: "ALERT_SET", message: (err && err.message) || "Unable to mount MCP App.", kind: "error" });
      },
    });
  }

  function renderCanvas(s) {
    if (dom.resetVisualBtn) dom.resetVisualBtn.hidden = !S.shouldShowResetVisual(s);
    if (dom.restoreLastVisualBtn) dom.restoreLastVisualBtn.hidden = !S.canRestoreLastVisual(s);
    setText(dom.canvasHeadline, (s.activeArtifact && s.activeArtifact.title) || "Interactive canvas");
    if (!dom.voiceMcpHost) return;
    if (s.canvasSource === "unauth") mountFallbackStage();
    else if (shouldMountArtifact(s.activeArtifact)) mountStageArtifact(s.activeArtifact);
  }

  function renderPhaseChrome(s) {
    const [headline, sub] = S.phaseCopy(s);
    setText(dom.phaseLabel, s.phase);
    setText(dom.dockHeadline, headline);
    setText(dom.dockSub, sub);
    if (dom.phaseDot) dom.phaseDot.className = "status-dot" + S.dotKindForPhase(s.phase);
    if (!dom.pulseOrb) return;
    dom.pulseOrb.classList.toggle("listening", s.phase === "LISTENING");
    dom.pulseOrb.classList.toggle("thinking", s.phase === "THINKING");
    dom.pulseOrb.classList.toggle("speaking", s.phase === "SPEAKING");
    dom.pulseOrb.classList.toggle("muted", s.phase === "MUTED");
    dom.pulseOrb.classList.toggle("active", S.ANIM_PHASES.has(s.phase));
  }

  function renderMeta(s) {
    if (dom.voiceAlert) {
      dom.voiceAlert.textContent = s.alert.message;
      dom.voiceAlert.className = "alert-msg" + (s.alert.kind ? ` ${s.alert.kind}` : "");
    }
    if (!dom.filesUsed) return;
    dom.filesUsed.innerHTML = s.filesUsed.length
      ? "Cited files: " + s.filesUsed.map((f) => `<span class="badge">${esc(f)}</span>`).join(" ")
      : "";
  }

  function render(s) {
    renderPhaseChrome(s);
    renderMeta(s);
    renderDock(s);
    renderActivity(s);
    renderFilterAndForms(s);
    renderDiagnostics(s);
    renderCanvas(s);
  }

  function clearReplyEnded() {
    if (detachReplyEnded) {
      detachReplyEnded();
      detachReplyEnded = null;
    }
  }

  function attachReplyEnded(audio) {
    clearReplyEnded();
    dispatch({ type: "PLAYBACK_STARTED", startedAt: Date.now() });
    const onEnded = () => {
      detachReplyEnded = null;
      dispatch({ type: "PLAYBACK_ENDED" });
    };
    audio.addEventListener("ended", onEnded, { once: true });
    detachReplyEnded = () => audio.removeEventListener("ended", onEnded);
  }

  async function speakReply(reply) {
    dispatch({ type: "SPEAK_BEGIN" });
    try {
      const audio = await IO.playSpeech(reply, { onStart: attachReplyEnded });
      if (!audio) clearReplyEnded();
    } catch (err) {
      clearReplyEnded();
      const detail = err?.name === "NotAllowedError"
        ? "Browser blocked audio playback — click Start voice to re-enable replies."
        : (err?.message || "Kokoro speech playback failed.");
      dispatch({ type: "PLAYBACK_FAILED", message: `Reply ready, but audio playback failed: ${detail}` });
    }
  }

  async function ensureVoiceSession() {
    if (state.sessionId) return state.sessionId;
    const convId = await IO.resolveConversationId(state.conversationId);
    const ctxInput = document.querySelector("#startVoiceSession [name=contextId]");
    const filterInput = document.querySelector("#startVoiceSession [name=inputFilter]");
    const payload = {};
    if (ctxInput && ctxInput.value.trim()) payload.contextId = ctxInput.value.trim();
    const chosen = (filterInput && filterInput.value.trim()) || state.selectedFilter;
    if (chosen) payload.inputFilter = chosen;
    const json = await IO.startVoiceSession(convId, payload);
    const sid = json.voiceSessionId || json.id;
    dispatch({ type: "SESSION_STARTED", sessionId: sid, conversationId: convId, inputFilter: json.inputFilter });
    return sid;
  }

  async function submitTranscript(text) {
    try {
      const sid = await ensureVoiceSession();
      const { res, json } = await IO.submitSpokenTurn(sid, text);
      if (!res.ok) {
        const msg = S.formatTurnError(json);
        dispatch({ type: "TURN_FAILED", message: msg });
        throw new Error(msg);
      }
      dispatch({ type: "TURN_SUCCEEDED", data: json });
      return json;
    } catch (err) {
      dispatch({ type: "TURN_FAILED", message: err.message || "Voice turn failed." });
      throw err;
    }
  }

  async function fetchAndMountCanvas(canvasId) {
    const detail = await IO.fetchCanvasDetail(canvasId);
    if (detail.unauth) return dispatch({ type: "CANVAS_UNAUTH" });
    if (detail.data && detail.data.content) {
      dispatch({ type: "CANVAS_MOUNTED", artifact: detail.data, source: "saved", remember: true });
    } else {
      dispatch({ type: "ALERT_SET", message: "Saved visual could not be loaded.", kind: "error" });
    }
  }

  const EFFECTS = {
    STOP_SPEECH: () => { clearReplyEnded(); IO.stopSpeech(); },
    SEND_BARGE_IN: (ef) => { void IO.sendBargeIn(ef.sessionId); },
    SUBMIT_TRANSCRIPT: (ef) => { void submitTranscript(ef.text).catch(() => {}); },
    SPEAK_REPLY: (ef) => { void speakReply(ef.reply); },
    FETCH_CANVAS_DETAIL: (ef) => { void fetchAndMountCanvas(ef.canvasId); },
  };

  function runEffect(effect) {
    const fn = effect && EFFECTS[effect.type];
    if (fn) fn(effect);
  }

  function stopLocalStream() {
    const ws = streamWs;
    streamWs = null;
    try { pcmStreamer.stop(); } catch (_e) {}
    if (ws && ws.readyState < WebSocket.CLOSING) ws.close();
    dispatch({ type: "STREAM_CLOSED" });
  }

  function handleTranscriptFrame(msg) {
    const text = (msg.text || "").trim();
    if (!text) dispatch({ type: "TRANSCRIPT_EMPTY", filterMetrics: msg.filterMetrics });
    else dispatch({ type: "TRANSCRIPT_RECEIVED", text, model: msg.model, inputFilter: msg.inputFilter, filterMetrics: msg.filterMetrics });
  }

  const STREAM_MSG_HANDLERS = {
    ready: () => dispatch({ type: "STREAM_STATUS", label: "Stream ready", kind: "ready" }),
    vad: (msg) => {
      if (msg.state === "speaking") dispatch({ type: "VAD_SPEAKING" });
      else if (msg.state === "quiet") dispatch({ type: "VAD_QUIET" });
    },
    turn_complete: () => dispatch({ type: "TURN_COMPLETE" }),
    transcript_empty: (msg) => dispatch({ type: "TRANSCRIPT_EMPTY", filterMetrics: msg.filterMetrics }),
    transcript: handleTranscriptFrame,
    error: (msg) => dispatch({ type: "STREAM_ERROR", message: msg.error }),
  };

  function handleStreamMessage(raw) {
    let msg;
    try { msg = JSON.parse(raw); } catch (_e) { return; }
    const handler = msg && STREAM_MSG_HANDLERS[msg.type];
    if (handler) handler(msg);
  }

  async function beginHandsFreeStream() {
    clearReplyEnded();
    IO.stopSpeech();
    IO.unlockAudio();
    dispatch({ type: "STREAM_STARTING" });
    try {
      const sid = await ensureVoiceSession();
      streamWs = await IO.openVoiceSocket({
        sessionId: sid,
        inputFilter: state.selectedFilter,
        onMessage: handleStreamMessage,
        onError: () => dispatch({ type: "STREAM_ERROR", message: "Voice stream connection interrupted." }),
        onClose: (ws) => { if (streamWs === ws) stopLocalStream(); },
      });
      await pcmStreamer.start();
      dispatch({ type: "STREAM_CONNECTED" });
    } catch (err) {
      stopLocalStream();
      dispatch({ type: "ALERT_SET", message: err.message || "Microphone or stream unavailable.", kind: "error" });
    }
  }

  function startSseSubscription() {
    if (sseConn) sseConn.close();
    sseConn = IO.connectEvents({
      onCanvasEvent: (ev) => dispatch({ type: "CANVAS_SSE_EVENT", ...ev }),
      onUnauth: () => dispatch({ type: "CANVAS_UNAUTH" }),
    });
  }

  async function hydrateCanvas() {
    if (!dom.voiceMcpHost) return;
    if (state.canvasSource === "none" || state.canvasSource === "unauth") {
      dispatch({ type: "CANVAS_MOUNTED", artifact: S.DEFAULT_FLOW_ARTIFACT, source: "default", remember: false });
    }
    const meta = await IO.fetchLatestCanvasMeta().catch(() => ({ unauth: false, latest: null }));
    if (meta.unauth) {
      dispatch({ type: "CANVAS_UNAUTH" });
      return;
    }
    dispatch({ type: "CANVAS_META_UPDATED", latest: meta.latest });
    startSseSubscription();
  }

  async function hydrateOnAuth() {
    const af = await IO.fetchFeatures().catch(() => null);
    dispatch(af ? { type: "FEATURES_LOADED", audioFilter: af } : { type: "FEATURES_FAILED" });
    try {
      dispatch({ type: "DIAGNOSTICS_LOADED", items: await IO.fetchDiagnostics() });
    } catch (_err) {
      // Unauthenticated before unlock.
    }
    await hydrateCanvas();
  }

  function bindToolForm(formId, handler) {
    const form = el(formId);
    if (!form) return;
    form.onsubmit = async (e) => {
      e.preventDefault();
      const alertEl = form.querySelector("[role=alert]");
      try {
        alertEl.textContent = await handler(form);
      } catch (err) {
        alertEl.textContent = err.message || "Action failed.";
      }
    };
  }

  dom.micBtn.onclick = () => { if (!state.streaming) void beginHandsFreeStream(); };
  if (dom.muteBtn) dom.muteBtn.onclick = () => dispatch({ type: "MUTE_TOGGLED" });
  if (dom.stopBtn) {
    dom.stopBtn.onclick = async () => {
      clearReplyEnded();
      IO.stopSpeech();
      stopLocalStream();
      const sid = state.sessionId;
      if (!sid) return;
      const { res, json } = await IO.stopVoiceSession(sid, S.formatStopPayload(state, sid, "user-stop"));
      if (!res.ok) dispatch({ type: "ALERT_SET", message: json.error || "Unable to stop voice session.", kind: "error" });
      else {
        dispatch({ type: "SESSION_STOPPED", sessionId: sid });
        await hydrateOnAuth();
      }
    };
  }
  if (dom.filterSelect) dom.filterSelect.onchange = () => dispatch({ type: "FILTER_CHANGED", filter: dom.filterSelect.value });
  const formFilterInput = document.querySelector("#startVoiceSession [name=inputFilter]");
  if (formFilterInput) formFilterInput.onchange = () => dispatch({ type: "FILTER_CHANGED", filter: formFilterInput.value.trim() });
  if (dom.restoreLastVisualBtn) {
    dom.restoreLastVisualBtn.onclick = () => {
      if (state.latestSavedMeta && state.latestSavedMeta.id) void fetchAndMountCanvas(state.latestSavedMeta.id);
    };
  }
  if (dom.resetVisualBtn) {
    dom.resetVisualBtn.onclick = () => dispatch({ type: "CANVAS_MOUNTED", artifact: S.DEFAULT_FLOW_ARTIFACT, source: "default", remember: false });
  }

  bindToolForm("startVoiceSession", async (f) => {
    dispatch({ type: "CONVERSATION_SET", conversationId: f.conversationId.value.trim() });
    dispatch({ type: "FILTER_CHANGED", filter: f.inputFilter.value.trim() || state.selectedFilter });
    dispatch({ type: "SESSION_STOPPED", sessionId: state.sessionId });
    const sid = await ensureVoiceSession();
    return `Voice session ${sid} listening on ${state.conversationId}.`;
  });
  bindToolForm("submitSpokenTurn", async (f) => {
    if (f.voiceSessionId.value.trim()) {
      dispatch({ type: "SESSION_STARTED", sessionId: f.voiceSessionId.value.trim(), conversationId: state.conversationId });
    }
    await submitTranscript(f.transcript.value);
    return "Spoken turn recorded.";
  });
  bindToolForm("stopVoiceSession", async (f) => {
    const sid = f.voiceSessionId.value.trim() || state.sessionId;
    const { res, json } = await IO.stopVoiceSession(sid, S.formatStopPayload(state, sid, f.reason.value));
    if (!res.ok) return json.error || "Unable to stop voice session.";
    dispatch({ type: "SESSION_STOPPED", sessionId: sid });
    await hydrateOnAuth();
    return `Stopped voice session ${sid}.`;
  });
  bindToolForm("readVoiceDiagnostics", async () => {
    const af = await IO.fetchFeatures().catch(() => null);
    if (af) dispatch({ type: "FEATURES_LOADED", audioFilter: af });
    const items = await IO.fetchDiagnostics();
    dispatch({ type: "DIAGNOSTICS_LOADED", items });
    return `Loaded ${items.length} audio diagnostic summaries.`;
  });

  render(state);
  initTheme();
  initAuthBanner(() => {
    dispatch({ type: "ALERT_SET", message: "Unlocked.", kind: "ok" });
    void hydrateOnAuth();
  });
  void hydrateOnAuth();
})();
