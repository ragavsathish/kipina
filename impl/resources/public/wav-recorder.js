/* Shared Kipinä client helpers: theme toggle, auth-aware fetch, and 16kHz mono PCM WAV recorder */
window.Kipina = (() => {
  const THEME_KEY = "kipina_theme";
  const TOKEN_KEY = "kipina_bearer_token";

  function applyTheme(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    localStorage.setItem(THEME_KEY, theme);
    document.querySelectorAll("[data-theme-toggle]").forEach((btn) => {
      btn.textContent = theme === "light" ? "Dark" : "Light";
    });
  }

  function initTheme() {
    applyTheme(localStorage.getItem(THEME_KEY) || "dark");
    document.querySelectorAll("[data-theme-toggle]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const cur = document.documentElement.getAttribute("data-theme") || "dark";
        applyTheme(cur === "light" ? "dark" : "light");
      });
    });
  }

  function getBearerToken() {
    return sessionStorage.getItem(TOKEN_KEY) || "";
  }

  function authHeaders(extra = {}) {
    const token = getBearerToken();
    return token ? { ...extra, Authorization: `Bearer ${token}` } : { ...extra };
  }

  function showAuthBanner(show) {
    const el = document.getElementById("authBanner");
    if (el) el.classList.toggle("visible", !!show);
  }

  function initAuthBanner(onSignedIn) {
    const form = document.getElementById("tokenForm");
    if (!form) return;
    form.addEventListener("submit", (e) => {
      e.preventDefault();
      const input = form.querySelector("input[name=token]");
      const val = (input?.value || "").trim();
      if (!val) return;
      sessionStorage.setItem(TOKEN_KEY, val);
      input.value = "";
      showAuthBanner(false);
      if (onSignedIn) onSignedIn();
    });
  }

  async function apiFetch(url, opts = {}) {
    const res = await fetch(url, { ...opts, headers: authHeaders(opts.headers || {}) });
    if (res.status === 401) showAuthBanner(true);
    return res;
  }

  function esc(str) {
    const span = document.createElement("span");
    span.textContent = str == null ? "" : String(str);
    return span.innerHTML;
  }

  function downsample(samples, srcRate, dstRate) {
    if (srcRate === dstRate) return samples;
    const ratio = srcRate / dstRate;
    const outLen = Math.max(1, Math.round(samples.length / ratio));
    const out = new Float32Array(outLen);
    for (let i = 0; i < outLen; i++) {
      const start = Math.floor(i * ratio);
      const end = Math.min(samples.length, Math.floor((i + 1) * ratio));
      let sum = 0;
      let count = 0;
      for (let j = start; j < end; j++) {
        sum += samples[j];
        count++;
      }
      out[i] = count ? sum / count : 0;
    }
    return out;
  }

  function floatToInt16(floatSamples) {
    const out = new Int16Array(floatSamples.length);
    for (let i = 0; i < floatSamples.length; i++) {
      const s = Math.max(-1, Math.min(1, floatSamples[i]));
      out[i] = s < 0 ? s * 0x8000 : s * 0x7fff;
    }
    return out;
  }

  function encodeWav16k(floatSamples, srcRate) {
    const pcm = floatToInt16(downsample(floatSamples, srcRate, 16000));
    const buf = new ArrayBuffer(44 + pcm.length * 2);
    const v = new DataView(buf);
    const writeStr = (off, s) => { for (let i = 0; i < s.length; i++) v.setUint8(off + i, s.charCodeAt(i)); };
    writeStr(0, "RIFF");
    v.setUint32(4, 36 + pcm.length * 2, true);
    writeStr(8, "WAVE");
    writeStr(12, "fmt ");
    v.setUint32(16, 16, true);
    v.setUint16(20, 1, true);
    v.setUint16(22, 1, true);
    v.setUint32(24, 16000, true);
    v.setUint32(28, 32000, true);
    v.setUint16(32, 2, true);
    v.setUint16(34, 16, true);
    writeStr(36, "data");
    v.setUint32(40, pcm.length * 2, true);
    new Int16Array(buf, 44).set(pcm);
    return new Blob([buf], { type: "audio/wav" });
  }

  function teardownAudio(nodes) {
    if (nodes.processor) nodes.processor.disconnect();
    if (nodes.source) nodes.source.disconnect();
    if (nodes.stream) nodes.stream.getTracks().forEach((t) => t.stop());
    if (nodes.ctx) nodes.ctx.close();
    nodes.processor = null;
    nodes.source = null;
    nodes.stream = null;
    nodes.ctx = null;
  }

  function createWavRecorder() {
    const nodes = { ctx: null, stream: null, processor: null, source: null };
    let chunks = [];

    return {
      async start() {
        chunks = [];
        nodes.stream = await navigator.mediaDevices.getUserMedia({ audio: true });
        nodes.ctx = new (window.AudioContext || window.webkitAudioContext)();
        nodes.source = nodes.ctx.createMediaStreamSource(nodes.stream);
        nodes.processor = nodes.ctx.createScriptProcessor(4096, 1, 1);
        nodes.processor.onaudioprocess = (e) => {
          chunks.push(new Float32Array(e.inputBuffer.getChannelData(0)));
        };
        nodes.source.connect(nodes.processor);
        nodes.processor.connect(nodes.ctx.destination);
      },
      stop() {
        const rate = nodes.ctx ? nodes.ctx.sampleRate : 16000;
        teardownAudio(nodes);
        const total = chunks.reduce((n, c) => n + c.length, 0);
        const merged = new Float32Array(total);
        let pos = 0;
        for (const c of chunks) { merged.set(c, pos); pos += c.length; }
        chunks = [];
        return encodeWav16k(merged, rate);
      },
    };
  }

  function appendInt16(pending, chunk) {
    const merged = new Int16Array(pending.length + chunk.length);
    merged.set(pending, 0);
    merged.set(chunk, pending.length);
    return merged;
  }

  function createPcmStreamer({ onChunk }) {
    const chunkSamples = 1024;
    const nodes = { ctx: null, stream: null, processor: null, source: null };
    let pending = new Int16Array(0);

    function handleSamples(floatSamples, srcRate) {
      pending = appendInt16(pending, floatToInt16(downsample(floatSamples, srcRate, 16000)));
      while (pending.length >= chunkSamples) {
        const slice = pending.slice(0, chunkSamples);
        pending = pending.slice(chunkSamples);
        onChunk(slice.buffer);
      }
    }

    return {
      async start() {
        pending = new Int16Array(0);
        nodes.stream = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: false, autoGainControl: true },
        });
        nodes.ctx = new (window.AudioContext || window.webkitAudioContext)();
        nodes.source = nodes.ctx.createMediaStreamSource(nodes.stream);
        nodes.processor = nodes.ctx.createScriptProcessor(1024, 1, 1);
        nodes.processor.onaudioprocess = (e) => {
          handleSamples(e.inputBuffer.getChannelData(0), nodes.ctx.sampleRate);
        };
        nodes.source.connect(nodes.processor);
        nodes.processor.connect(nodes.ctx.destination);
      },
      stop() {
        teardownAudio(nodes);
        pending = new Int16Array(0);
      },
    };
  }

  let activeAudio = null;

  function stopSpeech() {
    if (activeAudio) {
      activeAudio.pause();
      activeAudio = null;
    }
  }

  async function playSpeech(text) {
    stopSpeech();
    const res = await apiFetch("/api/voice/speech", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ input: text }),
    });
    if (!res.ok) throw new Error("Speech synthesis unavailable");
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const audio = new Audio(url);
    activeAudio = audio;
    audio.onended = () => URL.revokeObjectURL(url);
    await audio.play();
    return audio;
  }

  return {
    initTheme,
    initAuthBanner,
    getBearerToken,
    apiFetch,
    esc,
    createWavRecorder,
    createPcmStreamer,
    playSpeech,
    stopSpeech,
  };
})();
