(() => {
  const { initTheme, initAuthBanner, apiFetch, esc } = window.Kipina;
  let canvases = [];
  let activeId = null;
  let activeMount = null;

  const el = (id) => document.getElementById(id);
  const canvasListEl = el("canvasList");
  const canvasCountEl = el("canvasCount");
  const eventCountEl = el("eventCount");
  const stageEl = el("canvasMcpStage");
  const stageTitleEl = el("stageTitle");
  const stageModalityEl = el("stageModality");
  const stageMetaEl = el("stageMeta");
  const versionHistoryEl = el("versionHistory");
  const eventHistoryEl = el("eventHistory");

  function pad2(n) {
    return String(Number(n) || 0).padStart(2, "0");
  }

  function setAlert(form, msg, isErr) {
    const box = form.querySelector("[role=alert]");
    if (!box) return;
    box.textContent = msg || "";
    box.className = "alert-msg" + (msg ? (isErr ? " error" : " ok") : "");
  }

  function syncCanvasIds(id) {
    for (const inputId of ["editCanvasId", "promoteCanvasId", "readCanvasId"]) {
      const node = el(inputId);
      if (node) node.value = id || "";
    }
  }

  function highlightActiveItem() {
    canvasListEl.querySelectorAll("[data-canvas-id]").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.canvasId === activeId);
    });
  }

  function renderVersions(versions) {
    if (!versions || !versions.length) {
      versionHistoryEl.innerHTML = `<div class="rail-empty">No versions loaded.</div>`;
      return;
    }
    versionHistoryEl.innerHTML = versions.map((v) => `
      <div class="history-row">
        <div class="history-row-head">
          <span class="badge">v${esc(v.version)}</span>
          <span class="rail-item-meta">${esc(v.summary || "Saved edit")}</span>
        </div>
        <div class="history-content">${esc(v.content)}</div>
      </div>`).join("");
  }

  function renderEvents(events) {
    if (!events || !events.length) {
      eventHistoryEl.innerHTML = `<div class="rail-empty">No events loaded.</div>`;
      return;
    }
    eventHistoryEl.innerHTML = events.map((ev) => `
      <div class="history-row">
        <div class="history-row-head">
          <span class="badge">${esc(ev.eventType)}</span>
          <span class="rail-item-meta">#${esc(ev.id)}</span>
        </div>
        <div class="rail-item-meta">${esc(ev.createdAt || "")}</div>
      </div>`).join("");
  }

  function updateStageMeta(detail) {
    stageModalityEl.textContent = `${detail.modality} · ${detail.resourceUri}`;
    stageTitleEl.textContent = detail.title || "Untitled canvas";
    stageMetaEl.textContent = `v${detail.version || 1} · sandbox=allow-scripts`;
    const editArea = el("editContent");
    if (editArea && detail.content != null) editArea.value = detail.content;
    renderVersions(detail.versions);
    renderEvents(detail.events);
  }

  function mountArtifact(detail) {
    if (activeMount) {
      activeMount.destroy();
      activeMount = null;
    }
    activeMount = window.KipinaMcpHost.mount(stageEl, {
      resourceUri: detail.resourceUri,
      artifact: detail,
      toolInput: {
        canvasId: detail.canvasId || detail.id,
        modality: detail.modality,
        title: detail.title,
      },
      onCommand: (toolName, _data, ok) => {
        if (!ok) return;
        refreshSummaryCounts();
        refreshDetailOnly(detail.canvasId || detail.id);
        if (toolName === "saveCanvasEdit") {
          setAlert(el("saveCanvasEdit"), `Updated via MCP App.`, false);
        }
      },
    });
  }

  async function refreshSummaryCounts() {
    const res = await apiFetch("/api/canvas");
    if (!res.ok) return null;
    const data = await res.json();
    canvases = data.canvases || [];
    canvasCountEl.textContent = pad2(canvases.length);
    eventCountEl.textContent = pad2(data.eventCount);
    renderCanvasList();
    return data;
  }

  async function refreshDetailOnly(id) {
    if (!id) return null;
    const res = await apiFetch(`/api/canvas/${encodeURIComponent(id)}`);
    if (!res.ok) return null;
    const detail = await res.json();
    if (activeId === id) updateStageMeta(detail);
    return detail;
  }

  async function selectCanvas(id) {
    if (!id) return null;
    const res = await apiFetch(`/api/canvas/${encodeURIComponent(id)}`);
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.error || `Canvas ${id} was not found for this owner.`);
    }
    const detail = await res.json();
    activeId = detail.canvasId || detail.id;
    syncCanvasIds(activeId);
    highlightActiveItem();
    updateStageMeta(detail);
    mountArtifact(detail);
    return detail;
  }

  function renderCanvasList() {
    if (!canvases.length) {
      canvasListEl.innerHTML = `<div class="rail-empty">No canvases saved yet. Transform a reply to mount a sandboxed MCP App.</div>`;
      return;
    }
    canvasListEl.innerHTML = canvases.map((c) => `
      <button type="button" class="rail-item ${c.id === activeId ? "active" : ""}" data-canvas-id="${esc(c.id)}">
        <div>
          <div class="rail-item-title">${esc(c.title)}</div>
          <div class="rail-item-meta">${esc(c.modality)} · v${esc(c.version || c.currentVersion || 1)}</div>
        </div>
      </button>`).join("");
    canvasListEl.querySelectorAll("[data-canvas-id]").forEach((btn) => {
      btn.onclick = () => {
        selectCanvas(btn.dataset.canvasId).catch((err) => {
          setAlert(el("readCanvas"), err.message, true);
        });
      };
    });
  }

  async function loadAll(preferredId) {
    const data = await refreshSummaryCounts();
    if (!data) return null;
    const target = preferredId || activeId;
    if (target && canvases.some((c) => c.id === target)) {
      return selectCanvas(target);
    }
    if (!activeId && canvases.length) {
      return selectCanvas(canvases[0].id);
    }
    return data;
  }

  async function postJson(url, payload) {
    const res = await apiFetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    const data = await res.json().catch(() => ({}));
    return { res, data };
  }

  function bindForm(id, handler) {
    const form = el(id);
    form.onsubmit = async (e) => {
      e.preventDefault();
      try {
        const msg = await handler(form);
        setAlert(form, msg, false);
      } catch (err) {
        setAlert(form, err.message || "Request failed.", true);
      }
    };
  }

  bindForm("transformReply", async (form) => {
    const payload = {
      conversationId: form.conversationId.value.trim(),
      modality: form.modality.value.trim(),
      title: form.title.value.trim(),
      content: form.content.value.trim(),
    };
    const { res, data } = await postJson("/api/canvas", payload);
    if (!res.ok) throw new Error(data.error || "Unable to transform reply.");
    const newId = data.canvasId || data.id;
    activeId = newId;
    syncCanvasIds(newId);
    await refreshSummaryCounts();
    updateStageMeta(data);
    mountArtifact(data);
    return data.message || `Created ${data.modality} canvas ${newId} at version 1.`;
  });

  bindForm("saveCanvasEdit", async (form) => {
    const cid = form.canvasId.value.trim();
    const { res, data } = await postJson(`/api/canvas/${encodeURIComponent(cid)}/edits`, {
      content: form.content.value.trim(),
      summary: form.summary.value.trim(),
    });
    if (!res.ok) throw new Error(data.error || "Unable to save canvas edit.");
    activeId = cid;
    await refreshSummaryCounts();
    const detail = await selectCanvas(cid);
    return data.message || `Saved canvas ${cid} version ${detail ? detail.version : data.version}.`;
  });

  bindForm("readCanvas", async (form) => {
    const cid = form.canvasId.value.trim();
    if (cid) {
      await refreshSummaryCounts();
      await selectCanvas(cid);
      return "Loaded canvas history.";
    }
    await refreshSummaryCounts();
    return "Loaded canvas history.";
  });

  bindForm("promoteCanvasInsight", async (form) => {
    const cid = form.canvasId.value.trim();
    const { res, data } = await postJson(`/api/canvas/${encodeURIComponent(cid)}/promote`, {
      title: form.title.value.trim(),
      summary: form.summary.value.trim(),
    });
    if (!res.ok) throw new Error(data.error || "Unable to capture insight.");
    await refreshSummaryCounts();
    await refreshDetailOnly(cid);
    return data.message || `Captured proposed note ${data.noteId || data.id} from canvas ${cid}.`;
  });

  initTheme();
  initAuthBanner(() => loadAll());
  loadAll().catch(() => {});
})();
