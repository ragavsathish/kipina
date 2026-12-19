(() => {
  const { initTheme, initAuthBanner, apiFetch, esc, createWavRecorder, playSpeech, stopSpeech } = window.Kipina;
  const recorder = createWavRecorder();
  let recording = false;
  let sessionId = null;
  let conversationId = null;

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

  function syncForms() {
    document.querySelector("#startVoiceSession [name=conversationId]").value = conversationId || "";
    document.querySelector("#submitSpokenTurn [name=voiceSessionId]").value = sessionId || "";
    document.querySelector("#stopVoiceSession [name=voiceSessionId]").value = sessionId || "";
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
    const input = document.querySelector("#startVoiceSession [name=contextId]");
    const ctx = input ? input.value.trim() : "";
    return ctx ? { contextId: ctx } : {};
  }

  async function ensureVoiceSession() {
    if (sessionId) return sessionId;
    const convId = await resolveConversationId();
    const { res, json } = await postJson(`/api/conversations/${encodeURIComponent(convId)}/voice`, voiceSessionPayload());
    if (!res.ok) throw new Error(json.error || "Unable to start voice session.");
    sessionId = json.voiceSessionId || json.id;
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

  async function transcribeAudio(wavBlob) {
    const res = await apiFetch("/api/voice/transcribe", {
      method: "POST",
      headers: { "Content-Type": "audio/wav" },
      body: wavBlob,
    });
    const json = await res.json();
    if (!res.ok) throw new Error(json.error || "Parakeet transcription broker unavailable.");
    const transcript = (json.text || "").trim();
    if (!transcript) throw new Error("No speech detected in audio.");
    setAlert(`Parakeet (${json.model}) transcribed cleanly.`, "ok");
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

  bindToolForm("startVoiceSession", async (f) => {
    conversationId = f.conversationId.value.trim();
    sessionId = null;
    await ensureVoiceSession();
    return `Started session ${sessionId}`;
  });

  bindToolForm("submitSpokenTurn", async (f) => {
    sessionId = f.voiceSessionId.value.trim() || sessionId;
    await submitTranscript(f.transcript.value);
    return "Spoken turn recorded.";
  });

  bindToolForm("stopVoiceSession", async (f) => {
    const sid = f.voiceSessionId.value.trim() || sessionId;
    const { res, json } = await postJson(`/api/voice/${encodeURIComponent(sid)}/stop`, {
      reason: f.reason.value || "user-stop",
    });
    if (!res.ok) return json.error || "Unable to stop voice session.";
    sessionId = null;
    syncForms();
    setPhase("READY", "Session stopped");
    return "Voice session stopped.";
  });

  initTheme();
  initAuthBanner(() => setAlert("Unlocked.", "ok"));
})();
