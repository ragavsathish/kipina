(() => {
  const { initTheme, initAuthBanner, apiFetch, esc, createWavRecorder, playSpeech } = window.Kipina;
  const state = { conversations: [], tasks: [], activeId: null };
  let recording = false;
  const recorder = createWavRecorder();

  const el = (id) => document.getElementById(id);
  const convList = el("conversationList");
  const taskList = el("taskList");
  const taskCount = el("taskCount");
  const turnsEl = el("turns");
  const activeTitle = el("activeTitle");
  const activeInput = el("activeConversationId");
  const composerInput = el("composerInput");
  const composerAlert = el("composerAlert");
  const composerMicBtn = el("composerMicBtn");
  const filterSelect = el("workspaceFilterSelect");
  let selectedFilter = "voxlock";

  function setStatus(msg, kind = "") {
    composerAlert.textContent = msg || "";
    composerAlert.className = "alert-msg" + (kind ? ` ${kind}` : "");
  }

  async function postJson(url, body) {
    const res = await apiFetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    return { res, json: await res.json() };
  }

  function taskDotClass(status) {
    const map = { completed: "", done: "", failed: "danger", cancelled: "danger", waiting: "warn", queued: "warn" };
    return status in map ? map[status] : "info";
  }

  function renderConversations() {
    if (!state.conversations.length) {
      convList.innerHTML = `<div class="rail-empty">No conversations yet.</div>`;
      return;
    }
    convList.innerHTML = state.conversations.map((c) => {
      const count = (c.turns || []).length;
      const active = c.id === state.activeId ? "active" : "";
      const unit = count === 1 ? "message" : "messages";
      return `<button type="button" class="rail-item ${active}" data-conv="${esc(c.id)}">
        <span class="status-dot ${active ? "" : "info"}" style="margin-top:5px"></span>
        <div style="min-width:0">
          <div class="rail-item-title">${esc(c.title || "Conversation")}</div>
          <div class="rail-item-meta">${count} ${unit}</div>
        </div>
      </button>`;
    }).join("");
    convList.querySelectorAll("[data-conv]").forEach((btn) => {
      btn.onclick = () => selectConversation(btn.dataset.conv);
    });
  }

  function renderTasks() {
    taskCount.textContent = String(state.tasks.length);
    if (!state.tasks.length) {
      taskList.innerHTML = `<div class="rail-empty">No durable tasks admitted.</div>`;
      return;
    }
    taskList.innerHTML = state.tasks.slice().reverse().map((t) => `
      <button type="button" class="rail-item" data-task="${esc(t.id)}">
        <span class="status-dot ${taskDotClass(t.status)}" style="margin-top:5px"></span>
        <div style="min-width:0">
          <div class="rail-item-title">${esc((t.instruction || "Task").slice(0, 56))}</div>
          <div class="rail-item-meta">${esc(t.status || "queued")} · ${esc(t.workspace || "main")}</div>
        </div>
      </button>`).join("");
    taskList.querySelectorAll("[data-task]").forEach((btn) => {
      btn.onclick = () => openTaskDetail(btn.dataset.task);
    });
  }

  function renderSidebar() {
    renderConversations();
    renderTasks();
  }

  function renderTurnCard(turn, idx) {
    const role = turn.role === "owner" ? "owner" : "assistant";
    const label = role === "owner" ? "you" : "Kipinä";
    const mod = (turn.modality || "text").toUpperCase();
    const speakBtn = role === "assistant"
      ? `<div class="msg-actions"><button type="button" class="btn" style="height:26px;font-size:11px" data-speak="${idx}">Speak (Kokoro)</button></div>`
      : "";
    return `<article class="msg-row ${role}">
      <div class="msg-bubble">
        <div class="msg-meta"><span class="msg-sender">${label}</span><span class="mod-badge">${esc(mod)}</span></div>
        <div>${esc(turn.content)}</div>
        ${speakBtn}
      </div>
    </article>`;
  }

  async function speakTurnText(btn, text) {
    btn.disabled = true;
    try {
      setStatus("Synthesizing with Kokoro...", "ok");
      await playSpeech(text);
      setStatus("");
    } catch (err) {
      setStatus(err.message || "Speech synthesis unavailable", "error");
    } finally {
      btn.disabled = false;
    }
  }

  function bindSpeakButtons(turns) {
    turnsEl.querySelectorAll("[data-speak]").forEach((btn) => {
      btn.onclick = () => speakTurnText(btn, turns[Number(btn.dataset.speak)]?.content || "");
    });
  }

  function renderThread() {
    const conv = state.conversations.find((c) => c.id === state.activeId);
    if (!conv) {
      activeTitle.textContent = "Kipinä";
      activeInput.value = "";
      return;
    }
    activeTitle.textContent = conv.title || "Conversation";
    activeInput.value = conv.id;
    const turns = conv.turns || [];
    if (!turns.length) {
      turnsEl.innerHTML = `<div class="empty-hero">
        <h2>${esc(conv.title || "Conversation")}</h2>
        <p>Send a typed message below or click the microphone to transcribe locally with Parakeet.</p>
      </div>`;
      return;
    }
    turnsEl.innerHTML = turns.map(renderTurnCard).join("");
    bindSpeakButtons(turns);
    turnsEl.scrollTop = turnsEl.scrollHeight;
  }

  function selectConversation(id) {
    state.activeId = id;
    renderSidebar();
    renderThread();
  }

  async function loadVoiceFilterDefault() {
    try {
      const res = await apiFetch("/api/voice/features");
      if (!res.ok) return;
      const name = (await res.json()).audioFilter?.name;
      if (name === "voxlock" || name === "rnnoise") {
        selectedFilter = name;
        if (filterSelect) filterSelect.value = name;
      }
    } catch (_err) {
      // Optional sidecar metadata; ignore offline errors on workspace load.
    }
  }

  async function loadWorkspace() {
    const res = await apiFetch("/api/workspace");
    if (!res.ok) return;
    const data = await res.json();
    state.conversations = data.conversations || [];
    state.tasks = data.tasks || [];
    if (!state.activeId && state.conversations.length) {
      state.activeId = state.conversations[state.conversations.length - 1].id;
    }
    renderSidebar();
    renderThread();
    loadVoiceFilterDefault();
  }

  async function ensureActiveConversation(defaultTitle = "New session") {
    if (state.activeId) return state.activeId;
    const { res, json } = await postJson("/api/conversations", { title: defaultTitle });
    if (!res.ok) throw new Error("Unable to create conversation");
    state.conversations.push(json);
    state.activeId = json.id;
    renderSidebar();
    renderThread();
    return json.id;
  }

  function renderAuditItems(audit) {
    if (!audit.length) return "<span class='rail-empty'>No events</span>";
    return audit.map((a) => `<div class="badge">${esc(a.phase)}: ${esc(a.data || "")}</div>`).join("");
  }

  function isCancellable(task) {
    return Boolean(task && !["cancelled", "completed", "done"].includes(task.status));
  }

  async function openTaskDetail(taskId) {
    const modal = el("taskDetailModal");
    const task = state.tasks.find((t) => t.id === taskId);
    el("taskDetailTitle").textContent = task ? `Task · ${task.status}` : "Task";
    const auditRes = await apiFetch(`/api/tasks/${encodeURIComponent(taskId)}/audit`);
    const audit = auditRes.ok ? (await auditRes.json()).audit || [] : [];
    const cancelBtn = isCancellable(task)
      ? `<button type="button" class="btn danger" id="cancelTaskBtn" style="margin-top:12px">Cancel task</button>`
      : "";
    el("taskDetailBody").innerHTML = `<p style="margin-top:0">${esc(task?.instruction || "")}</p>
      <div class="rail-heading" style="padding-left:0">Audit trail (${audit.length})</div>
      <div style="display:flex;flex-direction:column;gap:6px">${renderAuditItems(audit)}</div>
      ${cancelBtn}`;
    const btn = el("cancelTaskBtn");
    if (btn) {
      btn.onclick = async () => {
        await postJson(`/api/tasks/${encodeURIComponent(taskId)}/cancel`, {});
        modal.close();
        loadWorkspace();
      };
    }
    modal.showModal();
  }

  function bindModalSubmit({ formId, modalId, url, getPayload, fallbackError, onSuccess }) {
    el(formId).onsubmit = async (e) => {
      e.preventDefault();
      const form = e.currentTarget;
      const { res, json } = await postJson(url, getPayload(form));
      if (!res.ok) {
        form.querySelector("[role=alert]").textContent = json.error || fallbackError;
        return;
      }
      form.reset();
      el(modalId).close();
      if (onSuccess) onSuccess(json);
      await loadWorkspace();
    };
  }

  bindModalSubmit({
    formId: "startConversation",
    modalId: "newSessionModal",
    url: "/api/conversations",
    getPayload: (f) => ({ title: (f.title.value || "").trim() || "New session" }),
    fallbackError: "Failed to create conversation.",
    onSuccess: (json) => { if (json.id) state.activeId = json.id; },
  });

  bindModalSubmit({
    formId: "admitTask",
    modalId: "newTaskModal",
    url: "/api/tasks",
    getPayload: (f) => Object.fromEntries(new FormData(f)),
    fallbackError: "Failed to admit task.",
  });

  el("submitTurn").onsubmit = async (e) => {
    e.preventDefault();
    const message = (composerInput.value || "").trim();
    if (!message) {
      setStatus("Enter a nonempty message before sending.", "error");
      return;
    }
    try {
      const convId = await ensureActiveConversation(message.slice(0, 42));
      setStatus("Sending...");
      const { res, json } = await postJson(`/api/conversations/${encodeURIComponent(convId)}/turns`, { message });
      if (!res.ok) {
        setStatus(json.error || "Send failed.", "error");
        return;
      }
      composerInput.value = "";
      setStatus("");
      await loadWorkspace();
    } catch (err) {
      setStatus(err.message || "Send failed.", "error");
    }
  };

  el("readWorkspace").onsubmit = async (e) => {
    e.preventDefault();
    await loadWorkspace();
    setStatus("Workspace refreshed.", "ok");
  };

  async function startMicRecording() {
    try {
      await recorder.start();
      recording = true;
      composerMicBtn.classList.add("recording");
      setStatus("Listening... click mic again to transcribe with Parakeet.", "ok");
    } catch (_err) {
      setStatus("Microphone permission denied or unavailable.", "error");
    }
  }

  async function stopAndTranscribeMic() {
    recording = false;
    composerMicBtn.classList.remove("recording");
    setStatus("Transcribing with local Parakeet...");
    try {
      const res = await apiFetch("/api/voice/transcribe", {
        method: "POST",
        headers: {
          "Content-Type": "audio/wav",
          "X-Voice-Input-Filter": selectedFilter,
        },
        body: recorder.stop(),
      });
      const json = await res.json();
      if (!res.ok) {
        setStatus(json.error || "Parakeet transcription unavailable.", "error");
        return;
      }
      const prefix = composerInput.value ? `${composerInput.value} ` : "";
      composerInput.value = prefix + (json.text || "");
      composerInput.focus();
      const usedFilter = json.inputFilter || selectedFilter;
      setStatus(`Transcribed via ${json.provider} (${usedFilter}).`, "ok");
    } catch (err) {
      setStatus(err.message || "Transcription failed.", "error");
    }
  }

  if (filterSelect) {
    filterSelect.onchange = () => {
      selectedFilter = filterSelect.value || "voxlock";
    };
  }

  composerMicBtn.onclick = () => (recording ? stopAndTranscribeMic() : startMicRecording());

  const openSession = () => {
    el("newSessionModal").showModal();
    el("convTitleInput").focus();
  };
  el("openNewSessionBtn").onclick = openSession;
  const heroBtn = el("heroNewSessionBtn");
  if (heroBtn) heroBtn.onclick = openSession;

  el("openNewTaskBtn").onclick = () => {
    el("taskReqId").value = crypto.randomUUID ? crypto.randomUUID() : `req-${Date.now()}`;
    el("newTaskModal").showModal();
    el("taskInstruction").focus();
  };

  document.querySelectorAll("[data-close-modal]").forEach((btn) => {
    btn.onclick = () => el(btn.dataset.closeModal).close();
  });

  initTheme();
  initAuthBanner(loadWorkspace);
  loadWorkspace();
})();
