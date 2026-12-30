/* Thin DOM + fetch + MCP App host shell consuming pure KipinaCanvasState */
(() => {
  const S = window.KipinaCanvasState;
  const { initTheme, initAuthBanner, apiFetch, esc } = window.Kipina;

  const EXPAND_ICON_PATHS = '<polyline points="15 3 21 3 21 9"/><polyline points="9 21 3 21 3 15"/><line x1="21" y1="3" x2="14" y2="10"/><line x1="3" y1="21" x2="10" y2="14"/>';
  const COMPRESS_ICON_PATHS = '<polyline points="4 14 10 14 10 20"/><polyline points="20 10 14 10 14 4"/><line x1="14" y1="10" x2="21" y2="3"/><line x1="3" y1="21" x2="10" y2="14"/>';

  let state = S.initialState();
  let activeMount = null;
  let mountedDetailRef = null;

  const el = (id) => document.getElementById(id);
  const dom = {
    canvasList: el("canvasList"),
    canvasCount: el("canvasCount"),
    libraryShowing: el("libraryShowing"),
    stage: el("canvasMcpStage"),
    stageTitle: el("stageTitle"),
    stageModality: el("stageModality"),
    stageMeta: el("stageMeta"),
    versionHistory: el("versionHistory"),
    versionHistoryCount: el("versionHistoryCount"),
    searchInput: el("visualSearchInput"),
    readForm: el("readCanvas"),
    expandBtn: el("toggleExpandVisualBtn"),
    expandLabel: el("expandVisualLabel"),
    expandIcon: el("expandVisualIcon"),
    libraryShell: document.querySelector(".library-shell"),
    editBtn: el("openEditVisualBtn"),
    promoteBtn: el("openPromoteVisualBtn"),
    createModal: el("createVisualModal"),
    editModal: el("editVisualModal"),
    promoteModal: el("promoteVisualModal"),
    convSelect: el("transformConvId"),
  };

  function dispatch(event) {
    state = S.reduce(state, event);
    render(state);
  }

  function setAlert(form, msg, isErr) {
    const box = form && form.querySelector("[role=alert]");
    if (!box) return;
    box.textContent = msg || "";
    box.className = "alert-msg" + (msg ? (isErr ? " error" : " ok") : "");
  }

  function setLibraryNotice(msg, isErr) {
    setAlert(dom.readForm, msg, isErr);
  }

  function syncCanvasIds(id) {
    for (const inputId of ["editCanvasId", "promoteCanvasId", "readCanvasId"]) {
      const node = el(inputId);
      if (node) node.value = id || "";
    }
  }

  function renderVersions(versions) {
    const list = versions || [];
    if (dom.versionHistoryCount) {
      dom.versionHistoryCount.textContent = list.length ? `v${list.length}` : "0";
    }
    if (!list.length) {
      dom.versionHistory.innerHTML = `<div class="rail-empty">Select a visual to inspect chronological snapshots.</div>`;
      return;
    }
    dom.versionHistory.innerHTML = list.map((v) => `
      <div class="history-row">
        <div class="history-row-head">
          <span class="badge">v${esc(v.version)}</span>
          <span class="rail-item-meta">${esc(v.summary || "Saved edit")}</span>
        </div>
        <div class="history-content">${esc(v.content)}</div>
      </div>`).join("");
  }

  function destroyMount() {
    if (activeMount) {
      activeMount.destroy();
      activeMount = null;
    }
    mountedDetailRef = null;
  }

  function renderStage(s) {
    const ready = Boolean(s.activeId && s.activeDetail);
    if (dom.editBtn) dom.editBtn.disabled = !ready;
    if (dom.promoteBtn) dom.promoteBtn.disabled = !ready;
    syncCanvasIds(s.activeId);

    if (!ready) {
      destroyMount();
      dom.stageModality.textContent = "MCP APP VIEWER";
      dom.stageTitle.textContent = "Select or create a visual";
      dom.stageMeta.textContent = "v1";
      dom.stage.innerHTML = `<div class="rail-empty">Choose a visual from the gallery or click <strong>+ New visual</strong> to mount a sandboxed MCP App.</div>`;
      renderVersions([]);
      return;
    }

    const detail = s.activeDetail;
    const mod = S.modalityLabel(detail.modality).toUpperCase();
    dom.stageModality.textContent = `${mod} · ${detail.resourceUri || "ui://canvas/main"}`;
    dom.stageTitle.textContent = detail.title || "Untitled visual";
    dom.stageMeta.textContent = `v${detail.version || 1}`;
    renderVersions(detail.versions);

    if (detail !== mountedDetailRef) {
      destroyMount();
      mountedDetailRef = detail;
      const id = detail.canvasId || detail.id;
      activeMount = window.KipinaMcpHost.mount(dom.stage, {
        resourceUri: detail.resourceUri,
        artifact: detail,
        toolInput: { canvasId: id, modality: detail.modality, title: detail.title },
        fillHeight: true,
        onCommand: (toolName, _data, ok) => handleMountedCommand(id, toolName, ok),
      });
    }
  }

  function renderList(s) {
    dom.canvasCount.textContent = S.pad2(s.canvases.length);
    const shown = S.filterCanvases(s);
    if (dom.libraryShowing) dom.libraryShowing.textContent = `${shown.length} shown`;
    if (!shown.length) {
      dom.canvasList.innerHTML = `<div class="rail-empty">${S.emptyListMessage(s)}</div>`;
      return;
    }
    dom.canvasList.innerHTML = shown.map((item) => {
      const preview = S.buildSnippet(S.detailContent(s, item.id));
      const version = item.version || item.currentVersion || 1;
      const isActive = item.id === s.activeId;
      return `<button type="button" class="visual-card ${isActive ? "active" : ""}" data-canvas-id="${esc(item.id)}" aria-pressed="${isActive}">
        <div class="visual-card-head">
          <span class="visual-card-title">${esc(item.title)}</span>
          <span class="badge">v${esc(version)}</span>
        </div>
        <div class="visual-card-meta">
          <span class="badge modality-badge">${esc(S.modalityLabel(item.modality))}</span>
        </div>
        <div class="visual-card-preview">${esc(preview)}</div>
      </button>`;
    }).join("");
    dom.canvasList.querySelectorAll("[data-canvas-id]").forEach((btn) => {
      btn.onclick = () => {
        selectCanvas(btn.dataset.canvasId).catch((err) => {
          setLibraryNotice(err.message || "Unable to open visual.", true);
        });
      };
    });
  }

  function renderFiltersAndExpand(s) {
    document.querySelectorAll("[data-modality-filter]").forEach((btn) => {
      const active = btn.dataset.modalityFilter === s.modalityFilter;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-pressed", String(active));
    });
    if (dom.libraryShell) {
      if (s.expanded) dom.libraryShell.setAttribute("data-expanded", "true");
      else dom.libraryShell.removeAttribute("data-expanded");
    }
    if (dom.expandBtn) dom.expandBtn.setAttribute("aria-pressed", String(s.expanded));
    if (dom.expandLabel) dom.expandLabel.textContent = s.expanded ? "Exit fullscreen" : "Expand";
    if (dom.expandIcon) dom.expandIcon.innerHTML = s.expanded ? COMPRESS_ICON_PATHS : EXPAND_ICON_PATHS;
  }

  function renderConversationOptions(s) {
    if (!dom.convSelect) return;
    const prev = dom.convSelect.value;
    const autoOpt = `<option value="">Automatic (latest or new Visuals library conversation)</option>`;
    const opts = s.conversations.map((c) => {
      const label = (c.title || "Untitled conversation").trim();
      return `<option value="${esc(c.id)}">${esc(label)}</option>`;
    });
    dom.convSelect.innerHTML = autoOpt + opts.join("");
    if (prev && s.conversations.some((c) => c.id === prev)) dom.convSelect.value = prev;
  }

  function render(s) {
    renderFiltersAndExpand(s);
    renderConversationOptions(s);
    renderList(s);
    renderStage(s);
  }

  async function fetchJson(url) {
    const res = await apiFetch(url);
    if (!res.ok) return null;
    return res.json().catch(() => null);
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

  async function hydrateMissingPreviews() {
    const missing = state.canvases.filter((c) => !state.detailsById[c.id]).slice(0, 24);
    if (!missing.length) return;
    const loaded = await Promise.all(missing.map((c) => fetchJson(`/api/canvas/${encodeURIComponent(c.id)}`)));
    loaded.filter(Boolean).forEach((detail) => dispatch({ type: "DETAIL_LOADED", detail }));
  }

  async function refreshSummaryCounts() {
    const data = await fetchJson("/api/canvas");
    if (!data) return null;
    dispatch({ type: "CANVASES_LOADED", canvases: data.canvases || [] });
    hydrateMissingPreviews().catch(() => {});
    return data;
  }

  async function refreshDetailOnly(id) {
    if (!id) return null;
    const detail = await fetchJson(`/api/canvas/${encodeURIComponent(id)}`);
    if (!detail) return null;
    dispatch({ type: "DETAIL_LOADED", detail });
    return detail;
  }

  function handleMountedCommand(canvasId, toolName, ok) {
    if (!ok) return;
    refreshSummaryCounts().catch(() => {});
    refreshDetailOnly(canvasId).catch(() => {});
    if (toolName === "saveCanvasEdit") setLibraryNotice("Saved new revision.", false);
    if (toolName === "promoteCanvasInsight") setLibraryNotice("Promoted insight to Knowledge.", false);
  }

  async function selectCanvas(id) {
    if (!id) return null;
    const res = await apiFetch(`/api/canvas/${encodeURIComponent(id)}`);
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.error || `Visual ${id} was not found for this owner.`);
    }
    const detail = await res.json();
    dispatch({ type: "SELECTED", detail });
    return detail;
  }

  async function loadConversations() {
    const data = await fetchJson("/api/workspace");
    if (data) dispatch({ type: "CONVERSATIONS_LOADED", conversations: data.conversations || [] });
    return state.conversations;
  }

  async function resolveConversationId(selectedId) {
    const chosen = (selectedId || "").trim();
    if (chosen) return chosen;
    const list = state.conversations.length ? state.conversations : await loadConversations();
    if (list.length) return list[0].id;
    const { res, data } = await postJson("/api/conversations", { title: "Visuals library" });
    if (!res.ok) throw new Error(data.error || "Sign in as the workspace owner to create visuals.");
    dispatch({ type: "CONVERSATION_ADDED", conversation: data });
    return data.id;
  }

  function openModal(modal, form) {
    if (!modal) return;
    if (form) setAlert(form, "", false);
    if (!modal.open) modal.showModal();
  }

  function closeModal(modal) {
    if (modal && modal.open) modal.close();
  }

  function bindForm(id, handler) {
    const form = el(id);
    if (!form) return;
    form.onsubmit = async (e) => {
      e.preventDefault();
      try {
        setAlert(form, await handler(form), false);
      } catch (err) {
        setAlert(form, err.message || "Request failed.", true);
      }
    };
  }

  document.querySelectorAll("[data-modality-filter]").forEach((btn) => {
    btn.onclick = () => dispatch({ type: "FILTER_SET", modality: btn.dataset.modalityFilter });
  });
  if (dom.searchInput) {
    dom.searchInput.oninput = () => dispatch({ type: "SEARCH_SET", query: dom.searchInput.value });
  }
  if (dom.expandBtn) {
    dom.expandBtn.onclick = () => dispatch({ type: "EXPANDED_SET", expanded: !state.expanded });
  }
  function shouldExitFullscreen(e) {
    if (e.key !== "Escape") return false;
    return state.expanded && !document.querySelector("dialog[open]");
  }

  document.addEventListener("keydown", (e) => {
    if (shouldExitFullscreen(e)) dispatch({ type: "EXPANDED_SET", expanded: false });
  });
  document.querySelectorAll("[data-close-modal]").forEach((btn) => {
    btn.onclick = () => closeModal(el(btn.dataset.closeModal));
  });
  if (el("openCreateVisualBtn")) {
    el("openCreateVisualBtn").onclick = () => {
      loadConversations().catch(() => {});
      openModal(dom.createModal, el("transformReply"));
    };
  }
  if (dom.editBtn) {
    dom.editBtn.onclick = () => {
      if (!state.activeId || !state.activeDetail) return;
      el("editCanvasId").value = state.activeId;
      el("editContent").value = state.activeDetail.content || "";
      el("editSummary").value = "";
      openModal(dom.editModal, el("saveCanvasEdit"));
    };
  }
  if (dom.promoteBtn) {
    dom.promoteBtn.onclick = () => {
      if (!state.activeId || !state.activeDetail) return;
      el("promoteCanvasId").value = state.activeId;
      el("promoteTitle").value = state.activeDetail.title || "";
      el("promoteSummary").value = S.buildSnippet(state.activeDetail.content, 240) || state.activeDetail.title || "";
      openModal(dom.promoteModal, el("promoteCanvasInsight"));
    };
  }

  bindForm("transformReply", async (form) => {
    const convId = await resolveConversationId(form.conversationId.value);
    const { res, data } = await postJson("/api/canvas", {
      conversationId: convId,
      modality: form.modality.value.trim(),
      title: form.title.value.trim(),
      content: form.content.value.trim(),
    });
    if (!res.ok) throw new Error(data.error || "Unable to create visual.");
    dispatch({ type: "CREATED", detail: data });
    form.reset();
    closeModal(dom.createModal);
    setLibraryNotice(data.message || `Created ${S.modalityLabel(data.modality)} visual.`, false);
    await refreshSummaryCounts();
    return data.message || `Created ${data.modality} canvas at version 1.`;
  });

  bindForm("saveCanvasEdit", async (form) => {
    const cid = form.canvasId.value.trim();
    const { res, data } = await postJson(`/api/canvas/${encodeURIComponent(cid)}/edits`, {
      content: form.content.value.trim(),
      summary: form.summary.value.trim(),
    });
    if (!res.ok) throw new Error(data.error || "Unable to save edit.");
    dispatch({ type: "ACTIVE_ID_SET", id: cid });
    await refreshSummaryCounts();
    const detail = await selectCanvas(cid);
    closeModal(dom.editModal);
    const msg = data.message || `Saved version ${detail ? detail.version : data.version}.`;
    setLibraryNotice(msg, false);
    return msg;
  });

  bindForm("readCanvas", async (form) => {
    const cid = form.canvasId.value.trim();
    dispatch({ type: "SEARCH_SET", query: dom.searchInput ? dom.searchInput.value : "" });
    await refreshSummaryCounts();
    if (cid) {
      await selectCanvas(cid);
      return "Loaded canvas history.";
    }
    const shown = S.filterCanvases(state).length;
    return `Showing ${shown} visual${shown === 1 ? "" : "s"}.`;
  });

  bindForm("promoteCanvasInsight", async (form) => {
    const cid = form.canvasId.value.trim();
    const { res, data } = await postJson(`/api/canvas/${encodeURIComponent(cid)}/promote`, {
      title: form.title.value.trim(),
      summary: form.summary.value.trim(),
    });
    if (!res.ok) throw new Error(data.error || "Unable to capture insight.");
    await refreshSummaryCounts();
    closeModal(dom.promoteModal);
    const msg = data.message || "Promoted insight to Knowledge.";
    setLibraryNotice(msg, false);
    return msg;
  });

  async function loadAll(preferredId) {
    loadConversations().catch(() => {});
    const data = await refreshSummaryCounts();
    if (!data) return null;
    if (!state.canvases.length) {
      dispatch({ type: "RESET_EMPTY" });
      return data;
    }
    const target = preferredId || state.activeId;
    if (target && state.canvases.some((c) => c.id === target)) return selectCanvas(target);
    return selectCanvas(state.canvases[0].id);
  }

  initTheme();
  initAuthBanner(() => loadAll());
  loadAll().catch(() => {});
})();
