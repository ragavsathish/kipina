/* Pure immutable state and selectors for Kipinä Visuals Library (zero DOM or network I/O) */
window.KipinaCanvasState = (() => {
  const MODALITY_LABELS = {
    diagram: "Diagram",
    slides: "Slides",
    canvas: "Canvas",
    audio_transform: "Audio",
  };
  const PREVIEW_LIMIT = 92;

  function initialState() {
    return {
      canvases: [],
      conversations: [],
      detailsById: {},
      activeId: null,
      activeDetail: null,
      modalityFilter: "all",
      searchQuery: "",
      expanded: false,
    };
  }

  function pad2(n) {
    return String(Number(n) || 0).padStart(2, "0");
  }

  function modalityLabel(mod) {
    return MODALITY_LABELS[mod] || mod || "Visual";
  }

  function cleanPreviewText(raw) {
    return String(raw || "")
      .replace(/^(?:flowchart|graph)\s+(?:TD|TB|LR|RL|BT)\b/gim, "")
      .replace(/^(?:sequenceDiagram|stateDiagram(?:-v2)?)\b/gim, "")
      .replace(/^#+\s*/gm, "")
      .replace(/\s+/g, " ")
      .trim();
  }

  function buildSnippet(raw, maxLen = PREVIEW_LIMIT) {
    const text = cleanPreviewText(raw);
    if (!text) return "Click to inspect visual";
    return text.length > maxLen ? text.slice(0, maxLen).trimEnd() : text;
  }

  function detailContent(state, id) {
    const cached = state.detailsById[id];
    return cached && cached.content ? cached.content : "";
  }

  function matchesModality(state, item) {
    return state.modalityFilter === "all" || item.modality === state.modalityFilter;
  }

  function matchesSearch(state, item) {
    const q = String(state.searchQuery || "").trim().toLowerCase();
    if (!q) return true;
    const haystack = [item.title, modalityLabel(item.modality), detailContent(state, item.id)]
      .join(" ")
      .toLowerCase();
    return haystack.includes(q);
  }

  function filterCanvases(state) {
    return state.canvases.filter((item) => matchesModality(state, item) && matchesSearch(state, item));
  }

  function emptyListMessage(state) {
    if (!state.canvases.length) {
      return "No visuals saved yet. Click <strong>+ New visual</strong> to create one.";
    }
    return "No visuals match the active filter or search query.";
  }

  function withDetail(state, detail) {
    const id = detail && (detail.canvasId || detail.id);
    if (!id) return state;
    const detailsById = Object.assign({}, state.detailsById, { [id]: detail });
    return Object.assign({}, state, { detailsById });
  }

  function handleSelected(state, ev) {
    const detail = ev.detail;
    const id = detail && (detail.canvasId || detail.id);
    if (!id) return state;
    return Object.assign(withDetail(state, detail), {
      activeId: id,
      activeDetail: detail,
    });
  }

  function handleCreated(state, ev) {
    const detail = ev.detail;
    const id = detail && (detail.canvasId || detail.id);
    if (!id) return state;
    const nextFilter = state.modalityFilter !== "all" && state.modalityFilter !== detail.modality
      ? "all"
      : state.modalityFilter;
    return Object.assign(withDetail(state, detail), {
      activeId: id,
      activeDetail: detail,
      modalityFilter: nextFilter,
    });
  }

  function handleDetailLoaded(state, ev) {
    const updated = withDetail(state, ev.detail);
    const id = ev.detail && (ev.detail.canvasId || ev.detail.id);
    if (id && id === updated.activeId) {
      return Object.assign({}, updated, { activeDetail: ev.detail });
    }
    return updated;
  }

  const HANDLERS = {
    CANVASES_LOADED: (s, ev) => Object.assign({}, s, { canvases: ev.canvases || [] }),
    CONVERSATIONS_LOADED: (s, ev) => Object.assign({}, s, { conversations: ev.conversations || [] }),
    CONVERSATION_ADDED: (s, ev) => Object.assign({}, s, {
      conversations: s.conversations.concat([ev.conversation]),
    }),
    DETAIL_LOADED: handleDetailLoaded,
    FILTER_SET: (s, ev) => Object.assign({}, s, { modalityFilter: ev.modality || "all" }),
    SEARCH_SET: (s, ev) => Object.assign({}, s, { searchQuery: String(ev.query || "") }),
    EXPANDED_SET: (s, ev) => Object.assign({}, s, { expanded: Boolean(ev.expanded) }),
    ACTIVE_ID_SET: (s, ev) => Object.assign({}, s, { activeId: ev.id || null }),
    SELECTED: handleSelected,
    CREATED: handleCreated,
    RESET_EMPTY: (s) => Object.assign({}, s, { activeId: null, activeDetail: null }),
  };

  function reduce(state, event) {
    const fn = event && HANDLERS[event.type];
    return fn ? fn(state, event) : state;
  }

  return {
    MODALITY_LABELS,
    PREVIEW_LIMIT,
    initialState,
    pad2,
    modalityLabel,
    cleanPreviewText,
    buildSnippet,
    detailContent,
    filterCanvases,
    emptyListMessage,
    reduce,
  };
})();
