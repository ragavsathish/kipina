function buildWaveformSvg(seedLen) {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("class", "audio-svg");
  svg.setAttribute("viewBox", "0 0 285 42");
  svg.setAttribute("role", "img");
  svg.setAttribute("aria-label", "Audio transform waveform");
  for (let i = 0; i < 28; i++) {
    const bh = 10 + ((i * 13 + seedLen) % 28);
    const rect = document.createElementNS(ns, "rect");
    rect.setAttribute("x", String(i * 10));
    rect.setAttribute("y", String((40 - bh) / 2));
    rect.setAttribute("width", "5");
    rect.setAttribute("height", String(bh));
    rect.setAttribute("rx", "2");
    rect.setAttribute("fill", "var(--accent)");
    svg.appendChild(rect);
  }
  return svg;
}

function renderView(host, artifact) {
  const raw = String(artifact.content || "");
  const parts = raw.split(/\n+/).map((s) => s.trim()).filter(Boolean);
  const cards = parts.length ? parts : ["Audio transform ready"];
  host.textContent = "";
  const waveBox = domEl("div", { class: "box audio-wave-box" });
  waveBox.appendChild(buildWaveformSvg(raw.length));
  const grid = domEl("div", { class: "card-grid" });
  cards.forEach((text, i) => {
    const card = domEl("div", { class: "box" });
    card.append(domEl("div", { class: "seg-label" }, "Segment " + (i + 1)), domEl("div", null, text));
    grid.appendChild(card);
  });
  host.append(waveBox, grid);
}
