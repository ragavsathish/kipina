/* Zero-dependency browser host for first-party ui:// MCP Apps inside opaque-origin iframes */
window.KipinaMcpHost = (() => {
  const PROTOCOL_VERSION = "2025-11-21";
  const ALLOWED_TOOLS = new Set(["saveCanvasEdit", "promoteCanvasInsight"]);
  const activeMounts = new WeakMap();

  function currentTheme() {
    return document.documentElement.getAttribute("data-theme") === "light" ? "light" : "dark";
  }

  function postToFrame(iframe, payload) {
    const win = iframe && iframe.contentWindow;
    if (win) win.postMessage({ jsonrpc: "2.0", ...payload }, "*");
  }

  function postRpcError(iframe, id, code, message) {
    postToFrame(iframe, { id, error: { code, message } });
  }

  function postRpcResult(iframe, id, result) {
    postToFrame(iframe, { id, result });
  }

  function clampHeight(raw) {
    const num = Number(raw);
    if (!Number.isFinite(num)) return 380;
    return Math.max(260, Math.min(900, Math.ceil(num)));
  }

  function buildErrorEl(message) {
    const div = document.createElement("div");
    div.className = "alert-msg error";
    div.setAttribute("role", "alert");
    div.textContent = message;
    return div;
  }

  function createSandboxedIframe(title, html) {
    const iframe = document.createElement("iframe");
    iframe.className = "mcp-app-frame";
    iframe.setAttribute("sandbox", "allow-scripts");
    iframe.setAttribute("referrerpolicy", "no-referrer");
    iframe.setAttribute("title", title || "Kipinä MCP App");
    iframe.srcdoc = html;
    return iframe;
  }

  const COMMAND_BUILDERS = {
    saveCanvasEdit: (id, args) => ({
      url: `/api/canvas/${id}/edits`,
      body: { content: args.content || "", summary: args.summary || "" },
    }),
    promoteCanvasInsight: (id, args) => ({
      url: `/api/canvas/${id}/promote`,
      body: { title: args.title || "", summary: args.summary || "" },
    }),
  };

  function buildCommandRequest(toolName, args, fallbackId) {
    const safeArgs = args || {};
    const id = encodeURIComponent(safeArgs.canvasId || fallbackId || "");
    const builder = COMMAND_BUILDERS[toolName];
    if (!id || !builder) return null;
    return builder(id, safeArgs);
  }

  function sendCommandOutcome(ctx, res, data) {
    if (ctx.onCommand) ctx.onCommand(ctx.toolName, data, res.ok);
    if (!res.ok) {
      postRpcError(ctx.iframe, ctx.id, -32000, data.error || "Command refused.");
      return;
    }
    postRpcResult(ctx.iframe, ctx.id, {
      structuredContent: data,
      isError: false,
      content: [{ type: "text", text: JSON.stringify(data) }],
    });
  }

  async function executeDeclaredTool(req, ctx) {
    const res = await window.Kipina.apiFetch(req.url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(req.body),
    });
    const data = await res.json().catch(() => ({}));
    sendCommandOutcome(ctx, res, data);
  }

  function artifactId(artifact) {
    return artifact.canvasId || artifact.id || "";
  }

  function handleToolCall(msg, state) {
    const params = msg.params || {};
    const name = String(params.name || "");
    if (!ALLOWED_TOOLS.has(name)) {
      postRpcError(state.iframe, msg.id, -32601, "Tool not declared or permitted: " + name);
      return;
    }
    const req = buildCommandRequest(name, params.arguments, artifactId(state.artifact));
    if (!req) {
      postRpcError(state.iframe, msg.id, -32602, "Missing canvasId for command " + name);
      return;
    }
    const ctx = { id: msg.id, toolName: name, iframe: state.iframe, onCommand: state.onCommand };
    executeDeclaredTool(req, ctx).catch((err) => {
      postRpcError(state.iframe, msg.id, -32000, err.message || "Command failed.");
    });
  }

  function defaultToolInput(artifact) {
    return {
      canvasId: artifactId(artifact),
      modality: artifact.modality || "",
      title: artifact.title || "",
    };
  }

  function sendInitialPayload(state) {
    if (state.delivered) return;
    state.delivered = true;
    const toolInput = state.toolInput || defaultToolInput(state.artifact);
    postToFrame(state.iframe, { method: "ui/notifications/tool-input", params: { arguments: toolInput } });
    postToFrame(state.iframe, {
      method: "ui/notifications/tool-result",
      params: {
        structuredContent: state.artifact,
        content: [{ type: "text", text: state.artifact.content || "" }],
      },
    });
    if (state.onReady) state.onReady(state.iframe);
  }

  function handleInitialize(msg, state) {
    state.handshakeStarted = true;
    state.lastTheme = currentTheme();
    postRpcResult(state.iframe, msg.id, {
      protocolVersion: PROTOCOL_VERSION,
      hostInfo: { name: "kipina-mcp-host", version: "1.0.0" },
      hostCapabilities: { tools: { call: true } },
      hostContext: { theme: state.lastTheme },
    });
  }

  function applyFrameHeight(state, height) {
    if (state.fillHeight) {
      state.iframe.style.flexBasis = `${height}px`;
      state.iframe.style.height = "auto";
      return;
    }
    state.iframe.style.height = `${height}px`;
  }

  function handleSizeChanged(msg, state) {
    const height = clampHeight(msg.params && msg.params.height);
    applyFrameHeight(state, height);
    if (state.onSize) state.onSize(height);
  }

  const MESSAGE_HANDLERS = {
    "ui/initialize": handleInitialize,
    "ui/notifications/initialized": (_msg, state) => sendInitialPayload(state),
    "ui/notifications/size-changed": handleSizeChanged,
    "tools/call": handleToolCall,
  };

  function isFromMountedGuest(event, state) {
    if (state.destroyed || !state.iframe) return false;
    return event.source === state.iframe.contentWindow;
  }

  function handleGuestMessage(event, state) {
    if (!isFromMountedGuest(event, state)) return;
    const msg = event.data;
    const handler = msg && msg.jsonrpc === "2.0" ? MESSAGE_HANDLERS[msg.method] : null;
    if (handler) handler(msg, state);
  }

  function observeTheme(state) {
    const syncTheme = () => {
      if (state.destroyed || !state.handshakeStarted) return;
      const next = currentTheme();
      if (next === state.lastTheme) return;
      state.lastTheme = next;
      postToFrame(state.iframe, {
        method: "ui/notifications/host-context-changed",
        params: { theme: next },
      });
    };
    const observer = new MutationObserver(syncTheme);
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme"] });
    return observer;
  }

  function detachIframe(state) {
    const parent = state.iframe && state.iframe.parentNode;
    if (parent && parent === state.container) state.iframe.remove();
  }

  function destroyMount(state) {
    if (state.destroyed) return;
    state.destroyed = true;
    if (state.onMessage) window.removeEventListener("message", state.onMessage);
    if (state.observer) state.observer.disconnect();
    detachIframe(state);
    if (activeMounts.get(state.container) === state) activeMounts.delete(state.container);
  }

  async function fetchAppHtml(resourceUri) {
    const url = `/api/mcp-apps/resource?uri=${encodeURIComponent(resourceUri)}`;
    const res = await window.Kipina.apiFetch(url);
    if (!res.ok) {
      const body = await res.json().catch(() => ({}));
      const err = new Error(body.error || `Unable to load MCP App (${res.status}).`);
      err.status = res.status;
      throw err;
    }
    return res.text();
  }

  function createMountState(container, options) {
    return {
      container,
      iframe: null,
      artifact: options.artifact || {},
      toolInput: options.toolInput || null,
      onCommand: options.onCommand || null,
      onReady: options.onReady || null,
      onSize: options.onSize || null,
      fillHeight: Boolean(options.fillHeight),
      handshakeStarted: false,
      delivered: false,
      destroyed: false,
      lastTheme: currentTheme(),
      observer: null,
      onMessage: null,
    };
  }

  function attachIframe(state, html) {
    if (state.destroyed) return;
    const iframe = createSandboxedIframe(state.artifact.title, html);
    state.iframe = iframe;
    state.onMessage = (ev) => handleGuestMessage(ev, state);
    window.addEventListener("message", state.onMessage);
    state.observer = observeTheme(state);
    state.container.appendChild(iframe);
  }

  function createHandle(state) {
    return {
      destroy: () => destroyMount(state),
      setTheme: (theme) => {
        if (state.destroyed || !state.iframe) return;
        state.lastTheme = theme === "light" ? "light" : "dark";
        postToFrame(state.iframe, {
          method: "ui/notifications/host-context-changed",
          params: { theme: state.lastTheme },
        });
      },
      get iframe() { return state.iframe; },
    };
  }

  function showMountError(state, err, onError) {
    if (state.destroyed) return;
    if (onError) {
      onError(err);
      return;
    }
    state.container.appendChild(buildErrorEl(err.message || "MCP App load failed."));
  }

  function mount(container, options = {}) {
    if (!container) return null;
    const prev = activeMounts.get(container);
    if (prev) destroyMount(prev);

    const state = createMountState(container, options);
    activeMounts.set(container, state);
    container.innerHTML = "";

    const uri = options.resourceUri || state.artifact.resourceUri || "ui://canvas/main";
    fetchAppHtml(uri)
      .then((html) => attachIframe(state, html))
      .catch((err) => showMountError(state, err, options.onError));

    return createHandle(state);
  }

  return { mount, ALLOWED_TOOLS };
})();
