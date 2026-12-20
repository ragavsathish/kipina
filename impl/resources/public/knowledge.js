(() => {
  const { initTheme, initAuthBanner, apiFetch, esc } = window.Kipina;
  let allNotes = [];
  let selectedId = null;

  const notesEl = document.getElementById("notes");
  const topicsEl = document.getElementById("topics");
  const notesShown = document.getElementById("notesShown");
  const inspector = document.getElementById("noteInspector");
  const searchForm = document.getElementById("searchKnowledge");
  const captureModal = document.getElementById("captureModal");

  function selectNote(id) {
    selectedId = id;
    const note = allNotes.find((n) => n.id === id);
    document.querySelector("#approveNote [name=noteId]").value = id || "";
    document.querySelector("#rejectNote [name=noteId]").value = id || "";
    document.getElementById("approveBtn").disabled = !note;
    document.getElementById("rejectBtn").disabled = !note;

    const existing = inspector.querySelector(".inspector-body");
    if (existing) existing.remove();
    if (note) {
      const div = document.createElement("div");
      div.className = "inspector-body";
      div.innerHTML = `<h2 style="margin:8px 0;font-size:17px">${esc(note.title)}</h2>
        <div style="margin-bottom:10px"><span class="badge ${esc(note.status)}">${esc(note.status)}</span></div>
        <p style="font-size:13px;line-height:1.6">${esc(note.summary)}</p>
        <div class="tag-row">${(note.topics || []).map((t) => `<span class="badge"># ${esc(t)}</span>`).join("")}</div>
        ${note.conversationId ? `<p style="font-size:11.5px;color:var(--text-muted);margin-top:12px">Source conversation: ${esc(note.conversationId)}</p>` : ""}
        ${note.sourceCanvasId ? `<p style="font-size:11.5px;color:var(--text-muted);margin-top:4px">Source canvas: ${esc(note.sourceCanvasId)}</p>` : ""}`;
      inspector.insertBefore(div, inspector.children[1]);
    }
    notesEl.querySelectorAll(".note-card").forEach((el) => el.classList.toggle("active", el.dataset.id === id));
  }

  function renderNotes(notes) {
    allNotes = notes || [];
    notesShown.textContent = String(allNotes.length).padStart(2, "0");
    if (!allNotes.length) {
      notesEl.innerHTML = `<div class="rail-empty">No knowledge notes match this filter yet. Click <strong>+ Capture note</strong> to add one.</div>`;
      selectNote(null);
      return;
    }
    notesEl.innerHTML = allNotes.map((n) => `
      <article class="note-card ${esc(n.status)} ${n.id === selectedId ? "active" : ""}" data-id="${esc(n.id)}">
        <div style="display:flex;justify-content:space-between;gap:8px;align-items:center">
          <strong style="font-size:13.5px">${esc(n.title)}</strong>
          <span class="badge ${esc(n.status)}">${esc(n.status)}</span>
        </div>
        <p style="margin:6px 0 0;font-size:12.5px;color:var(--text-muted)">${esc(n.summary)}</p>
        <div class="tag-row">${(n.topics || []).map((t) => `<span class="badge"># ${esc(t)}</span>`).join("")}</div>
      </article>`).join("");
    notesEl.querySelectorAll(".note-card").forEach((c) => {
      c.onclick = () => selectNote(c.dataset.id);
    });
    if (!selectedId || !allNotes.some((n) => n.id === selectedId)) {
      selectNote(allNotes[0].id);
    } else {
      selectNote(selectedId);
    }
  }

  function renderTopics(notes) {
    const counts = new Map();
    for (const n of notes) {
      for (const t of n.topics || []) counts.set(t, (counts.get(t) || 0) + 1);
    }
    const activeTopic = searchForm.topic.value.trim();
    const items = [`<button type="button" class="rail-item ${!activeTopic ? "active" : ""}" data-topic=""><span>All notes</span><span style="margin-left:auto;color:var(--text-muted)">${notes.length}</span></button>`];
    for (const [topic, count] of counts.entries()) {
      items.push(`<button type="button" class="rail-item ${activeTopic === topic ? "active" : ""}" data-topic="${esc(topic)}"><span># ${esc(topic)}</span><span style="margin-left:auto;color:var(--text-muted)">${count}</span></button>`);
    }
    topicsEl.innerHTML = items.join("");
    topicsEl.querySelectorAll("[data-topic]").forEach((btn) => {
      btn.onclick = () => {
        searchForm.topic.value = btn.dataset.topic;
        searchForm.requestSubmit();
      };
    });
  }

  function buildQueryString(params) {
    if (!params) return "";
    const search = new URLSearchParams();
    for (const [key, value] of Object.entries(params)) {
      const trimmed = String(value ?? "").trim();
      if (trimmed) search.set(key, trimmed);
    }
    const encoded = search.toString();
    return encoded ? `?${encoded}` : "";
  }

  async function load(params = null) {
    const res = await apiFetch(`/api/knowledge${buildQueryString(params)}`);
    if (!res.ok) return;
    const j = await res.json();
    const notes = j.notes || [];
    if (!params) renderTopics(notes);
    renderNotes(notes);
  }

  searchForm.onsubmit = async (e) => {
    e.preventDefault();
    const d = Object.fromEntries(new FormData(searchForm));
    await load(d);
    searchForm.querySelector("[role=alert]").textContent = `Showing ${allNotes.length} notes.`;
  };

  document.getElementById("captureNote").onsubmit = async (e) => {
    e.preventDefault();
    const f = e.currentTarget;
    const d = Object.fromEntries(new FormData(f));
    const res = await apiFetch("/api/knowledge", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(d),
    });
    const j = await res.json();
    if (res.ok) {
      f.reset();
      captureModal.close();
      await load();
    } else {
      f.querySelector("[role=alert]").textContent = j.error || "Capture failed.";
    }
  };

  for (const action of ["approve", "reject"]) {
    document.getElementById(`${action}Note`).onsubmit = async (e) => {
      e.preventDefault();
      const f = e.currentTarget;
      const id = f.noteId.value;
      if (!id) return;
      const res = await apiFetch(`/api/knowledge/${encodeURIComponent(id)}/${action}`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}",
      });
      const j = await res.json();
      f.querySelector("[role=alert]").textContent = j.error || (action === "approve" ? "Confirmed." : "Rejected.");
      if (res.ok) await load();
    };
  }

  document.getElementById("openCaptureBtn").onclick = () => captureModal.showModal();
  document.getElementById("closeCaptureBtn").onclick = () => captureModal.close();
  document.getElementById("cancelCaptureBtn").onclick = () => captureModal.close();

  initTheme();
  initAuthBanner(() => load());
  load();
})();
