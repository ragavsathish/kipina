const SLIDE_FRONTMATTER_RE = /^---\s*\n([\s\S]*?)\n---\s*(?:\n|$)/;
const SLIDE_INLINE_RE = /(`[^`]+`|\*\*[^*]+\*\*)/g;
const SLIDE_FENCE_RE = /^```([A-Za-z0-9_-]*)\s*$/;

function stripFrontmatter(raw) {
  const match = raw.match(SLIDE_FRONTMATTER_RE);
  if (!match) return raw;
  const looksYaml = match[1].split("\n").every((line) => !line.trim() || /^\s*[A-Za-z_-]+\s*:/.test(line));
  return looksYaml ? raw.slice(match[0].length) : raw;
}

function splitSlides(text) {
  const raw = stripFrontmatter(String(text || "").replace(/\r/g, "").trim());
  if (!raw) return ["No slide content"];
  const parts = raw
    .split(/^\s*---\s*$/m)
    .map((s) => s.trim())
    .filter(Boolean);
  return parts.length ? parts : ["No slide content"];
}

function appendInline(parent, text) {
  let cursor = 0;
  SLIDE_INLINE_RE.lastIndex = 0;
  let match;
  while ((match = SLIDE_INLINE_RE.exec(text)) !== null) {
    if (match.index > cursor) parent.appendChild(document.createTextNode(text.slice(cursor, match.index)));
    const token = match[0];
    if (token.startsWith("`")) parent.appendChild(domEl("code", null, token.slice(1, -1)));
    else parent.appendChild(domEl("strong", null, token.slice(2, -2)));
    cursor = match.index + token.length;
  }
  if (cursor < text.length) parent.appendChild(document.createTextNode(text.slice(cursor)));
}

function appendRichLine(tag, text, parent) {
  const el = domEl(tag);
  appendInline(el, text);
  parent.appendChild(el);
}

function parseSlideBlocks(markdown) {
  const lines = String(markdown || "").split("\n");
  const blocks = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    const fence = line.trim().match(SLIDE_FENCE_RE);
    if (fence) {
      const lang = (fence[1] || "").toLowerCase();
      const buf = [];
      i++;
      while (i < lines.length && lines[i].trim() !== "```") {
        buf.push(lines[i]);
        i++;
      }
      blocks.push({ type: "code", lang, text: buf.join("\n") });
      i++;
      continue;
    }
    blocks.push({ type: "line", text: line });
    i++;
  }
  return blocks;
}

function appendCodeBlock(stage, block) {
  if (block.lang === "mermaid" && window.KipinaDiagram) {
    const box = domEl("div", { class: "slide-diagram" });
    box.appendChild(window.KipinaDiagram.renderSvg(block.text, "Slide diagram"));
    stage.appendChild(box);
    return;
  }
  const pre = domEl("pre", { class: "slide-code" });
  pre.appendChild(domEl("code", null, block.text));
  stage.appendChild(pre);
}

function flushList(stage, list) {
  if (!list.items.length) return;
  const tag = list.ordered ? "ol" : "ul";
  const node = domEl(tag);
  list.items.forEach((item) => appendRichLine("li", item, node));
  stage.appendChild(node);
  list.items = [];
  list.ordered = null;
}

function appendListItem(stage, list, item, ordered) {
  if (list.ordered === !ordered) flushList(stage, list);
  list.ordered = ordered;
  list.items.push(item);
}

function handleMarkdownLine(stage, list, rawLine) {
  const trimmed = rawLine.trim();
  if (!trimmed) return flushList(stage, list);
  const heading = trimmed.match(/^(#{1,3})\s+(.+)$/);
  if (heading) {
    flushList(stage, list);
    return appendRichLine("h" + heading[1].length, heading[2], stage);
  }
  const bullet = trimmed.match(/^[-*]\s+(.+)$/);
  if (bullet) return appendListItem(stage, list, bullet[1], false);
  const num = trimmed.match(/^\d+\.\s+(.+)$/);
  if (num) return appendListItem(stage, list, num[1], true);
  flushList(stage, list);
  appendRichLine("p", trimmed, stage);
}

function renderSlideStage(markdown) {
  const stage = domEl("section", { class: "slide-stage", "aria-live": "polite" });
  const list = { ordered: null, items: [] };
  parseSlideBlocks(markdown).forEach((block) => {
    if (block.type === "code") {
      flushList(stage, list);
      appendCodeBlock(stage, block);
    } else {
      handleMarkdownLine(stage, list, block.text);
    }
  });
  flushList(stage, list);
  return stage;
}

function buildNavBar(count, index) {
  const nav = domEl("div", { class: "slide-nav" });
  const buttons = domEl("div", { class: "row" });
  const prevBtn = domEl("button", { type: "button", id: "prevS" }, "Prev");
  const nextBtn = domEl("button", { type: "button", id: "nextS" }, "Next");
  const counter = domEl("span", { class: "slide-counter" }, `Slide ${index + 1} / ${count}`);
  prevBtn.disabled = index === 0;
  nextBtn.disabled = index >= count - 1;
  prevBtn.onclick = () => stepSlide(-1);
  nextBtn.onclick = () => stepSlide(1);
  buttons.append(prevBtn, nextBtn, counter);

  const dots = domEl("div", { class: "dots" });
  for (let i = 0; i < count; i++) {
    const dot = domEl("button", {
      type: "button",
      class: "dot-btn" + (i === index ? " on" : ""),
      "aria-label": `Go to slide ${i + 1}`,
    });
    dot.onclick = () => goToSlide(i);
    dots.appendChild(dot);
  }
  nav.append(buttons, dots);
  return nav;
}

function goToSlide(nextIndex) {
  const list = splitSlides(state.artifact && state.artifact.content);
  const clamped = Math.max(0, Math.min(list.length - 1, nextIndex));
  if (clamped === state.slide) return;
  state.slide = clamped;
  renderApp();
  emitSize();
}

function stepSlide(delta) {
  goToSlide(state.slide + delta);
}

const EDITABLE_TAGS = new Set(["INPUT", "TEXTAREA", "SELECT"]);
const SLIDE_KEY_DELTAS = { ArrowRight: 1, ArrowLeft: -1 };

function handleSlideKeydown(ev) {
  const tag = ev.target ? ev.target.tagName : "";
  if (EDITABLE_TAGS.has(tag)) return;
  const delta = SLIDE_KEY_DELTAS[ev.key];
  if (!delta) return;
  ev.preventDefault();
  stepSlide(delta);
}

document.addEventListener("keydown", handleSlideKeydown);

function renderView(host, artifact) {
  const list = splitSlides(artifact.content);
  state.slide = Math.max(0, Math.min(list.length - 1, state.slide));
  host.textContent = "";
  const deck = domEl("div", { class: "slide-deck" });
  deck.append(renderSlideStage(list[state.slide]), buildNavBar(list.length, state.slide));
  host.appendChild(deck);
}
