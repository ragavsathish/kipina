/* Voice transport and I/O adapter: HTTP API, WebSocket PCM stream, TTS playback, and SSE /api/events */
window.KipinaVoiceIO = (() => {
  const { apiFetch, getBearerToken, unlockAudio, createPcmStreamer, playSpeech, stopSpeech } = window.Kipina;

  async function postJson(url, body) {
    const res = await apiFetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    const json = await res.json().catch(() => ({}));
    return { res, json };
  }

  async function fetchJsonOrUnauth(url) {
    const res = await apiFetch(url);
    if (res.status === 401) return { unauth: true, data: null };
    if (!res.ok) return { unauth: false, data: null };
    return { unauth: false, data: await res.json().catch(() => null) };
  }

  async function fetchFeatures() {
    const res = await apiFetch("/api/voice/features");
    if (!res.ok) return null;
    const json = await res.json().catch(() => ({}));
    return json.audioFilter || {};
  }

  async function fetchDiagnostics() {
    const res = await apiFetch("/api/voice/diagnostics");
    const json = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(json.error || "Sign in as the workspace owner to view audio diagnostics.");
    return json.diagnostics || [];
  }

  async function resolveConversationId(existingId) {
    if (existingId) return existingId;
    const ws = await apiFetch("/api/workspace");
    if (ws.ok) {
      const convs = (await ws.json().catch(() => ({}))).conversations || [];
      if (convs.length) return convs[convs.length - 1].id;
    }
    const { res, json } = await postJson("/api/conversations", { title: "Voice session" });
    if (!res.ok) throw new Error("Sign in required to start a voice session.");
    return json.id;
  }

  async function startVoiceSession(convId, payload) {
    const { res, json } = await postJson(`/api/conversations/${encodeURIComponent(convId)}/voice`, payload);
    if (!res.ok) throw new Error(json.error || "Unable to start voice session.");
    return json;
  }

  async function submitSpokenTurn(sid, transcript) {
    return postJson(`/api/voice/${encodeURIComponent(sid)}/turns`, { transcript });
  }

  async function stopVoiceSession(sid, payload) {
    return postJson(`/api/voice/${encodeURIComponent(sid)}/stop`, payload);
  }

  async function sendBargeIn(sid) {
    try {
      await postJson(`/api/voice/${encodeURIComponent(sid)}/barge-in`, {});
    } catch (_err) {
      // Ignore transient barge-in errors.
    }
  }

  function firstCanvas(listRes) {
    const items = listRes.data ? listRes.data.canvases : null;
    return Array.isArray(items) && items.length ? items[0] : null;
  }

  async function fetchLatestCanvasMeta() {
    const res = await fetchJsonOrUnauth("/api/canvas");
    return { unauth: res.unauth, latest: firstCanvas(res) };
  }

  async function fetchCanvasDetail(id) {
    return fetchJsonOrUnauth(`/api/canvas/${encodeURIComponent(id)}`);
  }

  function buildStreamUrl(sid, inputFilter) {
    const proto = location.protocol === "https:" ? "wss:" : "ws:";
    const params = new URLSearchParams({ voiceSessionId: sid, inputFilter });
    const token = getBearerToken();
    if (token) params.set("token", token);
    return `${proto}//${location.host}/api/voice/stream?${params.toString()}`;
  }

  function openVoiceSocket({ sessionId, inputFilter, onMessage, onError, onClose }) {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(buildStreamUrl(sessionId, inputFilter));
      let opened = false;
      ws.onopen = () => {
        opened = true;
        resolve(ws);
      };
      ws.onmessage = (e) => {
        if (typeof e.data === "string" && onMessage) onMessage(e.data);
      };
      ws.onerror = () => {
        if (!opened) reject(new Error("Unable to open voice stream WebSocket."));
        else if (onError) onError();
      };
      ws.onclose = () => {
        if (onClose) onClose(ws);
      };
    });
  }

  function extractSseFrames(buffer) {
    const blocks = buffer.split(/\r?\n\r?\n/);
    const remainder = blocks.pop() || "";
    const events = [];
    for (const block of blocks) {
      const dataLine = block.split(/\r?\n/).find((line) => line.startsWith("data:"));
      if (!dataLine) continue;
      try {
        events.push(JSON.parse(dataLine.slice(5).trim()));
      } catch (_err) {
        // Ignore malformed frame.
      }
    }
    return { events, remainder };
  }

  function connectEvents({ onCanvasEvent, onUnauth }) {
    let closed = false;
    let ctrl = null;
    let retryTimer = null;

    function scheduleReconnect() {
      if (closed || retryTimer) return;
      retryTimer = setTimeout(() => {
        retryTimer = null;
        openLoop();
      }, 1500);
    }

    async function readStream(res) {
      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      while (!closed) {
        const { value, done } = await reader.read();
        if (done) break;
        const parsed = extractSseFrames(buffer + decoder.decode(value, { stream: true }));
        buffer = parsed.remainder;
        parsed.events.forEach((ev) => {
          if (onCanvasEvent) onCanvasEvent(ev);
        });
      }
    }

    async function openLoop() {
      if (closed) return;
      ctrl = new AbortController();
      const token = getBearerToken();
      const headers = token ? { Authorization: `Bearer ${token}` } : {};
      try {
        const res = await fetch("/api/events", { headers, signal: ctrl.signal });
        if (res.status === 401) {
          closed = true;
          if (onUnauth) onUnauth();
          return;
        }
        if (res.ok && res.body) await readStream(res);
      } catch (_err) {
        // Expected on abort or transient disconnect.
      }
      scheduleReconnect();
    }

    openLoop();

    return {
      close() {
        closed = true;
        if (retryTimer) clearTimeout(retryTimer);
        if (ctrl) ctrl.abort();
      },
    };
  }

  return {
    createPcmStreamer,
    unlockAudio,
    playSpeech,
    stopSpeech,
    postJson,
    fetchFeatures,
    fetchDiagnostics,
    resolveConversationId,
    startVoiceSession,
    submitSpokenTurn,
    stopVoiceSession,
    sendBargeIn,
    fetchLatestCanvasMeta,
    fetchCanvasDetail,
    openVoiceSocket,
    connectEvents,
  };
})();
