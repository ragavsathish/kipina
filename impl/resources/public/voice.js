(() => {
  const { initTheme, initAuthBanner, apiFetch, esc, createWavRecorder, playSpeech, stopSpeech } = window.Kipina;
  const recorder = createWavRecorder();
  let recording = false;
  let sessionId = null;
  let conversationId = null;
  let selectedFilter = "voxlock";
  let readiness = {};
  let lastFilterMetrics = null;

  const el = (id) => document.getElementById(id);
  const phaseLabel = el("phaseLabel");
  const phaseDot = el("phaseDot");
  const pulseOrb = el("pulseOrb");
  const micBtn = el("mic");
  const stopBtn = el("stopVoiceBtn");
  const dockHeadline = el("dockHeadline");
  const voiceAlert = el("voiceAlert");
  const heardText = el("heardText");
  const replyText = el("replyText");
  const filesUsed = el("filesUsed");
  const voiceFlow = el("voiceFlow");
  const liveExchange = el("liveExchange");
  const filterSelect = el("inputFilterSelect");
  const filterBadge = el("filterReadinessBadge");
  const diagList = el("diagnosticsList");

  const FILTER_LABELS = { voxlock: "VoxLock", rnnoise: "RNNoise" };

  async function postJson(url, body) {
    const res = await apiFetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    return { res, json: await res.json() };
  }

  function dotKindForPhase(phase) {
    if (phase === "LISTENING") return " danger";
    if (phase === "THINKING") return " warn";
    return "";
  }

  function setPhase(phase, headline) {
    phaseLabel.textContent = phase;
    dockHeadline.textContent = headline;
    pulseOrb.classList.toggle("listening", phase === "LISTENING");
    phaseDot.className = "status-dot" + dotKindForPhase(phase);
    el("nodeVoice").classList.toggle("active", phase === "LISTENING");
    el("nodeCore").classList.toggle("active", phase === "THINKING");
    el("nodeReply").classList.toggle("active", phase === "SPEAKING");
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
    try {
      await loadDiagnostics();
    } catch (_err) {
      // Auth banner handles unauthenticated state without requesting mic access.
    }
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

  function renderExchange(data, fallbackTranscript) {
    voiceFlow.style.display = "none";
    liveExchange.style.display = "flex";
    heardText.textContent = data.transcript || fallbackTranscript;
    replyText.textContent = data.reply || "";
    const files = data.filesUsed || [];
    filesUsed.innerHTML = files.length
      ? "Cited files: " + files.map((f) => `<span class="badge">${esc(f)}</span>`).join(" ")
      : "Cited files: none";
  }

  async function submitTranscript(transcript) {
    const sid = await ensureVoiceSession();
    const { res, json } = await postJson(`/api/voice/${encodeURIComponent(sid)}/turns`, { transcript });
    if (!res.ok) throw new Error(json.error || "Spoken turn refused.");
    renderExchange(json, transcript);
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

  function transcribeHeaders() {
    const headers = {
      "Content-Type": "audio/wav",
      "X-Voice-Input-Filter": selectedFilter,
    };
    if (sessionId) headers["X-Voice-Session-Id"] = sessionId;
    return headers;
  }

  function extractTranscript(res, json) {
    if (!res.ok) throw new Error(json.error || "Parakeet transcription broker unavailable.");
    const transcript = (json.text || "").trim();
    if (!transcript) throw new Error("No speech detected in audio.");
    return transcript;
  }

  async function transcribeAudio(wavBlob) {
    const res = await apiFetch("/api/voice/transcribe", {
      method: "POST",
      headers: transcribeHeaders(),
      body: wavBlob,
    });
    const json = await res.json();
    const transcript = extractTranscript(res, json);
    captureFilterMetrics(json.filterMetrics);
    const usedFilter = json.inputFilter || selectedFilter;
    setAlert(`Parakeet (${json.model}, ${usedFilter}) transcribed cleanly.`, "ok");
    return transcript;
  }

  async function speakReply(reply) {
    if (!reply) {
      setPhase("READY", "Start when you are ready");
      return;
    }
    setPhase("SPEAKING", "Speaking reply with Kokoro...");
    try {
      const audio = await playSpeech(reply);
      audio.onended = () => setPhase("READY", "Start when you are ready");
    } catch (_err) {
      setPhase("READY", "Reply ready (Kokoro speech unavailable)");
    }
  }

  async function beginRecording() {
    stopSpeech();
    setAlert("");
    try {
      await ensureVoiceSession();
      await recorder.start();
      recording = true;
      micBtn.textContent = "Finish speaking";
      setPhase("LISTENING", "Listening — click Finish speaking to transcribe");
    } catch (err) {
      setAlert(err.message || "Microphone unavailable.", "error");
      setPhase("READY", "Start when you are ready");
    }
  }

  async function finishVoiceTurn() {
    recording = false;
    micBtn.textContent = "Start voice";
    setPhase("THINKING", "Transcribing with Apple Silicon Parakeet...");
    try {
      const transcript = await transcribeAudio(recorder.stop());
      const reply = await submitTranscript(transcript);
      await speakReply(reply);
    } catch (err) {
      setAlert(err.message || "Voice turn failed.", "error");
      setPhase("READY", "Start when you are ready");
    }
  }

  micBtn.onclick = () => (recording ? finishVoiceTurn() : beginRecording());

  stopBtn.onclick = async () => {
    stopSpeech();
    if (recording) {
      recording = false;
      try { recorder.stop(); } catch (_e) {}
      micBtn.textContent = "Start voice";
    }
    if (sessionId) {
      await postJson(`/api/voice/${encodeURIComponent(sessionId)}/barge-in`, {});
    }
    setPhase("READY", "Stopped — ready when you are");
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
    setPhase("READY", "Session stopped");
    await hydrateOnAuth();
    return `Stopped voice session ${sid}.`;
  });

  bindToolForm("readVoiceDiagnostics", async () => {
    await loadVoiceFeatures();
    const count = await loadDiagnostics();
    return `Loaded ${count} audio diagnostic summaries.`;
  });

  initTheme();
  initAuthBanner(() => {
    setAlert("Unlocked.", "ok");
    hydrateOnAuth();
  });
  hydrateOnAuth();
})();
