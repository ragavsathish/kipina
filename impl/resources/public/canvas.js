(() => {
  const { initTheme, initAuthBanner, apiFetch, esc } = window.Kipina;
  const MODALITY_LABELS = {
    diagram: "Diagram",
    slides: "Slides",
    canvas: "Canvas",
    audio_transform: "Audio",
  };
  const PREVIEW_LIMIT = 92;

  let canvases = [];
  let conversations = [];
  let detailCache = new Map();
  let activeId = null;
  let activeDetail = null;
  let activeMount = null;
  let modalityFilter = "all";
  let searchQuery = "";
  let expanded = false;

  const EXPAND_ICON_PATHS = '<polyline points="15 3 21 3 21 9"/><polyline points="9 21 3 21 3 15"/><line x1="21" y1="3" x2="14" y2="10"/><line x1="3" y1="21" x2="10" y2="14"/>';
  const COMPRESS_ICON_PATHS = '<polyline points="4 14 10 14 10 20"/><polyline points="20 10 14 10 14 4"/><line x1="14" y1="10" x2="21" y2="3"/><line x1="3" y1="21" x2="10" y2="14"/>';

  const el = (id) => document.getElementById(id);
  const canvasListEl = el("canvasList");
  const canvasCountEl = el("canvasCount");
  const libraryShowingEl = el("libraryShowing");
  const stageEl = el("canvasMcpStage");
  const stageTitleEl = el("stageTitle");
  const stageModalityEl = el("stageModality");
  const stageMetaEl = el("stageMeta");
  const versionHistoryEl = el("versionHistory");
  const versionHistoryCountEl = el("versionHistoryCount");
  const searchInput = el("visualSearchInput");
  const readForm = el("readCanvas");
  const expandBtn = el("toggleExpandVisualBtn");
  const expandLabel = el("expandVisualLabel");
  const expandIcon = el("expandVisualIcon");
  const libraryShell = document.querySelector(".library-shell");
  const editBtn = el("openEditVisualBtn");
  const promoteBtn = el("openPromoteVisualBtn");
  const createModal = el("createVisualModal");
  const editModal = el("editVisualModal");
  const promoteModal = el("promoteVisualModal");
  const convSelect = el("transformConvId");

  function pad2(n) {
    return String(Number(n) || 0).padStart(2, "0");
  }

  function setAlert(form, msg, isErr) {
    const box = form && form.querySelector("[role=alert]");
    if (!box) return;
    box.textContent = msg || "";
    box.className = "alert-msg" + (msg ? (isErr ? " error" : " ok") : "");
  }

  function setLibraryNotice(msg, isErr) {
    setAlert(readForm, msg, isErr);
  }

  function cleanPreviewText(raw) {
    return String(raw || "")
      .replace(/^(?:flowchart|graph)\s+(?:TD|TB|LR|RL|BT)\b/gim, "")
      .replace(/^#+\s*/gm, "")
      .replace(/\s+/g, " ")
      .trim();
  }

  function buildSnippet(raw, maxLen = PREVIEW_LIMIT) {
    const text = cleanPreviewText(raw);
    if (!text) return "Click to inspect visual";
    return text.length > maxLen ? text.slice(0, maxLen).trimEnd() : text;
  }

  function modalityLabel(mod) {
    return MODALITY_LABELS[mod] || mod || "Visual";
  }

  function syncCanvasIds(id) {
    for (const inputId of ["editCanvasId", "promoteCanvasId", "readCanvasId"]) {
      const node = el(inputId);
      if (node) node.value = id || "";
    }
  }

  function syncActionButtons() {
    const ready = Boolean(activeId && activeDetail);
    if (editBtn) editBtn.disabled = !ready;
    if (promoteBtn) promoteBtn.disabled = !ready;
  }

  function renderVersionRow(v) {
    return `<div class="history-row">
      <div class="history-row-head">
        <span class="badge">v${esc(v.version)}</span>
        <span class="rail-item-meta">${esc(v.summary || "Saved edit")}</span>
      </div>
      <div class="history-content">${esc(v.content)}</div>
    </div>`;
  }

  function renderVersions(versions) {
    const list = versions || [];
    if (versionHistoryCountEl) {
      versionHistoryCountEl.textContent = list.length ? `v${list.length}` : "0";
    }
    if (!list.length) {
      versionHistoryEl.innerHTML = `<div class="rail-empty">Select a visual to inspect chronological snapshots.</div>`;
      return;
    }
    versionHistoryEl.innerHTML = list.map(renderVersionRow).join("");
  }

  function updateStageMeta(detail) {
    activeDetail = detail;
    const mod = modalityLabel(detail.modality).toUpperCase();
    stageModalityEl.textContent = `${mod} · ${detail.resourceUri || "ui://canvas/main"}`;
    stageTitleEl.textContent = detail.title || "Untitled visual";
    stageMetaEl.textContent = `v${detail.version || 1}`;
    renderVersions(detail.versions);
    syncActionButtons();
  }

  function resetEmptyStage() {
    if (activeMount) {
      activeMount.destroy();
      activeMount = null;
    }
    activeId = null;
    activeDetail = null;
    syncCanvasIds("");
    stageModalityEl.textContent = "MCP APP VIEWER";
    stageTitleEl.textContent = "Select or create a visual";
    stageMetaEl.textContent = "v1";
    stageEl.innerHTML = `<div class="rail-empty">Choose a visual from the gallery or click <strong>+ New visual</strong> to mount a sandboxed MCP App.</div>`;
    renderVersions([]);
    syncActionButtons();
  }

  function handleMountedCommand(canvasId, toolName, ok) {
    if (!ok) return;
    refreshSummaryCounts().catch(() => {});
    refreshDetailOnly(canvasId).catch(() => {});
    if (toolName === "saveCanvasEdit") setLibraryNotice("Saved new revision.", false);
    if (toolName === "promoteCanvasInsight") setLibraryNotice("Promoted insight to Knowledge.", false);
  }

  function mountArtifact(detail) {
    if (activeMount) {
      activeMount.destroy();
      activeMount = null;
    }
    const id = detail.canvasId || detail.id;
    activeMount = window.KipinaMcpHost.mount(stageEl, {
      resourceUri: detail.resourceUri,
      artifact: detail,
      toolInput: { canvasId: id, modality: detail.modality, title: detail.title },
      fillHeight: true,
      onCommand: (toolName, _data, ok) => handleMountedCommand(id, toolName, ok),
    });
  }

  function cachedContent(id) {
    const cached = detailCache.get(id);
    return cached && cached.content ? cached.content : "";
  }

  function matchesModality(item) {
    return modalityFilter === "all" || item.modality === modalityFilter;
  }

  function matchesSearch(item) {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return true;
    const haystack = [item.title, modalityLabel(item.modality), cachedContent(item.id)]
      .join(" ")
      .toLowerCase();
    return haystack.includes(q);
  }

  function filteredCanvases() {
    return canvases.filter((c) => matchesModality(c) && matchesSearch(c));
  }

  function renderVisualCard(item) {
    const preview = buildSnippet(cachedContent(item.id));
    const version = item.version || item.currentVersion || 1;
    const isActive = item.id === activeId;
    return `<button type="button" class="visual-card ${isActive ? "active" : ""}" data-canvas-id="${esc(item.id)}" aria-pressed="${isActive}">
      <div class="visual-card-head">
        <span class="visual-card-title">${esc(item.title)}</span>
        <span class="badge">v${esc(version)}</span>
      </div>
      <div class="visual-card-meta">
        <span class="badge modality-badge">${esc(modalityLabel(item.modality))}</span>
      </div>
      <div class="visual-card-preview">${esc(preview)}</div>
    </button>`;
  }

  function emptyListMessage() {
    if (!canvases.length) {
      return `No visuals saved yet. Click <strong>+ New visual</strong> to create one.`;
    }
    return "No visuals match the active filter or search query.";
  }

  function bindCardClicks() {
    canvasListEl.querySelectorAll("[data-canvas-id]").forEach((btn) => {
      btn.onclick = () => {
        selectCanvas(btn.dataset.canvasId).catch((err) => {
          setLibraryNotice(err.message || "Unable to open visual.", true);
        });
      };
    });
  }

  function renderCanvasList() {
    const shown = filteredCanvases();
    if (libraryShowingEl) libraryShowingEl.textContent = `${shown.length} shown`;
    if (!shown.length) {
      canvasListEl.innerHTML = `<div class="rail-empty">${emptyListMessage()}</div>`;
      return;
    }
    canvasListEl.innerHTML = shown.map(renderVisualCard).join("");
    bindCardClicks();
  }

  async function fetchJson(url) {
    const res = await apiFetch(url);
    if (!res.ok) return null;
    return res.json().catch(() => null);
  }

  async function hydrateMissingPreviews() {
    const missing = canvases.filter((c) => !detailCache.has(c.id)).slice(0, 24);
    if (!missing.length) return;
    await Promise.all(missing.map(async (c) => {
      const detail = await fetchJson(`/api/canvas/${encodeURIComponent(c.id)}`);
      if (detail) detailCache.set(c.id, detail);
    }));
    renderCanvasList();
  }

  async function refreshSummaryCounts() {
    const data = await fetchJson("/api/canvas");
    if (!data) return null;
    canvases = data.canvases || [];
    canvasCountEl.textContent = pad2(canvases.length);
    renderCanvasList();
    hydrateMissingPreviews().catch(() => {});
    return data;
  }

  async function refreshDetailOnly(id) {
    if (!id) return null;
    const detail = await fetchJson(`/api/canvas/${encodeURIComponent(id)}`);
    if (!detail) return null;
    detailCache.set(id, detail);
    if (activeId === id) {
      updateStageMeta(detail);
      mountArtifact(detail);
    }
    renderCanvasList();
    return detail;
  }

  async function selectCanvas(id) {
    if (!id) return null;
    const res = await apiFetch(`/api/canvas/${encodeURIComponent(id)}`);
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.error || `Visual ${id} was not found for this owner.`);
    }
    const detail = await res.json();
    const resolvedId = detail.canvasId || detail.id;
    activeId = resolvedId;
    detailCache.set(resolvedId, detail);
    syncCanvasIds(resolvedId);
    renderCanvasList();
    updateStageMeta(detail);
    mountArtifact(detail);
    return detail;
  }

  function renderConversationOptions() {
    if (!convSelect) return;
    const prev = convSelect.value;
    const autoOpt = `<option value="">Automatic (latest or new Visuals library conversation)</option>`;
    const opts = conversations.map((c) => {
      const label = (c.title || "Untitled conversation").trim();
      return `<option value="${esc(c.id)}">${esc(label)}</option>`;
    });
    convSelect.innerHTML = autoOpt + opts.join("");
    if (prev && conversations.some((c) => c.id === prev)) convSelect.value = prev;
  }

  async function loadConversations() {
    const data = await fetchJson("/api/workspace");
    if (!data) return conversations;
    conversations = data.conversations || [];
    renderConversationOptions();
    return conversations;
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

  async function resolveConversationId(selectedId) {
    const chosen = (selectedId || "").trim();
    if (chosen) return chosen;
    const list = conversations.length ? conversations : await loadConversations();
    if (list.length) return list[0].id;
    const { res, data } = await postJson("/api/conversations", { title: "Visuals library" });
    if (!res.ok) throw new Error(data.error || "Sign in as the workspace owner to create visuals.");
    conversations.push(data);
    renderConversationOptions();
    return data.id;
  }

  function setActiveFilterPill(nextModality) {
    modalityFilter = nextModality || "all";
    document.querySelectorAll("[data-modality-filter]").forEach((btn) => {
      const active = btn.dataset.modalityFilter === modalityFilter;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-pressed", String(active));
    });
    renderCanvasList();
  }

  function bindFilters() {
    document.querySelectorAll("[data-modality-filter]").forEach((btn) => {
      btn.onclick = () => setActiveFilterPill(btn.dataset.modalityFilter);
    });
    if (searchInput) {
      searchInput.oninput = () => {
        searchQuery = searchInput.value;
        renderCanvasList();
      };
    }
  }

  function openModal(modal, form) {
    if (!modal) return;
    if (form) setAlert(form, "", false);
    if (!modal.open) modal.showModal();
  }

  function closeModal(modal) {
    if (modal && modal.open) modal.close();
  }

  function bindModalCloseButtons() {
    document.querySelectorAll("[data-close-modal]").forEach((btn) => {
      btn.onclick = () => closeModal(el(btn.dataset.closeModal));
    });
  }

  function openCreateDialog() {
    loadConversations().catch(() => {});
    openModal(createModal, el("transformReply"));
  }

  function openEditDialog() {
    if (!activeId || !activeDetail) return;
    el("editCanvasId").value = activeId;
    el("editContent").value = activeDetail.content || "";
    el("editSummary").value = "";
    openModal(editModal, el("saveCanvasEdit"));
  }

  function openPromoteDialog() {
    if (!activeId || !activeDetail) return;
    el("promoteCanvasId").value = activeId;
    el("promoteTitle").value = activeDetail.title || "";
    el("promoteSummary").value = buildSnippet(activeDetail.content, 240) || activeDetail.title || "";
    openModal(promoteModal, el("promoteCanvasInsight"));
  }

  function hasOpenModal() {
    return Boolean(document.querySelector("dialog[open]"));
  }

  function setExpanded(next) {
    expanded = Boolean(next);
    if (libraryShell) {
      if (expanded) libraryShell.setAttribute("data-expanded", "true");
      else libraryShell.removeAttribute("data-expanded");
    }
    if (expandBtn) expandBtn.setAttribute("aria-pressed", String(expanded));
    if (expandLabel) expandLabel.textContent = expanded ? "Exit fullscreen" : "Expand";
    if (expandIcon) expandIcon.innerHTML = expanded ? COMPRESS_ICON_PATHS : EXPAND_ICON_PATHS;
  }

  function shouldExitFullscreenOnKey(e) {
    if (e.key !== "Escape") return false;
    return expanded && !hasOpenModal();
  }

  function bindExpandToggle() {
    if (expandBtn) expandBtn.onclick = () => setExpanded(!expanded);
    document.addEventListener("keydown", (e) => {
      if (shouldExitFullscreenOnKey(e)) setExpanded(false);
    });
  }

  function bindDialogTriggers() {
    const createBtn = el("openCreateVisualBtn");
    if (createBtn) createBtn.onclick = openCreateDialog;
    if (editBtn) editBtn.onclick = openEditDialog;
    if (promoteBtn) promoteBtn.onclick = openPromoteDialog;
    bindExpandToggle();
    bindModalCloseButtons();
  }

  function bindForm(id, handler) {
    const form = el(id);
    if (!form) return;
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

  function applyCreatedCanvas(data, form) {
    const newId = data.canvasId || data.id;
    activeId = newId;
    detailCache.set(newId, data);
    syncCanvasIds(newId);
    if (modalityFilter !== "all" && modalityFilter !== data.modality) {
      setActiveFilterPill("all");
    }
    updateStageMeta(data);
    mountArtifact(data);
    form.reset();
    closeModal(createModal);
    setLibraryNotice(data.message || `Created ${modalityLabel(data.modality)} visual.`, false);
    return newId;
  }

  bindForm("transformReply", async (form) => {
    const convId = await resolveConversationId(form.conversationId.value);
    const payload = {
      conversationId: convId,
      modality: form.modality.value.trim(),
      title: form.title.value.trim(),
      content: form.content.value.trim(),
    };
    const { res, data } = await postJson("/api/canvas", payload);
    if (!res.ok) throw new Error(data.error || "Unable to create visual.");
    applyCreatedCanvas(data, form);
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
    activeId = cid;
    await refreshSummaryCounts();
    const detail = await selectCanvas(cid);
    closeModal(editModal);
    const msg = data.message || `Saved version ${detail ? detail.version : data.version}.`;
    setLibraryNotice(msg, false);
    return msg;
  });

  bindForm("readCanvas", async (form) => {
    const cid = form.canvasId.value.trim();
    searchQuery = searchInput ? searchInput.value : "";
    await refreshSummaryCounts();
    if (cid) {
      await selectCanvas(cid);
      return "Loaded canvas history.";
    }
    const shown = filteredCanvases().length;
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
    closeModal(promoteModal);
    const msg = data.message || "Promoted insight to Knowledge.";
    setLibraryNotice(msg, false);
    return msg;
  });

  async function loadAll(preferredId) {
    loadConversations().catch(() => {});
    const data = await refreshSummaryCounts();
    if (!data) return null;
    if (!canvases.length) {
      resetEmptyStage();
      return data;
    }
    const target = preferredId || activeId;
    if (target && canvases.some((c) => c.id === target)) return selectCanvas(target);
    return selectCanvas(canvases[0].id);
  }

  bindFilters();
  bindDialogTriggers();
  initTheme();
  initAuthBanner(() => loadAll());
  loadAll().catch(() => {});
})();
