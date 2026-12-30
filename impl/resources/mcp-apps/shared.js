window.state = window.state || {
  artifact: null,
  slide: 0,
  nextId: 2,
  pending: new Map(),
};

function domEl(tag, attrs, text) {
  const node = document.createElement(tag);
  if (attrs) {
    Object.keys(attrs).forEach((key) => {
      if (attrs[key] !== undefined && attrs[key] !== null) {
        node.setAttribute(key, String(attrs[key]));
      }
    });
  }
  if (text !== undefined && text !== null) node.textContent = String(text);
  return node;
}

function setStatus(msg, kind) {
  const el = document.getElementById("status");
  if (!el) return;
  el.textContent = msg || "";
  el.className = "status" + (kind ? " " + kind : "");
}

function post(msg) {
  window.parent.postMessage(Object.assign({ jsonrpc: "2.0" }, msg), "*");
}

function emitSize() {
  const shell = document.querySelector(".shell");
  const measured = shell ? shell.getBoundingClientRect().height : document.body.scrollHeight;
  const h = Math.max(240, Math.ceil(measured) + 12);
  post({ method: "ui/notifications/size-changed", params: { height: h, width: document.body.scrollWidth } });
}

function callTool(name, args) {
  const id = window.state.nextId++;
  return new Promise((resolve, reject) => {
    window.state.pending.set(id, { resolve, reject });
    post({ id, method: "tools/call", params: { name, arguments: args } });
  });
}

function applyTheme(theme) {
  document.documentElement.dataset.theme = theme === "light" ? "light" : "dark";
}

function artifactId(artifact) {
  return artifact ? artifact.canvasId || artifact.id || "" : "";
}

function promoteCurrent() {
  const a = window.state.artifact;
  const id = artifactId(a);
  if (!a || !id) return;
  setStatus("Promoting insight...", "");
  callTool("promoteCanvasInsight", {
    canvasId: id,
    title: (a.title || "Canvas") + " insight",
    summary: String(a.content || "").slice(0, 220),
  })
    .then(() => setStatus("Insight captured as proposed note.", "ok"))
    .catch((err) => setStatus(err.message || "Promote refused.", "err"));
}

function saveCurrent(text, note) {
  const a = window.state.artifact;
  const id = artifactId(a);
  if (!a || !id) {
    setStatus("Save a canvas first before editing.", "err");
    return;
  }
  setStatus("Saving revision...", "");
  callTool("saveCanvasEdit", {
    canvasId: id,
    content: text,
    summary: note || "Edited in MCP App",
  })
    .then((res) => {
      const sc = res && res.structuredContent;
      if (sc) {
        window.state.artifact = Object.assign({}, a, sc);
        renderApp();
        setStatus("Saved version " + sc.version + ".", "ok");
        emitSize();
      }
    })
    .catch((err) => setStatus(err.message || "Save refused.", "err"));
}

function syncIdleChrome(saved) {
  const utilBar = document.querySelector(".util-bar");
  const sourceToggle = document.getElementById("sourceToggle");
  if (utilBar) utilBar.hidden = !saved;
  if (sourceToggle) sourceToggle.hidden = !saved;
  if (sourceToggle && !saved) sourceToggle.open = false;
  if (saved) document.documentElement.removeAttribute("data-idle");
  else document.documentElement.setAttribute("data-idle", "true");
}

function syncUtilityBar(artifact) {
  const saved = Boolean(artifactId(artifact));
  const verEl = document.getElementById("verMeta");
  const promoteBtn = document.getElementById("promoteBtn");
  const sourcePre = document.getElementById("sourcePre");
  syncIdleChrome(saved);
  if (verEl) {
    verEl.hidden = !saved;
    verEl.textContent = "v" + (artifact.version || 1);
  }
  if (promoteBtn) {
    promoteBtn.hidden = !saved;
    promoteBtn.onclick = saved ? promoteCurrent : null;
  }
  if (sourcePre) sourcePre.textContent = artifact.content || "";
}

function renderApp() {
  const a = window.state.artifact;
  if (!a) return;
  syncUtilityBar(a);
  renderView(document.getElementById("viewHost"), a);
  const label = artifactId(a) ? "Connected" : "Ready";
  setStatus(label, "ok");
}

function handleRpcResponse(msg) {
  const pending = window.state.pending.get(msg.id);
  if (!pending) return false;
  window.state.pending.delete(msg.id);
  if (msg.error) pending.reject(new Error(msg.error.message || "Tool call failed"));
  else pending.resolve(msg.result);
  return true;
}

function handleInitResult(msg) {
  applyTheme((msg.result.hostContext || {}).theme);
  post({ method: "ui/notifications/initialized", params: {} });
  emitSize();
}

function handleHostTheme(params) {
  applyTheme((params || {}).theme);
}

function handleToolResult(params) {
  const safe = params || {};
  const fallbackText = ((safe.content || [])[0] || {}).text || "";
  window.state.artifact = safe.structuredContent || { content: fallbackText };
  window.state.slide = 0;
  renderApp();
  emitSize();
}

function getNotificationHandler(method) {
  const handlers = {
    "ui/notifications/host-context-changed": handleHostTheme,
    "ui/notifications/tool-result": handleToolResult,
  };
  return handlers[method];
}

function isValidRpcEvent(ev) {
  return ev.source === window.parent && Boolean(ev.data) && ev.data.jsonrpc === "2.0";
}

function dispatchRpcMessage(msg) {
  if (msg.id !== undefined && handleRpcResponse(msg)) return;
  if (msg.id === 1 && msg.result) return handleInitResult(msg);
  const handler = getNotificationHandler(msg.method);
  if (handler) handler(msg.params);
}

function handleHostMessage(ev) {
  if (isValidRpcEvent(ev)) dispatchRpcMessage(ev.data);
}

function wireSourceToggle() {
  const details = document.getElementById("sourceToggle");
  if (details) details.addEventListener("toggle", emitSize);
}

if (!window.__kipinaMcpSharedBound) {
  window.__kipinaMcpSharedBound = true;
  window.addEventListener("message", handleHostMessage);
  wireSourceToggle();
  syncIdleChrome(false);
}
