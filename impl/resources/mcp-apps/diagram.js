window.KipinaDiagram = (() => {
  const SVG_NS = "http://www.w3.org/2000/svg";
  const HEADER_RE = /^(?:flowchart|graph)\s+(TD|TB|LR|RL|BT)\b/i;
  const IGNORE_RE = /^(?:%%|subgraph\b|end$|classDef\b|class\b|style\b|click\b|linkStyle\b|direction\b)/i;
  const NODE_RE = /^([A-Za-z0-9_.:-]+)\s*(\[\([\s\S]*?\)\]|\(\[[\s\S]*?\]\)|\[\[[\s\S]*?\]\]|\(\([\s\S]*?\)\)|\[[\s\S]*?\]|\([\s\S]*?\)|\{[\s\S]*?\})$/;
  const EDGE_RE = /--\s+([^->|]+?)\s+-->|-\.\s+([^.|]+?)\s+\.->|==\s+([^=|]+?)\s+==>|\s*(-->|==>|-\.->|->)(?:\|([^|]*)\|)?\s*/g;
  const MAX_LR_COLS = 4;
  let svgSeq = 0;

  function svgEl(tag, attrs, text) {
    const node = document.createElementNS(SVG_NS, tag);
    if (attrs) {
      Object.keys(attrs).forEach((k) => {
        if (attrs[k] !== undefined && attrs[k] !== null) node.setAttribute(k, String(attrs[k]));
      });
    }
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  const DOUBLE_DELIMS = [["([", "])"], ["[(", ")]"], ["[[", "]]"], ["((", "))"]];
  const QUOTE_PAIRS = [['"', '"'], ["'", "'"]];

  function stripPair(text, pairs) {
    const match = pairs.find(([open, close]) => text.startsWith(open) && text.endsWith(close));
    return match ? text.slice(match[0].length, text.length - match[1].length) : null;
  }

  function stripQuotes(text) {
    const unwrapped = stripPair(text, QUOTE_PAIRS);
    return (unwrapped === null ? text : unwrapped).trim();
  }

  function unwrapShape(shape) {
    const dbl = stripPair(shape, DOUBLE_DELIMS);
    const inner = dbl !== null ? dbl : shape.slice(1, -1);
    return stripQuotes(inner.trim());
  }

  function parseNodeToken(raw) {
    const clean = String(raw || "").trim().replace(/;+$/, "").trim();
    if (!clean) return null;
    const match = clean.match(NODE_RE);
    if (match) {
      const label = unwrapShape(match[2]) || match[1];
      return { id: match[1], label, bare: false };
    }
    const id = clean.replace(/\s+/g, "_");
    return { id, label: clean, bare: true };
  }

  function registerNode(nodesById, order, parsed) {
    if (!parsed) return null;
    const existing = nodesById.get(parsed.id);
    if (!existing) {
      nodesById.set(parsed.id, { id: parsed.id, label: parsed.label, bare: parsed.bare });
      order.push(parsed.id);
      return parsed.id;
    }
    if (existing.bare && !parsed.bare) {
      existing.label = parsed.label;
      existing.bare = false;
    }
    return existing.id;
  }

  function edgeStyleFor(match) {
    if (match[2] || match[4] === "-.->") return "dashed";
    if (match[3] || match[4] === "==>") return "thick";
    return "solid";
  }

  function classifyEdge(match) {
    const label = String(match[1] || match[2] || match[3] || match[5] || "").trim();
    return { label, style: edgeStyleFor(match) };
  }

  function tokenizeEdgeLine(line) {
    EDGE_RE.lastIndex = 0;
    const segments = [];
    const edges = [];
    let cursor = 0;
    let m;
    while ((m = EDGE_RE.exec(line)) !== null) {
      segments.push(line.slice(cursor, m.index).trim());
      edges.push(classifyEdge(m));
      cursor = m.index + m[0].length;
    }
    if (!edges.length) return null;
    segments.push(line.slice(cursor).trim());
    return { segments, edges };
  }

  function cleanLines(source) {
    return String(source || "")
      .replace(/\r/g, "")
      .split("\n")
      .map((l) => l.trim())
      .filter((l) => l && !IGNORE_RE.test(l));
  }

  function consumeHeader(lines) {
    if (!lines.length) return { direction: "TD", body: [] };
    const m = lines[0].match(HEADER_RE);
    if (!m) return { direction: lines.length <= 3 ? "TD" : "LR", body: lines };
    return { direction: m[1].toUpperCase(), body: lines.slice(1) };
  }

  function addParsedLine(line, nodesById, order, edgeList) {
    const parsed = tokenizeEdgeLine(line);
    if (!parsed) {
      registerNode(nodesById, order, parseNodeToken(line));
      return;
    }
    const ids = parsed.segments.map((seg) => registerNode(nodesById, order, parseNodeToken(seg)));
    for (let i = 0; i < parsed.edges.length; i++) {
      if (ids[i] && ids[i + 1]) {
        edgeList.push({
          from: ids[i],
          to: ids[i + 1],
          label: parsed.edges[i].label,
          style: parsed.edges[i].style,
        });
      }
    }
  }

  function parseMermaid(source) {
    const { direction, body } = consumeHeader(cleanLines(source));
    const nodesById = new Map();
    const order = [];
    const edges = [];
    body.forEach((line) => addParsedLine(line, nodesById, order, edges));
    if (!order.length) {
      registerNode(nodesById, order, { id: "empty", label: "Waiting for response", bare: false });
    }
    return { direction, nodes: order.map((id) => nodesById.get(id)), edges };
  }

  function splitLongWord(word, maxChars) {
    if (word.length <= maxChars) return [word];
    const parts = [];
    for (let i = 0; i < word.length; i += maxChars) parts.push(word.slice(i, i + maxChars));
    return parts;
  }

  function wrapLabel(label, maxChars) {
    const words = String(label || "").split(/\s+/).filter(Boolean);
    if (!words.length) return [""];
    const lines = [];
    let current = "";
    words.forEach((w) => {
      splitLongWord(w, maxChars).forEach((chunk) => {
        const next = current ? current + " " + chunk : chunk;
        if (next.length > maxChars && current) {
          lines.push(current);
          current = chunk;
        } else {
          current = next;
        }
      });
    });
    if (current) lines.push(current);
    return lines;
  }

  function wrapCharsFor(label) {
    return String(label || "").length > 26 ? 34 : 24;
  }

  function sizeNode(node, horizontal) {
    const lines = wrapLabel(node.label, wrapCharsFor(node.label));
    const maxLen = lines.reduce((acc, l) => Math.max(acc, l.length), 6);
    const minW = horizontal ? 156 : 220;
    return {
      id: node.id,
      lines,
      w: Math.max(minW, Math.min(320, Math.ceil(maxLen * 7.6 + 38))),
      h: Math.max(58, lines.length * 18 + 24),
    };
  }

  function buildGraph(nodes, edges) {
    const adj = new Map();
    const indeg = new Map();
    nodes.forEach((n) => { adj.set(n.id, []); indeg.set(n.id, 0); });
    edges.forEach((e) => {
      if (!adj.has(e.from) || !indeg.has(e.to)) return;
      adj.get(e.from).push(e.to);
      indeg.set(e.to, indeg.get(e.to) + 1);
    });
    return { adj, indeg };
  }

  function relaxNeighbors(ctx, curr) {
    const nextRank = Math.min(ctx.maxRank, (ctx.rank.get(curr) || 0) + 1);
    (ctx.adj.get(curr) || []).forEach((nxt) => {
      if (ctx.rank.has(nxt) && ctx.rank.get(nxt) >= nextRank) return;
      ctx.rank.set(nxt, nextRank);
      if (ctx.queue.length < ctx.queueCap) ctx.queue.push(nxt);
    });
  }

  function assignRanks(nodes, edges) {
    const { adj, indeg } = buildGraph(nodes, edges);
    const rank = new Map();
    const queue = nodes.filter((n) => indeg.get(n.id) === 0).map((n) => n.id);
    if (!queue.length && nodes.length) queue.push(nodes[0].id);
    queue.forEach((id) => rank.set(id, 0));
    const ctx = { adj, rank, queue, maxRank: Math.max(1, nodes.length), queueCap: nodes.length * nodes.length + 10 };
    for (let i = 0; i < queue.length; i++) relaxNeighbors(ctx, queue[i]);
    nodes.forEach((n, idx) => { if (!rank.has(n.id)) rank.set(n.id, idx); });
    return rank;
  }

  function groupByRank(sized, rankMap) {
    const groups = new Map();
    sized.forEach((n) => {
      const r = rankMap.get(n.id) || 0;
      if (!groups.has(r)) groups.set(r, []);
      groups.get(r).push(n);
    });
    return Array.from(groups.keys())
      .sort((a, b) => a - b)
      .map((k) => groups.get(k));
  }

  function layoutVertical(rows, reverse, hasEdgeLabels) {
    const ordered = reverse ? rows.slice().reverse() : rows;
    const colGap = 28;
    const rowGap = hasEdgeLabels ? 54 : 42;
    const rowWidths = ordered.map((r) => r.reduce((s, n) => s + n.w, 0) + colGap * (r.length - 1));
    const maxW = Math.max(...rowWidths, 200);
    const boxes = new Map();
    let y = 0;
    ordered.forEach((row, idx) => {
      let x = (maxW - rowWidths[idx]) / 2;
      const rowH = Math.max(...row.map((n) => n.h));
      row.forEach((n) => {
        boxes.set(n.id, Object.assign({}, n, { x, y: y + (rowH - n.h) / 2, row: idx, col: 0 }));
        x += n.w + colGap;
      });
      y += rowH + rowGap;
    });
    return boxes;
  }

  function chunkRows(cols, size) {
    const bands = [];
    for (let i = 0; i < cols.length; i += size) bands.push(cols.slice(i, i + size));
    return bands;
  }

  function layoutHorizontal(cols, reverse, hasEdgeLabels) {
    const seq = reverse ? cols.slice().reverse() : cols;
    const bands = chunkRows(seq, MAX_LR_COLS);
    const colGap = hasEdgeLabels ? 68 : 42;
    const bandGap = 48;
    const boxes = new Map();
    let y = 0;
    bands.forEach((band, bIdx) => {
      let x = 0;
      const bandH = Math.max(...band.map((col) => col.reduce((s, n) => s + n.h, 0) + 20 * (col.length - 1)));
      band.forEach((col, cIdx) => {
        const colW = Math.max(...col.map((n) => n.w));
        const colH = col.reduce((s, n) => s + n.h, 0) + 20 * (col.length - 1);
        let ny = y + (bandH - colH) / 2;
        col.forEach((n) => {
          boxes.set(n.id, Object.assign({}, n, { x: x + (colW - n.w) / 2, y: ny, row: bIdx, col: cIdx }));
          ny += n.h + 20;
        });
        x += colW + colGap;
      });
      y += bandH + bandGap;
    });
    return boxes;
  }

  function edgePath(a, b, horizontal) {
    const ax = a.x + a.w / 2;
    const ay = a.y + a.h / 2;
    const bx = b.x + b.w / 2;
    const by = b.y + b.h / 2;
    if (horizontal && a.row === b.row) {
      const goRight = bx >= ax;
      const sx = goRight ? a.x + a.w : a.x;
      const ex = goRight ? b.x - 2 : b.x + b.w + 2;
      return { d: `M${sx},${ay} L${ex},${by}`, mx: (sx + ex) / 2, my: (ay + by) / 2 };
    }
    const sy = by >= ay ? a.y + a.h : a.y;
    const ey = by >= ay ? b.y - 2 : b.y + b.h + 2;
    const midY = (sy + ey) / 2;
    const d = Math.abs(ax - bx) < 2
      ? `M${ax},${sy} L${bx},${ey}`
      : `M${ax},${sy} C${ax},${midY} ${bx},${midY} ${bx},${ey}`;
    return { d, mx: (ax + bx) / 2, my: midY };
  }

  function computeBounds(boxes, pills) {
    let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
    boxes.forEach((b) => {
      minX = Math.min(minX, b.x);
      minY = Math.min(minY, b.y);
      maxX = Math.max(maxX, b.x + b.w);
      maxY = Math.max(maxY, b.y + b.h);
    });
    pills.forEach((p) => {
      minX = Math.min(minX, p.x);
      minY = Math.min(minY, p.y);
      maxX = Math.max(maxX, p.x + p.w);
      maxY = Math.max(maxY, p.y + p.h);
    });
    const pad = 24;
    return {
      ox: pad - minX,
      oy: pad - minY,
      w: Math.max(240, Math.ceil(maxX - minX + pad * 2)),
      h: Math.max(96, Math.ceil(maxY - minY + pad * 2)),
    };
  }

  function buildEdgeNode(edge, pathInfo, markerId) {
    const attrs = {
      d: pathInfo.d,
      fill: "none",
      stroke: "var(--muted)",
      "stroke-width": edge.style === "thick" ? "2.4" : "1.4",
      "marker-end": `url(#${markerId})`,
    };
    if (edge.style === "dashed") attrs["stroke-dasharray"] = "5 4";
    return svgEl("path", attrs);
  }

  function buildNodeGroup(box) {
    const g = svgEl("g");
    g.appendChild(svgEl("rect", {
      x: box.x,
      y: box.y,
      width: box.w,
      height: box.h,
      rx: 4,
      fill: "var(--raised)",
      stroke: "var(--strong)",
      "stroke-width": "1.2",
    }));
    const lineH = 18;
    const startY = box.y + box.h / 2 - ((box.lines.length - 1) * lineH) / 2 + 4;
    const txt = svgEl("text", {
      x: box.x + box.w / 2,
      y: startY,
      "text-anchor": "middle",
      fill: "var(--text)",
      "font-size": "12",
      "font-family": '"Source Code Pro",ui-monospace,SFMono-Regular,Menlo,Consolas,monospace',
    });
    box.lines.forEach((line, i) => {
      txt.appendChild(svgEl("tspan", { x: box.x + box.w / 2, dy: i === 0 ? 0 : lineH }, line));
    });
    g.appendChild(txt);
    return g;
  }

  function buildPillGroup(pill) {
    const g = svgEl("g");
    g.appendChild(svgEl("rect", {
      x: pill.x,
      y: pill.y,
      width: pill.w,
      height: pill.h,
      rx: 4,
      fill: "var(--surface)",
      stroke: "var(--border)",
      "stroke-width": "1",
    }));
    g.appendChild(svgEl("text", {
      x: pill.x + pill.w / 2,
      y: pill.y + pill.h / 2 + 3.5,
      "text-anchor": "middle",
      fill: "var(--muted)",
      "font-size": "10",
      "font-family": '"Source Code Pro",ui-monospace,SFMono-Regular,Menlo,Consolas,monospace',
    }, pill.label));
    return g;
  }

  function buildLayout(parsed) {
    const horizontal = parsed.direction === "LR" || parsed.direction === "RL";
    const sized = parsed.nodes.map((node) => sizeNode(node, horizontal));
    const ranks = groupByRank(sized, assignRanks(parsed.nodes, parsed.edges));
    const hasLabels = parsed.edges.some((e) => Boolean(e.label));
    const boxes = horizontal
      ? layoutHorizontal(ranks, parsed.direction === "RL", hasLabels)
      : layoutVertical(ranks, parsed.direction === "BT", hasLabels);
    return { boxes, horizontal };
  }

  function collectEdgesAndPills(edges, boxes, horizontal) {
    const edgeInfos = [];
    const pills = [];
    edges.forEach((e) => {
      const a = boxes.get(e.from);
      const b = boxes.get(e.to);
      if (!a || !b) return;
      const pathInfo = edgePath(a, b, horizontal);
      edgeInfos.push({ edge: e, pathInfo });
      if (e.label) {
        const pw = Math.max(48, Math.ceil(e.label.length * 6.8 + 18));
        pills.push({ label: e.label, x: pathInfo.mx - pw / 2, y: pathInfo.my - 9, w: pw, h: 18 });
      }
    });
    return { edgeInfos, pills };
  }

  function buildArrowDefs(markerId) {
    const defs = svgEl("defs");
    const marker = svgEl("marker", {
      id: markerId,
      viewBox: "0 0 10 10",
      markerWidth: 9,
      markerHeight: 9,
      refX: 8,
      refY: 5,
      orient: "auto",
    });
    marker.appendChild(svgEl("path", {
      d: "M 1 1 L 8 5 L 1 9",
      fill: "none",
      stroke: "var(--muted)",
      "stroke-width": "1.5",
      "stroke-linecap": "round",
      "stroke-linejoin": "round",
    }));
    defs.appendChild(marker);
    return defs;
  }

  function renderSvg(source, label) {
    const parsed = parseMermaid(source);
    const { boxes, horizontal } = buildLayout(parsed);
    const { edgeInfos, pills } = collectEdgesAndPills(parsed.edges, boxes, horizontal);
    const bounds = computeBounds(boxes, pills);
    const markerId = "kip-arr-" + (++svgSeq);
    const svg = svgEl("svg", {
      class: "diagram-svg",
      width: "100%",
      height: "auto",
      viewBox: `0 0 ${bounds.w} ${bounds.h}`,
      preserveAspectRatio: "xMidYMid meet",
      role: "img",
      "aria-label": label || "Diagram",
      style: `max-width:${bounds.w}px`,
    });
    svg.appendChild(buildArrowDefs(markerId));
    const layer = svgEl("g", { transform: `translate(${bounds.ox},${bounds.oy})` });
    edgeInfos.forEach(({ edge, pathInfo }) => layer.appendChild(buildEdgeNode(edge, pathInfo, markerId)));
    pills.forEach((pill) => layer.appendChild(buildPillGroup(pill)));
    boxes.forEach((box) => layer.appendChild(buildNodeGroup(box)));
    svg.appendChild(layer);
    return svg;
  }

  function renderDiagram(host, artifact) {
    host.textContent = "";
    const wrap = domEl("div", { class: "box diagram-wrap" });
    wrap.appendChild(renderSvg(artifact.content || "", artifact.title || "Diagram"));
    host.appendChild(wrap);
  }

  return { parseMermaid, renderSvg, renderDiagram };
})();
