/* Shared Kipinä client helpers: theme toggle, auth-aware fetch, and 16kHz mono PCM WAV recorder */
window.Kipina = (() => {
  const THEME_KEY = "kipina_theme";
  const TOKEN_KEY = "kipina_bearer_token";

  const SUN_SVG = '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41"/></svg>';
  const MOON_SVG = '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/></svg>';

  function applyTheme(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    localStorage.setItem(THEME_KEY, theme);
    const next = theme === "light" ? "Dark" : "Light";
    document.querySelectorAll("[data-theme-toggle]").forEach((btn) => {
      btn.setAttribute("aria-label", `Switch to ${next.toLowerCase()} theme`);
      btn.setAttribute("title", `${next} mode`);
      if (btn.classList.contains("icon-only")) btn.innerHTML = theme === "light" ? MOON_SVG : SUN_SVG;
      else btn.textContent = next;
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

  const SILENT_WAV_DATA_URI =
    "data:audio/wav;base64,UklGRiYAAABXQVZFZm10IBAAAAABAAEAgD4AAAB9AAACABAAZGF0YQIAAAAAAA==";
  let sharedAudioCtx = null;
  let sharedPlaybackEl = null;
  let activeAudio = null;
  let activeObjectUrl = null;
  let detachActiveEnded = null;
  let speechSeq = 0;

  function getAudioContextCtor() {
    return window.AudioContext || window.webkitAudioContext || null;
  }

  function unlockAudioContext() {
    const Ctor = getAudioContextCtor();
    if (!Ctor) return null;
    if (!sharedAudioCtx || sharedAudioCtx.state === "closed") {
      sharedAudioCtx = new Ctor();
    }
    if (sharedAudioCtx.state === "suspended" && typeof sharedAudioCtx.resume === "function") {
      Promise.resolve(sharedAudioCtx.resume()).catch(() => {});
    }
    return sharedAudioCtx;
  }

  function ensurePlaybackElement() {
    if (!sharedPlaybackEl) {
      sharedPlaybackEl = new Audio();
      sharedPlaybackEl.preload = "auto";
    }
    return sharedPlaybackEl;
  }

  function settlePrimedAudio(audio, primSeq) {
    if (speechSeq !== primSeq || activeAudio === audio) return;
    audio.pause();
    audio.currentTime = 0;
    audio.muted = false;
  }

  function unlockPlayback() {
    const audio = ensurePlaybackElement();
    const primSeq = speechSeq;
    audio.muted = true;
    audio.src = SILENT_WAV_DATA_URI;
    const playPromise = audio.play();
    if (playPromise && typeof playPromise.then === "function") {
      playPromise.then(
        () => settlePrimedAudio(audio, primSeq),
        () => { if (speechSeq === primSeq && activeAudio !== audio) audio.muted = false; }
      );
    } else {
      audio.muted = false;
    }
    return audio;
  }

  function unlockAudio() {
    unlockAudioContext();
    unlockPlayback();
  }

  function computeRms(samples) {
    if (!samples.length) return 0;
    let sumSq = 0;
    for (let i = 0; i < samples.length; i++) sumSq += samples[i] * samples[i];
    return Math.sqrt(sumSq / samples.length);
  }

  function closeIfOpen(ctx) {
    if (ctx && ctx.state !== "closed") ctx.close();
  }

  function teardownAudio(nodes, closeCtx = true) {
    if (nodes.processor) nodes.processor.disconnect();
    if (nodes.source) nodes.source.disconnect();
    if (nodes.stream) nodes.stream.getTracks().forEach((t) => t.stop());
    if (closeCtx) closeIfOpen(nodes.ctx);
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
        nodes.ctx = new (getAudioContextCtor())();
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
        teardownAudio(nodes, true);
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

  async function resolveStreamContext() {
    const ctx = sharedAudioCtx && sharedAudioCtx.state !== "closed"
      ? sharedAudioCtx
      : unlockAudioContext();
    if (!ctx) throw new Error("Web Audio API is unavailable in this browser.");
    if (ctx.state === "suspended" && typeof ctx.resume === "function") {
      await ctx.resume();
    }
    return ctx;
  }

  function createPcmStreamer({ onChunk, onLevel }) {
    const chunkSamples = 1024;
    const nodes = { ctx: null, stream: null, processor: null, source: null };
    let pending = new Int16Array(0);

    function handleSamples(floatSamples, srcRate) {
      if (onLevel) onLevel(Math.min(1, computeRms(floatSamples) * 4));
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
        nodes.ctx = await resolveStreamContext();
        nodes.source = nodes.ctx.createMediaStreamSource(nodes.stream);
        nodes.processor = nodes.ctx.createScriptProcessor(1024, 1, 1);
        nodes.processor.onaudioprocess = (e) => {
          handleSamples(e.inputBuffer.getChannelData(0), nodes.ctx.sampleRate);
        };
        nodes.source.connect(nodes.processor);
        nodes.processor.connect(nodes.ctx.destination);
      },
      stop() {
        teardownAudio(nodes, nodes.ctx !== sharedAudioCtx);
        pending = new Int16Array(0);
        if (onLevel) onLevel(0);
      },
    };
  }

  function clearActivePlayback() {
    if (detachActiveEnded) {
      detachActiveEnded();
      detachActiveEnded = null;
    }
    if (activeAudio) {
      activeAudio.pause();
      activeAudio.currentTime = 0;
      activeAudio = null;
    }
    if (activeObjectUrl) {
      URL.revokeObjectURL(activeObjectUrl);
      activeObjectUrl = null;
    }
  }

  function stopSpeech() {
    speechSeq += 1;
    clearActivePlayback();
  }

  async function readSpeechError(res) {
    try {
      const data = await res.json();
      const message = typeof data?.error === "string" ? data.error.trim() : "";
      if (message) return message;
    } catch (_err) {
      // Fall back to HTTP status error.
    }
    return `Speech synthesis unavailable (HTTP ${res.status})`;
  }

  async function startPlaybackBlob(blob, seq, onStart) {
    const url = URL.createObjectURL(blob);
    const audio = ensurePlaybackElement();
    audio.muted = false;
    audio.src = url;
    activeAudio = audio;
    activeObjectUrl = url;
    const onEnded = () => {
      if (activeObjectUrl === url) clearActivePlayback();
    };
    detachActiveEnded = () => audio.removeEventListener("ended", onEnded);
    audio.addEventListener("ended", onEnded, { once: true });
    if (typeof onStart === "function") onStart(audio);
    try {
      await audio.play();
      return seq === speechSeq ? audio : null;
    } catch (err) {
      if (activeObjectUrl === url) clearActivePlayback();
      throw err;
    }
  }

  async function playSpeech(text, opts = {}) {
    stopSpeech();
    const seq = speechSeq;
    const res = await apiFetch("/api/voice/speech", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ input: text }),
    });
    if (seq !== speechSeq) return null;
    if (!res.ok) throw new Error(await readSpeechError(res));
    const blob = await res.blob();
    if (seq !== speechSeq) return null;
    return startPlaybackBlob(blob, seq, opts.onStart);
  }

  return {
    initTheme,
    initAuthBanner,
    getBearerToken,
    apiFetch,
    esc,
    unlockAudio,
    createWavRecorder,
    createPcmStreamer,
    playSpeech,
    stopSpeech,
  };
})();
