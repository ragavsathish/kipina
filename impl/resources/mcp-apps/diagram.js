/* Modular multi-diagram SVG renderer: flowchart/graph, sequenceDiagram, stateDiagram-v2, and plain text */
window.KipinaDiagram = (() => {
  const SVG_NS = "http://www.w3.org/2000/svg";
  const FLOW_HEADER_RE = /^(?:flowchart|graph)\s+(TD|TB|LR|RL|BT)\b/i;
  const SEQ_HEADER_RE = /^sequenceDiagram\b/i;
  const STATE_HEADER_RE = /^stateDiagram(?:-v2)?\b/i;
  const IGNORE_RE = /^(?:%%|subgraph\b|end$|classDef\b|class\b|style\b|click\b|linkStyle\b|direction\b|note\b)/i;
  const NODE_RE = /^([A-Za-z0-9_.:-]+)\s*(\[\([\s\S]*?\)\]|\(\[[\s\S]*?\]\)|\[\[[\s\S]*?\]\]|\(\([\s\S]*?\)\)|\[[\s\S]*?\]|\([\s\S]*?\)|\{[\s\S]*?\})$/;
  const EDGE_RE = /--\s+([^->|]+?)\s+-->|-\.\s+([^.|]+?)\s+\.->|==\s+([^=|]+?)\s+==>|\s*(-->|==>|-\.->|->)(?:\|([^|]*)\|)?\s*/g;
  const PARTICIPANT_RE = /^(?:participant|actor)\s+([A-Za-z0-9_.-]+)(?:\s+as\s+(.+))?$/i;
  const SEQ_MSG_RE = /^([A-Za-z0-9_.-]+?)\s*(-->>|->>|-->|->)\s*([A-Za-z0-9_.-]+)\s*:\s*(.*)$/;
  const STATE_ALIAS_RE = /^state\s+"([^"]+)"\s+as\s+([A-Za-z0-9_.-]+)$/i;
  const STATE_TRANS_RE = /^(\[\*\]|[A-Za-z0-9_.-]+)\s*-->\s*(\[\*\]|[A-Za-z0-9_.-]+)(?:\s*:\s*(.*))?$/;
  const DOUBLE_DELIMS = [["([", "])"], ["[(", ")]"], ["[[", "]]"], ["((", "))"]];
  const QUOTE_PAIRS = [['"', '"'], ["'", "'"]];
  const FONT = '"Source Code Pro",ui-monospace,SFMono-Regular,Menlo,Consolas,monospace';
  let svgSeq = 0;

  function svgEl(tag, attrs, text) {
    const node = document.createElementNS(SVG_NS, tag);
    Object.entries(attrs || {}).forEach(([k, v]) => {
      if (v != null) node.setAttribute(k, String(v));
    });
    if (text != null) node.textContent = String(text);
    return node;
  }

  function cleanLines(source) {
    return String(source || "").replace(/\r/g, "").split("\n")
      .map((l) => l.trim()).filter((l) => l && !IGNORE_RE.test(l));
  }

  function stripPair(text, pairs) {
    const pair = pairs.find(([o, c]) => text.startsWith(o) && text.endsWith(c));
    return pair ? text.slice(pair[0].length, text.length - pair[1].length) : null;
  }

  function unwrapShape(shape) {
    const inner = (stripPair(shape, DOUBLE_DELIMS) ?? shape.slice(1, -1)).trim();
    return (stripPair(inner, QUOTE_PAIRS) ?? inner).trim();
  }

  function registerNode(graph, parsed) {
    if (!parsed) return null;
    const prev = graph.map.get(parsed.id);
    if (!prev) {
      graph.map.set(parsed.id, { kind: "box", ...parsed });
      graph.order.push(parsed.id);
      return parsed.id;
    }
    if (prev.bare && !parsed.bare) Object.assign(prev, { label: parsed.label, bare: false });
    if (parsed.kind && parsed.kind !== "box") prev.kind = parsed.kind;
    return prev.id;
  }

  function newGraph() {
    return { map: new Map(), order: [], edges: [], counter: { n: 0 } };
  }

  function parseNodeToken(raw) {
    const clean = String(raw || "").trim().replace(/;+$/, "").trim();
    if (!clean) return null;
    const m = clean.match(NODE_RE);
    if (m) return { id: m[1], label: unwrapShape(m[2]) || m[1], bare: false, kind: "box" };
    return { id: clean.replace(/\s+/g, "_"), label: clean, bare: true, kind: "box" };
  }

  function edgeStyle(m) {
    if (m[2] || m[4] === "-.->") return "dashed";
    return m[3] || m[4] === "==>" ? "thick" : "solid";
  }

  function tokenizeEdgeLine(line) {
    EDGE_RE.lastIndex = 0;
    const segments = [];
    const edges = [];
    let cursor = 0;
    let m;
    while ((m = EDGE_RE.exec(line)) !== null) {
      segments.push(line.slice(cursor, m.index).trim());
      edges.push({ label: [m[1], m[2], m[3], m[5]].find(Boolean)?.trim() ?? "", style: edgeStyle(m) });
      cursor = m.index + m[0].length;
    }
    if (!edges.length) return null;
    segments.push(line.slice(cursor).trim());
    return { segments, edges };
  }

  function addFlowLine(graph, line) {
    const parsed = tokenizeEdgeLine(line);
    if (!parsed) return registerNode(graph, parseNodeToken(line));
    const ids = parsed.segments.map((seg) => registerNode(graph, parseNodeToken(seg)));
    parsed.edges.forEach((edge, i) => {
      if (ids[i] && ids[i + 1]) graph.edges.push({ from: ids[i], to: ids[i + 1], ...edge });
    });
  }

  function parseFlowchart(lines, explicitDir) {
    const graph = newGraph();
    const direction = explicitDir ? explicitDir.toUpperCase() : (lines.length <= 3 ? "TD" : "LR");
    lines.forEach((line) => addFlowLine(graph, line));
    if (!graph.order.length) registerNode(graph, { id: "empty", label: "Waiting for response", bare: false });
    return { kind: "flowchart", direction, nodes: graph.order.map((id) => graph.map.get(id)), edges: graph.edges };
  }

  function parseSequence(lines) {
    const graph = newGraph();
    const ensure = (id, label) => registerNode(graph, { id, label: label ?? id, bare: !label });
    lines.forEach((line) => {
      const pm = line.match(PARTICIPANT_RE);
      if (pm) return ensure(pm[1], pm[2]?.trim() ?? pm[1]);
      const mm = line.match(SEQ_MSG_RE);
      if (!mm) return;
      ensure(mm[1], null);
      ensure(mm[3], null);
      graph.edges.push({ from: mm[1], to: mm[3], label: mm[4].trim(), style: mm[2].startsWith("--") ? "dashed" : "solid" });
    });
    if (!graph.order.length) ensure("empty", "No sequence steps");
    return { kind: "sequence", participants: graph.order.map((id) => graph.map.get(id)), messages: graph.edges };
  }

  function resolveState(graph, token, isSource) {
    if (token !== "[*]") return registerNode(graph, { id: token, label: token, bare: true, kind: "state" });
    const kind = isSource ? "start" : "end";
    return registerNode(graph, { id: `__${kind}_${graph.counter.n++}`, label: "", bare: false, kind });
  }

  function parseStateDiagram(lines) {
    const graph = newGraph();
    lines.forEach((line) => {
      const am = line.match(STATE_ALIAS_RE);
      if (am) return registerNode(graph, { id: am[2], label: am[1], bare: false, kind: "state" });
      const tm = line.match(STATE_TRANS_RE);
      if (!tm) return;
      graph.edges.push({
        from: resolveState(graph, tm[1], true),
        to: resolveState(graph, tm[2], false),
        label: (tm[3] ?? "").trim(),
        style: "solid",
      });
    });
    if (!graph.order.length) registerNode(graph, { id: "empty", label: "No states", bare: false, kind: "state" });
    return { kind: "state", direction: "TD", nodes: graph.order.map((id) => graph.map.get(id)), edges: graph.edges };
  }

  function parseMermaid(source) {
    const lines = cleanLines(source);
    if (!lines.length) return parseFlowchart([], "TD");
    const [head, ...rest] = lines;
    if (SEQ_HEADER_RE.test(head)) return parseSequence(rest);
    if (STATE_HEADER_RE.test(head)) return parseStateDiagram(rest);
    const fm = head.match(FLOW_HEADER_RE);
    return fm ? parseFlowchart(rest, fm[1]) : parseFlowchart(lines, null);
  }

  function wrapLabel(label, maxChars) {
    const words = String(label || "").split(/\s+/).filter(Boolean);
    const lines = [];
    let current = "";
    words.forEach((word) => {
      const next = current ? `${current} ${word}` : word;
      if (next.length > maxChars && current) {
        lines.push(current);
        current = word;
      } else {
        current = next;
      }
    });
    if (current) lines.push(current);
    return lines.length ? lines : [""];
  }

  function sizeNode(node, horizontal) {
    if (node.kind === "start" || node.kind === "end") return { id: node.id, kind: node.kind, lines: [], w: 32, h: 32 };
    const lines = wrapLabel(node.label, String(node.label || "").length > 26 ? 34 : 24);
    const maxLen = Math.max(6, ...lines.map((l) => l.length));
    return { id: node.id, kind: node.kind, lines, w: Math.max(horizontal ? 156 : 200, Math.min(320, Math.ceil(maxLen * 7.6 + 38))), h: Math.max(54, lines.length * 18 + 24) };
  }

  function assignRanks(nodes, edges) {
    const adj = new Map(nodes.map((n) => [n.id, []]));
    const indeg = new Map(nodes.map((n) => [n.id, 0]));
    edges.forEach((e) => {
      if (adj.has(e.from) && indeg.has(e.to)) {
        adj.get(e.from).push(e.to);
        indeg.set(e.to, indeg.get(e.to) + 1);
      }
    });
    const queue = nodes.filter((n) => indeg.get(n.id) === 0).map((n) => n.id);
    if (!queue.length && nodes.length) queue.push(nodes[0].id);
    const rank = new Map(queue.map((id) => [id, 0]));
    const cap = nodes.length * nodes.length + 10;
    queue.forEach((curr) => {
      const nextR = Math.min(Math.max(1, nodes.length), (rank.get(curr) ?? 0) + 1);
      adj.get(curr).forEach((nxt) => {
        if ((rank.get(nxt) ?? -1) < nextR && queue.length < cap) {
          rank.set(nxt, nextR);
          queue.push(nxt);
        }
      });
    });
    nodes.forEach((n, idx) => { if (!rank.has(n.id)) rank.set(n.id, idx); });
    return rank;
  }

  function groupByRank(sized, rankMap) {
    const groups = new Map();
    sized.forEach((n) => {
      const r = rankMap.get(n.id) ?? 0;
      if (!groups.has(r)) groups.set(r, []);
      groups.get(r).push(n);
    });
    return [...groups.keys()].sort((a, b) => a - b).map((k) => groups.get(k));
  }

  function layoutVertical(rows, reverse, labeled) {
    const ordered = reverse ? [...rows].reverse() : rows;
    const colGap = 28;
    const rowGap = labeled ? 54 : 42;
    const widths = ordered.map((r) => r.reduce((s, n) => s + n.w, 0) + colGap * (r.length - 1));
    const maxW = Math.max(200, ...widths);
    const boxes = new Map();
    let y = 0;
    ordered.forEach((row, idx) => {
      let x = (maxW - widths[idx]) / 2;
      const rowH = Math.max(...row.map((n) => n.h));
      row.forEach((n) => {
        boxes.set(n.id, { ...n, x, y: y + (rowH - n.h) / 2, row: idx });
        x += n.w + colGap;
      });
      y += rowH + rowGap;
    });
    return boxes;
  }

  function layoutHorizontal(cols, reverse, labeled) {
    const seq = reverse ? [...cols].reverse() : cols;
    const colGap = labeled ? 68 : 42;
    const boxes = new Map();
    let x = 0;
    const maxH = Math.max(...seq.map((col) => col.reduce((s, n) => s + n.h, 0) + 20 * (col.length - 1)));
    seq.forEach((col, cIdx) => {
      const colW = Math.max(...col.map((n) => n.w));
      const colH = col.reduce((s, n) => s + n.h, 0) + 20 * (col.length - 1);
      let y = (maxH - colH) / 2;
      col.forEach((n) => {
        boxes.set(n.id, { ...n, x: x + (colW - n.w) / 2, y, row: 0, col: cIdx });
        y += n.h + 20;
      });
      x += colW + colGap;
    });
    return boxes;
  }

  function centerOf(box) {
    return [box.x + box.w / 2, box.y + box.h / 2];
  }

  function edgePath(a, b, horizontal) {
    const [ax, ay] = centerOf(a);
    const [bx, by] = centerOf(b);
    if (horizontal) {
      const sx = bx >= ax ? a.x + a.w : a.x;
      const ex = bx >= ax ? b.x - 2 : b.x + b.w + 2;
      return { d: `M${sx},${ay} L${ex},${by}`, mx: (sx + ex) / 2, my: (ay + by) / 2 };
    }
    const sy = by >= ay ? a.y + a.h : a.y;
    const ey = by >= ay ? b.y - 2 : b.y + b.h + 2;
    const midY = (sy + ey) / 2;
    return { d: Math.abs(ax - bx) < 2 ? `M${ax},${sy} L${bx},${ey}` : `M${ax},${sy} C${ax},${midY} ${bx},${midY} ${bx},${ey}`, mx: (ax + bx) / 2, my: midY };
  }

  function computeBounds(items) {
    const xs = items.flatMap((r) => [r.x, r.x + r.w]);
    const ys = items.flatMap((r) => [r.y, r.y + r.h]);
    const minX = Math.min(...xs);
    const minY = Math.min(...ys);
    return { ox: 24 - minX, oy: 24 - minY, w: Math.max(240, Math.ceil(Math.max(...xs) - minX + 48)), h: Math.max(96, Math.ceil(Math.max(...ys) - minY + 48)) };
  }

  function buildSvgRoot(w, h, label, markerId) {
    const svg = svgEl("svg", {
      class: "diagram-svg", width: "100%", height: "auto",
      viewBox: `0 0 ${w} ${h}`, preserveAspectRatio: "xMidYMid meet",
      role: "img", "aria-label": label || "Diagram", style: `max-width:${w}px`,
    });
    const defs = svgEl("defs");
    const marker = svgEl("marker", { id: markerId, viewBox: "0 0 10 10", markerWidth: 9, markerHeight: 9, refX: 8, refY: 5, orient: "auto" });
    marker.appendChild(svgEl("path", { d: "M 1 1 L 8 5 L 1 9", fill: "none", stroke: "var(--muted)", "stroke-width": "1.5", "stroke-linecap": "round", "stroke-linejoin": "round" }));
    defs.appendChild(marker);
    svg.appendChild(defs);
    return svg;
  }

  function buildNodeShape(box) {
    const g = svgEl("g");
    const [cx, cy] = centerOf(box);
    if (box.kind === "start") {
      g.appendChild(svgEl("circle", { cx, cy, r: 10, fill: "var(--accent)", stroke: "var(--strong)", "stroke-width": "1.2" }));
      return g;
    }
    if (box.kind === "end") {
      g.appendChild(svgEl("circle", { cx, cy, r: 12, fill: "none", stroke: "var(--accent)", "stroke-width": "1.8" }));
      g.appendChild(svgEl("circle", { cx, cy, r: 6, fill: "var(--accent)" }));
      return g;
    }
    g.appendChild(svgEl("rect", { x: box.x, y: box.y, width: box.w, height: box.h, rx: 4, fill: "var(--raised)", stroke: "var(--strong)", "stroke-width": "1.2" }));
    const txt = svgEl("text", { x: cx, y: cy - (box.lines.length - 1) * 9 + 4, "text-anchor": "middle", fill: "var(--text)", "font-size": "12", "font-family": FONT });
    box.lines.forEach((line, i) => txt.appendChild(svgEl("tspan", { x: cx, dy: i ? 18 : 0 }, line)));
    g.appendChild(txt);
    return g;
  }

  function buildPillGroup(pill) {
    const g = svgEl("g");
    g.appendChild(svgEl("rect", { x: pill.x, y: pill.y, width: pill.w, height: pill.h, rx: 4, fill: "var(--surface)", stroke: "var(--border)", "stroke-width": "1" }));
    g.appendChild(svgEl("text", { x: pill.x + pill.w / 2, y: pill.y + 12.5, "text-anchor": "middle", fill: "var(--muted)", "font-size": "10", "font-family": FONT }, pill.label));
    return g;
  }

  function renderGraphSvg(parsed, label) {
    const horizontal = parsed.direction === "LR" || parsed.direction === "RL";
    const ranks = groupByRank(parsed.nodes.map((n) => sizeNode(n, horizontal)), assignRanks(parsed.nodes, parsed.edges));
    const labeled = parsed.edges.some((e) => Boolean(e.label));
    const boxes = horizontal ? layoutHorizontal(ranks, parsed.direction === "RL", labeled) : layoutVertical(ranks, parsed.direction === "BT", labeled);
    const pills = [];
    const markerId = `kip-arr-${++svgSeq}`;
    const paths = parsed.edges.map((e) => {
      const info = edgePath(boxes.get(e.from), boxes.get(e.to), horizontal);
      if (e.label) {
        const w = Math.max(48, Math.ceil(e.label.length * 6.8 + 18));
        pills.push({ label: e.label, x: info.mx - w / 2, y: info.my - 9, w, h: 18 });
      }
      return svgEl("path", { d: info.d, fill: "none", stroke: "var(--muted)", "stroke-width": e.style === "thick" ? "2.4" : "1.4", "stroke-dasharray": e.style === "dashed" ? "5 4" : null, "marker-end": `url(#${markerId})` });
    });
    const bounds = computeBounds([...boxes.values(), ...pills]);
    const svg = buildSvgRoot(bounds.w, bounds.h, label, markerId);
    const layer = svgEl("g", { transform: `translate(${bounds.ox},${bounds.oy})` });
    [...paths, ...pills.map(buildPillGroup), ...[...boxes.values()].map(buildNodeShape)].forEach((el) => layer.appendChild(el));
    svg.appendChild(layer);
    return svg;
  }

  function renderSequenceSvg(parsed, label) {
    const colGap = 180, boxW = 136, boxH = 38, topY = 24, rowStep = 52;
    const bottomY = topY + boxH + 34 + Math.max(1, parsed.messages.length) * rowStep;
    const totalW = Math.max(320, 48 + Math.max(1, parsed.participants.length - 1) * colGap + boxW);
    const markerId = `kip-seq-${++svgSeq}`;
    const svg = buildSvgRoot(totalW, bottomY + 24, label, markerId);
    const xs = new Map();
    parsed.participants.forEach((p, i) => {
      const x = 24 + boxW / 2 + i * colGap;
      xs.set(p.id, x);
      svg.appendChild(svgEl("line", { x1: x, y1: topY + boxH, x2: x, y2: bottomY, stroke: "var(--border)", "stroke-width": "1.2", "stroke-dasharray": "4 4" }));
      svg.appendChild(buildNodeShape({ x: x - boxW / 2, y: topY, w: boxW, h: boxH, kind: "box", lines: [p.label] }));
    });
    parsed.messages.forEach((msg, i) => {
      const x1 = xs.get(msg.from);
      const rawX2 = xs.get(msg.to);
      const x2 = rawX2 === x1 ? x1 + 48 : rawX2;
      const y = topY + boxH + 34 + i * rowStep;
      svg.appendChild(svgEl("line", { x1, y1: y, x2, y2: y, stroke: "var(--muted)", "stroke-width": "1.4", "stroke-dasharray": msg.style === "dashed" ? "5 4" : null, "marker-end": `url(#${markerId})` }));
      if (msg.label) svg.appendChild(svgEl("text", { x: (x1 + x2) / 2, y: y - 8, "text-anchor": "middle", fill: "var(--text)", "font-size": "11", "font-family": FONT }, msg.label));
    });
    return svg;
  }

  function renderSvg(source, label) {
    const parsed = parseMermaid(source);
    return parsed.kind === "sequence" ? renderSequenceSvg(parsed, label) : renderGraphSvg(parsed, label);
  }

  function renderDiagram(host, artifact) {
    host.textContent = "";
    const wrap = domEl("div", { class: "box diagram-wrap" });
    wrap.appendChild(renderSvg(artifact.content || "", artifact.title || "Diagram"));
    host.appendChild(wrap);
  }

  return { parseMermaid, renderSvg, renderDiagram };
})();
