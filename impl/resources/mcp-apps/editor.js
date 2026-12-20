function renderView(host, artifact) {
  host.textContent = "";
  const wrap = domEl("div", { class: "editor-wrap" });
  const textarea = domEl("textarea", { id: "edText", rows: "7", "aria-label": "Canvas content" });
  textarea.value = artifact.content || "";
  const row = domEl("div", { class: "row" });
  const note = domEl("input", { id: "edNote", class: "editor-note", placeholder: "Edit summary note" });
  const btn = domEl("button", { type: "button", class: "primary", id: "edSave" }, "Save edit");
  btn.onclick = () => saveCurrent(textarea.value, note.value);
  row.append(note, btn);
  wrap.append(textarea, row);
  host.appendChild(wrap);
}
