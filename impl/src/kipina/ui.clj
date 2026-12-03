(ns kipina.ui
  "Hiccup SSR workspace styled strictly via DTCG tokens.json (awp-v2 Pi Design System v1.2.0)
   with awp-v2 product UX: focused Conversation|Tasks shell, session drawer, zero visible raw IDs,
   and 6-phase Voice stage — while preserving all affordances.yaml & WebMCP contracts."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [hiccup2.core :as h]))

(defn- token-hex [tokens path]
  (let [v (get-in tokens (conj path "$value"))]
    (cond
      (string? v) v
      (and (map? v) (string? (get v "hex"))) (get v "hex")
      :else (throw (ex-info (str "Missing color token at path " (pr-str path))
                            {:path path})))))

(defn- token-dim [tokens path]
  (let [v (get-in tokens (conj path "$value"))]
    (if (and (map? v) (number? (get v "value")) (string? (get v "unit")))
      (str (get v "value") (get v "unit"))
      (throw (ex-info (str "Missing dimension token at path " (pr-str path))
                      {:path path})))))

(defn- token-font [tokens path]
  (let [v (get-in tokens (conj path "$value"))]
    (if (sequential? v)
      (str/join ", " (map #(if (str/includes? % " ") (str "\"" % "\"") %) v))
      (throw (ex-info (str "Missing fontFamily token at path " (pr-str path))
                      {:path path})))))

(defn- theme-vars [tokens prefix]
  (str "--bg:" (token-hex tokens ["color" (str prefix "canvas")])
       ";--card:" (token-hex tokens ["color" (str prefix "surface")])
       ";--surface-raised:" (token-hex tokens ["color" (str prefix "surface-raised")])
       ";--ink:" (token-hex tokens ["color" (str prefix "text")])
       ";--muted:" (token-hex tokens ["color" (str prefix "text-muted")])
       ";--border:" (token-hex tokens ["color" (str prefix "border")])
       ";--border-strong:" (token-hex tokens ["color" (str prefix "border-strong")])
       ";--accent:" (token-hex tokens ["color" (str prefix "accent")])
       ";--accent-strong:" (token-hex tokens ["color" (str prefix "accent-strong")])
       ";--accent-ink:" (token-hex tokens ["color" (str prefix "accent-text")])
       ";--info:" (token-hex tokens ["color" (str prefix "info")])
       ";--warning:" (token-hex tokens ["color" (str prefix "warning")])
       ";--ring:" (token-hex tokens ["color" (str prefix "focus")])
       ";--danger:" (token-hex tokens ["color" (str prefix "danger")]) ";"))

(defn css-from-tokens [tokens-path]
  (let [tokens (json/parse-string (slurp (str tokens-path)))
        radius-sm (token-dim tokens ["radius-sm"])
        radius-md (token-dim tokens ["radius"])
        radius-lg (token-dim tokens ["radius-lg"])
        radius-pill (token-dim tokens ["radius-pill"])
        touch (token-dim tokens ["size-touch"])
        focus-w (token-dim tokens ["size-focus"])
        header-h (token-dim tokens ["size-header"])
        content-w (token-dim tokens ["size-content"])
        font-family (token-font tokens ["font-family"])
        font-body (token-dim tokens ["font-body"])
        font-small (token-dim tokens ["font-small"])]
    (str ":root,[data-theme=\"dark\"]{color-scheme:dark;" (theme-vars tokens "")
         "--radius-sm:" radius-sm ";--radius-md:" radius-md ";--radius-lg:" radius-lg
         ";--radius-pill:" radius-pill ";--touch:" touch ";--focus-w:" focus-w
         ";--header-h:" header-h ";--content-w:" content-w ";--font-small:" font-small ";}"
         "[data-theme=\"light\"]{color-scheme:light;" (theme-vars tokens "light-") "}"
         "*{box-sizing:border-box;}"
         "body{margin:0;background:var(--bg);color:var(--ink);font-family:" font-family ";font-size:" font-body ";line-height:1.5;min-height:100vh;display:flex;flex-direction:column;}"

         ;; PiAppHeader
         ".pi-header{height:var(--header-h);border-bottom:1px solid var(--border);background:var(--card);display:flex;align-items:center;justify-content:space-between;padding:0 20px;gap:12px;position:sticky;top:0;z-index:20;}"
         ".pi-brand{display:flex;align-items:center;gap:10px;min-width:0;}"
         ".pi-mark{width:34px;height:34px;flex:none;border-radius:var(--radius-sm);background:var(--surface-raised);border:1px solid var(--border-strong);display:grid;place-items:center;color:var(--accent);font-weight:700;font-size:1.1rem;}"
         ".pi-brand h1{margin:0;font-size:1.05rem;letter-spacing:0.03em;color:var(--ink);white-space:nowrap;}"
         ".pi-sub{color:var(--muted);font-size:var(--font-small);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}"
         ".pi-nav{display:flex;align-items:center;gap:8px;flex:none;}"
         ".pi-tab,.pi-icon-btn{display:inline-flex;align-items:center;justify-content:center;min-height:36px;padding:0 14px;border-radius:var(--radius-pill);border:1px solid var(--border);background:transparent;color:var(--muted);text-decoration:none;font-family:inherit;font-size:var(--font-small);font-weight:600;cursor:pointer;white-space:nowrap;}"
         ".pi-tab[aria-current=\"page\"]{background:var(--surface-raised);color:var(--accent);border-color:var(--accent);}"
         ".pi-tab:hover,.pi-icon-btn:hover{color:var(--ink);border-color:var(--border-strong);background:var(--surface-raised);}"
         ".pi-sync-form{margin:0;display:inline-flex;align-items:center;gap:6px;}"
         ".pi-sync-form button{margin:0;width:auto;min-height:36px;padding:0 12px;border-radius:var(--radius-pill);border:1px solid var(--border);background:var(--surface-raised);color:var(--muted);font-size:var(--font-small);font-weight:600;}"
         ".pi-sync-form button:hover{color:var(--accent);border-color:var(--accent);background:var(--bg);}"
         ".pi-sync-alert:empty{display:none;}"
         ".pi-sync-alert{font-size:11px;color:var(--muted);}"

         ;; Workspace shell: calm 2-column (sessions rail + focused Conversation|Tasks stage)
         ".pi-ws-shell{width:100%;max-width:var(--content-w);margin:0 auto;padding:20px;display:grid;grid-template-columns:270px minmax(0,1fr);gap:20px;flex:1;align-items:start;}"
         ".pi-voice-shell{width:100%;max-width:1180px;margin:0 auto;padding:20px;display:grid;grid-template-columns:360px minmax(0,1fr);gap:20px;flex:1;align-items:start;}"
         ".pi-stage-wrap{width:100%;max-width:860px;margin:0 auto;display:flex;flex-direction:column;gap:14px;}"

         ;; Section switcher (Conversation | Tasks)
         ".seg-bar{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;}"
         ".seg-group{display:inline-flex;padding:4px;border-radius:var(--radius-pill);background:var(--card);border:1px solid var(--border);gap:4px;}"
         ".seg-btn{min-height:36px;padding:0 16px;border:none;border-radius:var(--radius-pill);background:transparent;color:var(--muted);font-family:inherit;font-size:var(--font-small);font-weight:700;cursor:pointer;display:inline-flex;align-items:center;gap:8px;}"
         ".seg-btn[aria-selected=\"true\"]{background:var(--surface-raised);color:var(--accent);box-shadow:inset 0 0 0 1px var(--accent);}"
         ".seg-btn:hover:not([aria-selected=\"true\"]){color:var(--ink);}"
         ".pane[hidden]{display:none !important;}"

         ;; Cards & controls
         ".stack{display:flex;flex-direction:column;gap:14px;}"
         ".card{background:var(--card);border:1px solid var(--border);border-radius:var(--radius-md);padding:16px;}"
         ".card-head{display:flex;justify-content:space-between;align-items:center;gap:8px;margin-bottom:12px;}"
         ".card h2{margin:0;font-size:0.85rem;letter-spacing:0.05em;text-transform:uppercase;color:var(--muted);}"
         ".pill{display:inline-flex;align-items:center;gap:6px;padding:2px 10px;border-radius:var(--radius-pill);font-size:var(--font-small);font-weight:600;background:var(--surface-raised);border:1px solid var(--border);color:var(--muted);}"
         ".pill-accent{color:var(--accent);border-color:var(--accent);}"
         ".pill-info{color:var(--info);border-color:var(--info);}"
         ".pill-warn{color:var(--warning);border-color:var(--warning);}"
         ".pill-danger{color:var(--danger);border-color:var(--danger);}"
         ".chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:6px;}"
         ".chip{min-height:32px;padding:0 12px;border-radius:var(--radius-pill);border:1px solid var(--border);background:var(--bg);color:var(--muted);font-family:inherit;font-size:var(--font-small);font-weight:600;cursor:pointer;}"
         ".chip:hover,.chip[aria-pressed=\"true\"]{border-color:var(--info);color:var(--info);background:var(--surface-raised);}"

         "label{display:block;font-size:var(--font-small);font-weight:600;color:var(--muted);margin-top:10px;}"
         "input{width:100%;min-height:var(--touch);padding:8px 12px;margin-top:4px;border:1px solid var(--border);border-radius:var(--radius-sm);background:var(--bg);color:var(--ink);font-family:inherit;font-size:inherit;}"
         "input:focus{outline:var(--focus-w) solid var(--ring);outline-offset:1px;border-color:var(--border-strong);}"
         "button[type=\"submit\"]{margin-top:12px;min-height:var(--touch);padding:8px 16px;border:none;border-radius:var(--radius-sm);background:var(--accent);color:var(--accent-ink);font-family:inherit;font-weight:700;cursor:pointer;width:100%;}"
         "button[type=\"submit\"]:hover{background:var(--accent-strong);}"
         "button.btn-secondary{background:var(--surface-raised);color:var(--ink);border:1px solid var(--border-strong);}"
         "button.btn-secondary:hover{border-color:var(--accent);color:var(--accent);background:var(--bg);}"
         "button.btn-warn{background:var(--surface-raised);color:var(--warning);border:1px solid var(--warning);min-height:var(--touch);padding:8px 14px;border-radius:var(--radius-sm);font-family:inherit;font-weight:700;cursor:pointer;}"
         "button.btn-warn[aria-pressed=\"true\"]{background:var(--warning);color:var(--accent-ink);}"
         "button.btn-danger{background:var(--surface-raised);color:var(--danger);border:1px solid var(--danger);}"
         "button.btn-danger:hover{background:var(--danger);color:var(--accent-ink);}"

         ;; Composer inline row
         ".composer-row{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:10px;align-items:end;}"
         ".composer-row button[type=\"submit\"]{margin-top:4px;width:auto;padding:0 20px;}"

         ;; Collapsible plumbing (keeps raw IDs wired & accessible without cluttering human UX)
         "details.plumbing{margin-top:10px;border-top:1px dashed var(--border);padding-top:8px;}"
         "details.plumbing summary{cursor:pointer;font-size:11px;color:var(--muted);user-select:none;list-style:none;}"
         "details.plumbing summary::-webkit-details-marker{display:none;}"
         "details.plumbing summary::before{content:'▸ ';color:var(--info);}"
         "details.plumbing[open] summary::before{content:'▾ ';}"

         "[role=\"alert\"]:not(:empty){margin-top:10px;padding:9px 12px;border:1px solid var(--border);border-radius:var(--radius-sm);background:var(--surface-raised);font-size:var(--font-small);color:var(--ink);overflow-wrap:anywhere;}"

         ;; Session rail items
         ".list{display:flex;flex-direction:column;gap:8px;margin-top:12px;}"
         ".list-item{padding:10px 12px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--bg);cursor:pointer;text-align:left;width:100%;color:var(--ink);font-family:inherit;transition:border-color 120ms ease-out;}"
         ".list-item:hover,.list-item[aria-selected=\"true\"]{border-color:var(--accent);background:var(--surface-raised);}"
         ".list-item[aria-selected=\"true\"]{border-left:3px solid var(--accent);}"
         ".list-meta{display:flex;justify-content:space-between;align-items:center;gap:8px;font-size:var(--font-small);color:var(--muted);margin-top:4px;}"

         ;; Chat transcript
         ".transcript{min-height:340px;max-height:500px;overflow-y:auto;display:flex;flex-direction:column;gap:12px;padding:16px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--bg);margin-bottom:12px;}"
         ".bubble{padding:11px 14px;border-radius:var(--radius-md);border:1px solid var(--border);background:var(--card);max-width:86%;}"
         ".bubble.owner{align-self:flex-end;border-color:var(--border-strong);background:var(--surface-raised);}"
         ".bubble.assistant{align-self:flex-start;border-left:3px solid var(--accent);}"
         ".bubble-head{display:flex;align-items:center;gap:8px;font-size:11px;color:var(--muted);margin-bottom:4px;text-transform:uppercase;letter-spacing:0.04em;}"
         ".empty-state{color:var(--muted);font-size:var(--font-small);margin:auto;text-align:center;padding:32px 16px;}"

         ;; 6-phase Voice Stage
         ".voice-stage{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;padding:28px 16px;border-radius:var(--radius-md);border:1px solid var(--border);background:var(--bg);margin-bottom:14px;}"
         ".voice-orb{width:104px;height:104px;border-radius:var(--radius-pill);border:2px solid var(--border-strong);background:var(--surface-raised);display:grid;place-items:center;color:var(--muted);font-weight:700;font-size:0.8rem;letter-spacing:0.06em;transition:all 180ms ease-out;}"
         ".voice-orb[data-phase=\"starting\"],.voice-orb[data-phase=\"thinking\"]{border-color:var(--info);color:var(--info);box-shadow:0 0 0 5px var(--surface-raised),0 0 22px var(--info);}"
         ".voice-orb[data-phase=\"listening\"],.voice-orb[data-phase=\"speaking\"]{border-color:var(--accent);color:var(--accent);box-shadow:0 0 0 6px var(--surface-raised),0 0 26px var(--accent);}"
         ".voice-orb[data-phase=\"muted\"]{border-color:var(--warning);color:var(--warning);box-shadow:0 0 0 5px var(--surface-raised);}"
         ".voice-orb[data-phase=\"stopped\"]{border-color:var(--danger);color:var(--danger);}"
         ".voice-controls{display:grid;grid-template-columns:1fr auto 1fr;gap:8px;align-items:start;}"
         ".voice-controls form{margin:0;}"
         ".voice-controls button{margin-top:0;}"
         ".pi-sync-form button[type=\"submit\"]{margin:0;width:auto;min-height:36px;padding:0 12px;border-radius:var(--radius-pill);border:1px solid var(--border);background:var(--surface-raised);color:var(--muted);font-size:var(--font-small);font-weight:600;}"
         ".pi-sync-form button[type=\"submit\"]:hover{color:var(--accent);border-color:var(--accent);background:var(--bg);}"

         ;; Task rows
         ".task-row{padding:12px 14px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--bg);display:flex;flex-direction:column;gap:6px;}"
         ".task-row strong{font-size:0.95rem;}"
         ".mobile-only{display:none;}"
         "code{font-size:0.85em;color:var(--info);}"

         ;; Tablet (601px - 1080px)
         "@media(max-width:1080px){"
         ".pi-ws-shell{grid-template-columns:240px minmax(0,1fr);padding:16px;gap:14px;}"
         ".pi-voice-shell{grid-template-columns:300px minmax(0,1fr);padding:16px;gap:14px;}}"

         ;; Mobile (<= 600px) — 56px compact header, Active Conversation first, collapsible sessions
         "@media(max-width:600px){"
         ".pi-header{height:56px;padding:0 12px;gap:6px;}"
         ".pi-sub,#owner-badge,.pi-sync-form{display:none;}"
         ".pi-brand h1{font-size:0.95rem;}"
         ".pi-mark{width:30px;height:30px;font-size:0.95rem;}"
         ".pi-nav{gap:6px;}"
         ".pi-tab,.pi-icon-btn{padding:0 10px;min-height:36px;font-size:11px;}"
         ".pi-ws-shell,.pi-voice-shell{grid-template-columns:1fr;padding:12px;gap:12px;}"
         ".pi-main-stage{order:-1;}"
         ".mobile-only{display:inline-flex;}"
         ".sessions-rail[data-collapsed=\"true\"]{display:none;}"
         ".transcript{min-height:240px;max-height:360px;padding:12px;}"
         ".composer-row{grid-template-columns:1fr;}"
         ".composer-row button[type=\"submit\"]{width:100%;}"
         ".voice-controls{grid-template-columns:1fr;}}")))

(def client-js
  "(() => {
  const state = {
    owner: null,
    conversations: [],
    tasks: [],
    activeConvId: localStorage.getItem('kipina_active_conv') || null,
    section: 'conversation',
    voicePhase: 'ready',
    muted: false,
    activeVoiceId: null
  };

  function newReqId() {
    return 'req-' + Math.random().toString(16).slice(2, 8);
  }
  function setActiveConv(id) {
    state.activeConvId = id || null;
    if (id) localStorage.setItem('kipina_active_conv', id);
    const tc = document.getElementById('turn-conv');
    const vc = document.getElementById('voice-conv');
    if (tc && id) tc.value = id;
    if (vc && id) vc.value = id;
  }

  // Auto-generate fresh request ID + workspace chips
  const reqInput = document.getElementById('task-req');
  if (reqInput && !reqInput.value) reqInput.value = newReqId();
  document.querySelectorAll('[data-ws-chip]').forEach(chip => {
    chip.addEventListener('click', () => {
      const ws = chip.getAttribute('data-ws-chip');
      const wsInput = document.getElementById('task-ws');
      if (wsInput && ws) wsInput.value = ws;
      document.querySelectorAll('[data-ws-chip]').forEach(c => c.setAttribute('aria-pressed', String(c === chip)));
    });
  });

  // Conversation | Tasks section switcher
  function setSection(sec) {
    state.section = sec;
    document.querySelectorAll('[data-section-tab]').forEach(btn => {
      btn.setAttribute('aria-selected', String(btn.getAttribute('data-section-tab') === sec));
    });
    document.querySelectorAll('[data-section-pane]').forEach(pane => {
      pane.hidden = pane.getAttribute('data-section-pane') !== sec;
    });
  }
  document.querySelectorAll('[data-section-tab]').forEach(btn => {
    btn.addEventListener('click', () => setSection(btn.getAttribute('data-section-tab')));
  });

  // Mobile session drawer toggle
  const sessionsRail = document.getElementById('sessions-rail');
  document.getElementById('sessions-toggle')?.addEventListener('click', () => {
    if (!sessionsRail) return;
    const collapsed = sessionsRail.getAttribute('data-collapsed') === 'true';
    sessionsRail.setAttribute('data-collapsed', String(!collapsed));
  });

  // Dark / Light theme toggle
  function applyTheme(t) {
    document.documentElement.setAttribute('data-theme', t);
    localStorage.setItem('kipina_theme', t);
    const btn = document.getElementById('theme-toggle');
    if (btn) btn.textContent = t === 'light' ? 'Dark' : 'Light';
  }
  applyTheme(localStorage.getItem('kipina_theme') || 'dark');
  document.getElementById('theme-toggle')?.addEventListener('click', () => {
    const cur = document.documentElement.getAttribute('data-theme') || 'dark';
    applyTheme(cur === 'dark' ? 'light' : 'dark');
  });

  // 6-phase voice orb + Mute toggle
  function setVoicePhase(phase, vsId) {
    state.voicePhase = phase;
    if (vsId) state.activeVoiceId = vsId;
    const display = (phase === 'listening' && state.muted) ? 'muted' : phase;
    const orb = document.getElementById('voice-orb');
    const lbl = document.getElementById('voice-phase-label');
    if (orb) {
      orb.setAttribute('data-phase', display);
      orb.textContent = display.toUpperCase();
    }
    if (lbl) lbl.textContent = display;
  }
  document.getElementById('mute-toggle')?.addEventListener('click', (e) => {
    state.muted = !state.muted;
    const btn = e.currentTarget;
    btn.setAttribute('aria-pressed', String(state.muted));
    btn.textContent = state.muted ? 'Unmute' : 'Mute';
    if (state.voicePhase === 'listening') setVoicePhase('listening', state.activeVoiceId);
  });

  function esc(s) {
    return String(s ?? '').replace(/[&<>\"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]));
  }

  function renderTurnsHtml(turns, emptyMsg) {
    if (!turns || turns.length === 0) return '<div class=\"empty-state\">' + esc(emptyMsg) + '</div>';
    return turns.map(t => {
      const mod = t.modality || 'text';
      const pillCls = mod === 'voice' ? 'pill pill-accent' : 'pill';
      return '<div class=\"bubble ' + esc(t.author) + '\">'
        + '<div class=\"bubble-head\"><span>' + esc(t.author) + '</span><span class=\"' + pillCls + '\">' + esc(mod.toUpperCase()) + '</span></div>'
        + '<div>' + esc(t.message) + '</div></div>';
    }).join('');
  }

  function renderWorkspacePanels() {
    const ownerBadge = document.getElementById('owner-badge');
    if (ownerBadge && state.owner) ownerBadge.textContent = state.owner;
    const convList = document.getElementById('conv-list');
    const transcript = document.getElementById('transcript-feed');
    const voiceTranscript = document.getElementById('voice-transcript');
    const taskList = document.getElementById('task-list');
    const convCount = document.getElementById('conv-count');
    const taskCount = document.getElementById('task-count');
    const activeTitle = document.getElementById('active-conv-title');
    if (convCount) convCount.textContent = String(state.conversations.length);
    if (taskCount) taskCount.textContent = String(state.tasks.length);

    if ((!state.activeConvId || !state.conversations.some(c => c.id === state.activeConvId)) && state.conversations.length > 0) {
      setActiveConv(state.conversations[0].id);
    } else if (state.activeConvId) {
      setActiveConv(state.activeConvId);
    }

    const active = state.conversations.find(c => c.id === state.activeConvId);
    if (activeTitle) activeTitle.textContent = active ? active.title : 'New workspace';

    if (convList) {
      if (state.conversations.length === 0) {
        convList.innerHTML = '<div class=\"empty-state\">No sessions yet.</div>';
      } else {
        convList.innerHTML = state.conversations.map(c => {
          const sel = c.id === state.activeConvId ? 'true' : 'false';
          const n = (c.turns || []).length;
          return '<button type=\"button\" class=\"list-item\" data-conv-id=\"' + esc(c.id) + '\" aria-selected=\"' + sel + '\">'
            + '<strong>' + esc(c.title) + '</strong>'
            + '<div class=\"list-meta\"><span>' + n + (n === 1 ? ' turn' : ' turns') + '</span></div>'
            + '</button>';
        }).join('');
        convList.querySelectorAll('[data-conv-id]').forEach(el => {
          el.addEventListener('click', () => {
            setActiveConv(el.getAttribute('data-conv-id'));
            setSection('conversation');
            if (sessionsRail) sessionsRail.setAttribute('data-collapsed', 'true');
            renderWorkspacePanels();
          });
        });
      }
    }
    const turns = active ? (active.turns || []) : [];
    if (transcript) {
      transcript.innerHTML = renderTurnsHtml(turns, 'Start a conversation or send a message below.');
      transcript.scrollTop = transcript.scrollHeight;
    }
    if (voiceTranscript) {
      voiceTranscript.innerHTML = renderTurnsHtml(turns, 'Tap Start voice to begin a spoken turn on this conversation.');
      voiceTranscript.scrollTop = voiceTranscript.scrollHeight;
    }
    if (taskList) {
      if (state.tasks.length === 0) {
        taskList.innerHTML = '<div class=\"empty-state\">No tasks admitted yet.</div>';
      } else {
        taskList.innerHTML = state.tasks.map(t =>
          '<div class=\"task-row\"><strong>' + esc(t.instruction) + '</strong>'
          + '<div class=\"list-meta\"><span class=\"pill pill-info\">' + esc(t.workspace) + '</span><span class=\"pill pill-accent\">accepted</span></div></div>'
        ).join('');
      }
    }
  }

  async function callApi(method, path, body) {
    const token = localStorage.getItem('kipina_token') || '';
    const headers = {'Accept': 'application/json'};
    if (token) headers['Authorization'] = 'Bearer ' + token;
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const res = await fetch(path, {method, headers, body: body === undefined ? undefined : JSON.stringify(body)});
    return res.json();
  }

  async function refreshSilent() {
    try {
      const data = await callApi('GET', '/api/workspace');
      if (data && data.ok) {
        state.owner = data.owner || null;
        state.conversations = data.conversations || [];
        state.tasks = data.tasks || [];
        renderWorkspacePanels();
      }
    } catch (_) {}
  }

  async function dispatch(toolname, input, form) {
    let data;
    if (toolname === 'startConversation') {
      data = await callApi('POST', '/api/conversations', {title: input.title || ''});
      if (data && data.ok && data.conversationId) {
        setActiveConv(data.conversationId);
        setSection('conversation');
        const titleInput = document.getElementById('conv-title');
        if (titleInput) titleInput.value = '';
        await refreshSilent();
      }
    } else if (toolname === 'submitTurn') {
      data = await callApi('POST', '/api/conversations/' + encodeURIComponent(input.conversationId) + '/turns', {message: input.message});
      if (data && data.ok) {
        setActiveConv(input.conversationId);
        const msgInput = document.getElementById('turn-msg');
        if (msgInput) msgInput.value = '';
        await refreshSilent();
      }
    } else if (toolname === 'admitTask') {
      data = await callApi('POST', '/api/tasks', {requestId: input.requestId, workspace: input.workspace, instruction: input.instruction});
      if (data && data.ok) {
        const instrInput = document.getElementById('task-instr');
        if (instrInput) instrInput.value = '';
        if (reqInput) reqInput.value = newReqId();
        await refreshSilent();
      }
    } else if (toolname === 'readWorkspace') {
      data = await callApi('GET', '/api/workspace');
      if (data && data.ok) {
        state.owner = data.owner || null;
        state.conversations = data.conversations || [];
        state.tasks = data.tasks || [];
        renderWorkspacePanels();
      }
    } else if (toolname === 'startVoiceSession') {
      setVoicePhase('starting');
      data = await callApi('POST', '/api/conversations/' + encodeURIComponent(input.conversationId) + '/voice', {});
      if (data && data.ok && data.voiceSessionId) {
        state.muted = false;
        setActiveConv(input.conversationId);
        setVoicePhase('listening', data.voiceSessionId);
        const s1 = document.getElementById('spoken-vs');
        const s2 = document.getElementById('stop-vs');
        if (s1) s1.value = data.voiceSessionId;
        if (s2) s2.value = data.voiceSessionId;
        await refreshSilent();
      } else {
        setVoicePhase('ready');
      }
    } else if (toolname === 'submitSpokenTurn') {
      setVoicePhase('thinking', input.voiceSessionId);
      data = await callApi('POST', '/api/voice/' + encodeURIComponent(input.voiceSessionId) + '/turns', {transcript: input.transcript});
      if (data && data.ok) {
        setVoicePhase('speaking', input.voiceSessionId);
        const txInput = document.getElementById('spoken-tx');
        if (txInput) txInput.value = '';
        await refreshSilent();
        setTimeout(() => { if (state.voicePhase === 'speaking') setVoicePhase('listening', input.voiceSessionId); }, 450);
      }
    } else if (toolname === 'stopVoiceSession') {
      data = await callApi('POST', '/api/voice/' + encodeURIComponent(input.voiceSessionId) + '/stop', {reason: input.reason || ''});
      if (data && data.ok) setVoicePhase('stopped', input.voiceSessionId);
    }
    const card = form?.closest('.card') || document.querySelector('form[toolname=\"' + toolname + '\"]')?.closest('.card');
    const alert = card?.querySelector('[role=\"alert\"]');
    if (alert && data) alert.textContent = data.message || JSON.stringify(data);
    return data;
  }

  document.addEventListener('submit', async (e) => {
    const form = e.target;
    if (!(form instanceof HTMLFormElement) || !form.getAttribute('toolname')) return;
    e.preventDefault();
    const input = Object.fromEntries(new FormData(form).entries());
    await dispatch(form.getAttribute('toolname'), input, form);
  });

  if (navigator.modelContext && navigator.modelContext.registerTool) {
    for (const form of document.querySelectorAll('form[toolname]')) {
      const name = form.getAttribute('toolname');
      navigator.modelContext.registerTool({
        name,
        description: name,
        execute: async (input) => ({content: [{type: 'text', text: JSON.stringify(await dispatch(name, input || {}))}]})
      });
    }
  }
  refreshSilent();
})();\n")

(defn- pi-header [title subtitle active-page show-sync?]
  [:header {:class "pi-header"}
   [:div {:class "pi-brand"}
    [:div {:class "pi-mark" :aria-hidden "true"} "✦"]
    [:div
     [:h1 title]
     [:div {:class "pi-sub" :id (when (= active-page :workspace) "active-conv-title")} subtitle]]]
   [:nav {:class "pi-nav" :aria-label "Primary"}
    [:span {:id "owner-badge" :class "pill pi-sub"} "Tailnet"]
    (when show-sync?
      [:span {:class "card" :style "padding:0;border:none;background:transparent;display:inline-flex;align-items:center;gap:6px;"}
       [:form {:class "pi-sync-form" :toolname "readWorkspace" :method "get" :action "/api/workspace"}
        [:button {:type "submit"} "Refresh"]]
       [:span {:class "pi-sync-alert" :role "alert" :data-result ""}]])
    [:a {:class "pi-tab" :href "/" :aria-current (when (= active-page :workspace) "page")} "Workspace"]
    [:a {:class "pi-tab" :href "/voice" :aria-current (when (= active-page :voice) "page")} "Voice"]
    [:button {:id "theme-toggle" :type "button" :class "pi-icon-btn"} "Light"]]])

(defn render-home [tokens-path]
  (str "<!doctype html>\n"
       (h/html
        [:html {:lang "en" :data-theme "dark"}
         [:head
          [:meta {:charset "utf-8"}]
          [:meta {:name "viewport" :content "width=device-width,initial-scale=1"}]
          [:title "Kipinä — Owner Workspace"]
          [:style (h/raw (css-from-tokens tokens-path))]]
         [:body
          (pi-header "Kipinä" "Owner workspace" :workspace true)
          [:main {:class "pi-ws-shell"}
           ;; Left rail: calm session history + new conversation (collapsible on mobile)
           [:aside {:id "sessions-rail" :class "stack sessions-rail" :data-collapsed "true"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Sessions"]
              [:span {:id "conv-count" :class "pill pill-accent"} "0"]]
             [:form {:toolname "startConversation" :method "post" :action "/api/conversations"}
              [:label {:for "conv-title"} "Conversation title"]
              [:input {:id "conv-title" :name "title" :type "text" :placeholder "New session title"}]
              [:button {:type "submit"} "New conversation"]]
             [:div {:role "alert" :data-result ""}]
             [:div {:id "conv-list" :class "list"}
              [:div {:class "empty-state"} "No sessions yet."]]]]

           ;; Main focused stage: Conversation | Tasks switcher (first on mobile)
           [:section {:class "pi-stage-wrap pi-main-stage"}
            [:div {:class "seg-bar"}
             [:div {:class "seg-group" :role "tablist" :aria-label "Workspace sections"}
              [:button {:type "button" :class "seg-btn" :role "tab" :data-section-tab "conversation" :aria-selected "true"} "Conversation"]
              [:button {:type "button" :class "seg-btn" :role "tab" :data-section-tab "tasks" :aria-selected "false"}
               "Tasks " [:span {:id "task-count" :class "pill"} "0"]]]
             [:button {:id "sessions-toggle" :type "button" :class "pi-icon-btn mobile-only"} "Sessions"]]

            ;; Pane 1: Conversation
            [:article {:class "card pane" :data-section-pane "conversation"}
             [:div {:class "card-head"}
              [:h2 "Active transcript"]
              [:span {:class "pill pill-info"} "TEXT + VOICE"]]
             [:div {:id "transcript-feed" :class "transcript"}
              [:div {:class "empty-state"} "Start a conversation or send a message below."]]
             [:form {:toolname "submitTurn" :method "post" :action "/api/conversations/{conversationId}/turns"}
              [:div {:class "composer-row"}
               [:div
                [:label {:for "turn-msg"} "Message"]
                [:input {:id "turn-msg" :name "message" :type "text" :required true :placeholder "Ask or instruct Kipinä…"}]]
               [:button {:type "submit"} "Send"]]
              [:details {:class "plumbing"}
               [:summary "Session ID (auto-bound)"]
               [:label {:for "turn-conv"} "Conversation"]
               [:input {:id "turn-conv" :name "conversationId" :type "text" :required true :placeholder "conv-..."}]]]
             [:div {:role "alert" :data-result ""}]]

            ;; Pane 2: Tasks
            [:article {:class "card pane" :data-section-pane "tasks" :hidden true}
             [:div {:class "card-head"}
              [:h2 "Tasks"]
              [:span {:class "pill"} "IDEMPOTENT"]]
             [:form {:toolname "admitTask" :method "post" :action "/api/tasks"}
              [:label {:for "task-ws"} "Workspace"]
              [:input {:id "task-ws" :name "workspace" :type "text" :required true :value "main"}]
              [:div {:class "chips" :aria-label "Eligible workspaces"}
               [:button {:type "button" :class "chip" :data-ws-chip "main" :aria-pressed "true"} "main"]
               [:button {:type "button" :class "chip" :data-ws-chip "docs" :aria-pressed "false"} "docs"]]
              [:div {:class "composer-row"}
               [:div
                [:label {:for "task-instr"} "Instruction"]
                [:input {:id "task-instr" :name "instruction" :type "text" :required true :placeholder "Check release notes"}]]
               [:button {:type "submit"} "Admit task"]]
              [:details {:class "plumbing"}
               [:summary "Idempotency key (auto-generated)"]
               [:label {:for "task-req"} "Request ID"]
               [:input {:id "task-req" :name "requestId" :type "text" :required true :placeholder "req-1"}]]]
             [:div {:role "alert" :data-result ""}]
             [:div {:id "task-list" :class "list"}
              [:div {:class "empty-state"} "No tasks admitted yet."]]]]]
          [:script {:src "/client.js"}]]])))

(defn render-voice [tokens-path]
  (str "<!doctype html>\n"
       (h/html
        [:html {:lang "en" :data-theme "dark"}
         [:head
          [:meta {:charset "utf-8"}]
          [:meta {:name "viewport" :content "width=device-width,initial-scale=1"}]
          [:title "Kipinä Voice — Live Voice Turn"]
          [:style (h/raw (css-from-tokens tokens-path))]]
         [:body
          (pi-header "Kipinä Voice" "Explicit voice turn & barge-in" :voice false)
          [:main {:class "pi-voice-shell"}
           ;; Left stage: 6-phase orb + Start / Mute / Stop control bar
           [:aside {:class "stack"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Voice stage"]
              [:span {:id "voice-phase-label" :class "pill pill-accent"} "ready"]]
             [:div {:class "voice-stage"}
              [:div {:id "voice-orb" :class "voice-orb" :data-phase "ready"} "READY"]
              [:div {:class "pi-sub"} "Mic activates only on explicit Start voice."]]
             [:div {:class "voice-controls"}
              [:form {:toolname "startVoiceSession" :method "post" :action "/api/conversations/{conversationId}/voice"}
               [:button {:type "submit"} "Start voice"]
               [:details {:class "plumbing"}
                [:summary "Session"]
                [:label {:for "voice-conv"} "Conversation"]
                [:input {:id "voice-conv" :name "conversationId" :type "text" :required true :placeholder "conv-..."}]]]
              [:button {:id "mute-toggle" :type "button" :class "btn-warn" :aria-pressed "false"} "Mute"]
              [:form {:toolname "stopVoiceSession" :method "post" :action "/api/voice/{voiceSessionId}/stop"}
               [:button {:type "submit" :class "btn-danger"} "Stop voice"]
               [:details {:class "plumbing"}
                [:summary "Reason"]
                [:label {:for "stop-vs"} "Voice session"]
                [:input {:id "stop-vs" :name "voiceSessionId" :type "text" :required true}]
                [:label {:for "stop-reason"} "Stop reason"]
                [:input {:id "stop-reason" :name "reason" :type "text" :value "barge-in"}]]]]
             [:div {:role "alert" :data-result ""}]]]

           ;; Right stage: shared TEXT + VOICE transcript + spoken composer
           [:section {:class "stack pi-main-stage"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Shared transcript"]
              [:span {:class "pill pill-accent"} "TEXT + VOICE"]]
             [:div {:id "voice-transcript" :class "transcript"}
              [:div {:class "empty-state"} "Tap Start voice to begin a spoken turn on this conversation."]]
             [:form {:toolname "submitSpokenTurn" :method "post" :action "/api/voice/{voiceSessionId}/turns"}
              [:div {:class "composer-row"}
               [:div
                [:label {:for "spoken-tx"} "Spoken transcript"]
                [:input {:id "spoken-tx" :name "transcript" :type "text" :required true :placeholder "Speak or type a voice turn…"}]]
               [:button {:type "submit"} "Send spoken turn"]]
              [:details {:class "plumbing"}
               [:summary "Voice session ID (auto-bound)"]
               [:label {:for "spoken-vs"} "Voice session"]
               [:input {:id "spoken-vs" :name "voiceSessionId" :type "text" :required true}]]]
             [:div {:role "alert" :data-result ""}]]]]
          [:script {:src "/client.js"}]]])))
