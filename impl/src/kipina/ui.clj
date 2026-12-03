(ns kipina.ui
  "Hiccup SSR workspace styled strictly via DTCG tokens.json (awp-v2 Pi Design System v1.2.0)
   and governed by docs/plan/*/affordances.yaml."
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
         ".pi-header{height:var(--header-h);border-bottom:1px solid var(--border);background:var(--card);display:flex;align-items:center;justify-content:space-between;padding:0 20px;gap:16px;position:sticky;top:0;z-index:10;}"
         ".pi-brand{display:flex;align-items:center;gap:12px;}"
         ".pi-mark{width:34px;height:34px;border-radius:var(--radius-sm);background:var(--surface-raised);border:1px solid var(--border-strong);display:grid;place-items:center;color:var(--accent);font-weight:700;font-size:1.1rem;}"
         ".pi-brand h1{margin:0;font-size:1.1rem;letter-spacing:0.03em;color:var(--ink);}"
         ".pi-sub{color:var(--muted);font-size:var(--font-small);}"
         ".pi-nav{display:flex;align-items:center;gap:8px;}"
         ".pi-tab{display:inline-flex;align-items:center;min-height:36px;padding:0 14px;border-radius:var(--radius-pill);border:1px solid var(--border);color:var(--muted);text-decoration:none;font-size:var(--font-small);font-weight:600;}"
         ".pi-tab[aria-current=\"page\"]{background:var(--surface-raised);color:var(--accent);border-color:var(--accent);}"
         ".pi-tab:hover{color:var(--ink);border-color:var(--border-strong);}"
         ".pi-theme-btn{margin:0;min-height:36px;padding:0 12px;border-radius:var(--radius-pill);border:1px solid var(--border);background:var(--surface-raised);color:var(--ink);font-size:var(--font-small);font-weight:600;cursor:pointer;}"
         ".pi-theme-btn:hover{border-color:var(--border-strong);background:var(--card);}"
         ".pi-shell{width:100%;max-width:var(--content-w);margin:0 auto;padding:20px;display:grid;grid-template-columns:300px minmax(0,1fr) 330px;gap:18px;flex:1;align-items:start;}"
         ".pi-voice-shell{width:100%;max-width:1180px;margin:0 auto;padding:20px;display:grid;grid-template-columns:360px minmax(0,1fr);gap:18px;flex:1;align-items:start;}"
         "@media(max-width:1080px){"
         ".pi-shell{grid-template-columns:280px minmax(0,1fr);padding:16px;gap:14px;}"
         ".pi-shell>aside:last-child{grid-column:1/-1;}"
         ".pi-voice-shell{grid-template-columns:300px minmax(0,1fr);padding:16px;gap:14px;}}"
         "@media(max-width:600px){"
         ".pi-header{height:56px;padding:0 12px;gap:8px;}"
         ".pi-sub,#owner-badge{display:none;}"
         ".pi-brand h1{font-size:0.95rem;}"
         ".pi-mark{width:30px;height:30px;font-size:0.95rem;}"
         ".pi-nav{gap:6px;}"
         ".pi-tab,.pi-theme-btn{padding:0 10px;min-height:36px;font-size:11px;}"
         ".pi-shell,.pi-voice-shell{grid-template-columns:1fr;padding:12px;gap:12px;}"
         ".pi-shell>aside:last-child{grid-column:auto;}"
         ".pi-main-stage{order:-1;}"
         ".transcript{min-height:200px;max-height:320px;}}"
         ".stack{display:flex;flex-direction:column;gap:16px;}"
         ".card{background:var(--card);border:1px solid var(--border);border-radius:var(--radius-md);padding:16px;}"
         ".card-head{display:flex;justify-content:space-between;align-items:center;gap:8px;margin-bottom:10px;}"
         ".card h2{margin:0;font-size:0.95rem;letter-spacing:0.02em;text-transform:uppercase;color:var(--muted);}"
         ".pill{display:inline-flex;align-items:center;gap:6px;padding:2px 10px;border-radius:var(--radius-pill);font-size:var(--font-small);font-weight:600;background:var(--surface-raised);border:1px solid var(--border);color:var(--muted);}"
         ".pill-accent{color:var(--accent);border-color:var(--accent);}"
         ".pill-info{color:var(--info);border-color:var(--info);}"
         ".pill-danger{color:var(--danger);border-color:var(--danger);}"
         ".chips{display:flex;flex-wrap:wrap;gap:6px;margin-top:6px;}"
         ".chip{min-height:30px;padding:0 10px;border-radius:var(--radius-pill);border:1px solid var(--border);background:var(--bg);color:var(--muted);font-family:inherit;font-size:var(--font-small);font-weight:600;cursor:pointer;}"
         ".chip:hover,.chip[aria-pressed=\"true\"]{border-color:var(--info);color:var(--info);background:var(--surface-raised);}"
         "label{display:block;font-size:var(--font-small);font-weight:600;color:var(--muted);margin-top:10px;}"
         "input{width:100%;min-height:var(--touch);padding:8px 12px;margin-top:4px;border:1px solid var(--border);border-radius:var(--radius-sm);background:var(--bg);color:var(--ink);font-family:inherit;font-size:inherit;}"
         "input:focus{outline:var(--focus-w) solid var(--ring);outline-offset:1px;border-color:var(--border-strong);}"
         "button[type=\"submit\"]{margin-top:12px;min-height:var(--touch);padding:8px 16px;border:none;border-radius:var(--radius-sm);background:var(--accent);color:var(--accent-ink);font-family:inherit;font-weight:700;cursor:pointer;width:100%;}"
         "button[type=\"submit\"]:hover{background:var(--accent-strong);}"
         "button.btn-secondary{background:var(--surface-raised);color:var(--ink);border:1px solid var(--border-strong);}"
         "button.btn-secondary:hover{border-color:var(--accent);color:var(--accent);background:var(--bg);}"
         "button.btn-danger{background:var(--surface-raised);color:var(--danger);border:1px solid var(--danger);}"
         "button.btn-danger:hover{background:var(--danger);color:var(--accent-ink);}"
         "[role=\"alert\"]:not(:empty){margin-top:12px;padding:10px 12px;border:1px solid var(--border);border-radius:var(--radius-sm);background:var(--surface-raised);font-size:var(--font-small);color:var(--ink);overflow-wrap:anywhere;}"
         ".list{display:flex;flex-direction:column;gap:8px;margin-top:12px;}"
         ".list-item{padding:10px 12px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--bg);cursor:pointer;text-align:left;width:100%;color:var(--ink);font-family:inherit;}"
         ".list-item:hover,.list-item[aria-selected=\"true\"]{border-color:var(--accent);background:var(--surface-raised);}"
         ".list-meta{display:flex;justify-content:space-between;gap:8px;font-size:var(--font-small);color:var(--muted);margin-top:4px;}"
         ".transcript{min-height:260px;max-height:420px;overflow-y:auto;display:flex;flex-direction:column;gap:10px;padding:12px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--bg);margin-bottom:12px;}"
         ".bubble{padding:10px 12px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--card);max-width:92%;}"
         ".bubble.owner{align-self:flex-end;border-color:var(--border-strong);background:var(--surface-raised);}"
         ".bubble.assistant{align-self:flex-start;border-left:3px solid var(--accent);}"
         ".bubble-head{display:flex;align-items:center;gap:8px;font-size:var(--font-small);color:var(--muted);margin-bottom:4px;}"
         ".empty-state{color:var(--muted);font-size:var(--font-small);margin:auto;text-align:center;padding:24px;}"
         ".voice-stage{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:12px;padding:24px 16px;border-radius:var(--radius-md);border:1px solid var(--border);background:var(--bg);margin-bottom:14px;}"
         ".voice-orb{width:84px;height:84px;border-radius:var(--radius-pill);border:2px solid var(--border-strong);background:var(--surface-raised);display:grid;place-items:center;color:var(--muted);font-weight:700;font-size:0.85rem;transition:all 180ms ease-out;}"
         ".voice-orb[data-phase=\"listening\"]{border-color:var(--accent);color:var(--accent);box-shadow:0 0 0 6px var(--surface-raised),0 0 24px var(--accent);}"
         ".voice-orb[data-phase=\"stopped\"]{border-color:var(--danger);color:var(--danger);}"
         ".task-row{padding:10px 12px;border-radius:var(--radius-sm);border:1px solid var(--border);background:var(--bg);}"
         ".task-row strong{display:block;font-size:0.9rem;}"
         "code{font-size:0.85em;color:var(--info);}")))

(def client-js
  "(() => {
  const state = {
    owner: null,
    conversations: [],
    tasks: [],
    activeConvId: localStorage.getItem('kipina_active_conv') || null,
    voicePhase: 'ready',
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

  function applyTheme(t) {
    document.documentElement.setAttribute('data-theme', t);
    localStorage.setItem('kipina_theme', t);
    const btn = document.getElementById('theme-toggle');
    if (btn) btn.textContent = t === 'light' ? 'Dark mode' : 'Light mode';
  }
  applyTheme(localStorage.getItem('kipina_theme') || 'dark');
  document.getElementById('theme-toggle')?.addEventListener('click', () => {
    const cur = document.documentElement.getAttribute('data-theme') || 'dark';
    applyTheme(cur === 'dark' ? 'light' : 'dark');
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
    if (convCount) convCount.textContent = String(state.conversations.length);
    if (taskCount) taskCount.textContent = String(state.tasks.length);

    if ((!state.activeConvId || !state.conversations.some(c => c.id === state.activeConvId)) && state.conversations.length > 0) {
      setActiveConv(state.conversations[0].id);
    } else if (state.activeConvId) {
      setActiveConv(state.activeConvId);
    }

    if (convList) {
      if (state.conversations.length === 0) {
        convList.innerHTML = '<div class=\"empty-state\">No conversations yet. Start one above.</div>';
      } else {
        convList.innerHTML = state.conversations.map(c => {
          const sel = c.id === state.activeConvId ? 'true' : 'false';
          const n = (c.turns || []).length;
          return '<button type=\"button\" class=\"list-item\" data-conv-id=\"' + esc(c.id) + '\" aria-selected=\"' + sel + '\">'
            + '<strong>' + esc(c.title) + '</strong>'
            + '<div class=\"list-meta\"><code>' + esc(c.id) + '</code><span>' + n + ' turns</span></div>'
            + '</button>';
        }).join('');
        convList.querySelectorAll('[data-conv-id]').forEach(el => {
          el.addEventListener('click', () => {
            setActiveConv(el.getAttribute('data-conv-id'));
            renderWorkspacePanels();
          });
        });
      }
    }
    const active = state.conversations.find(c => c.id === state.activeConvId);
    const turns = active ? (active.turns || []) : [];
    if (transcript) {
      transcript.innerHTML = renderTurnsHtml(turns, 'Select or start a conversation and send a turn.');
      transcript.scrollTop = transcript.scrollHeight;
    }
    if (voiceTranscript) {
      voiceTranscript.innerHTML = renderTurnsHtml(turns, 'Start a voice session and speak or enter a transcript.');
      voiceTranscript.scrollTop = voiceTranscript.scrollHeight;
    }
    if (taskList) {
      if (state.tasks.length === 0) {
        taskList.innerHTML = '<div class=\"empty-state\">No admitted tasks yet.</div>';
      } else {
        taskList.innerHTML = state.tasks.map(t =>
          '<div class=\"task-row\"><strong>' + esc(t.instruction) + '</strong>'
          + '<div class=\"list-meta\"><code>' + esc(t.id) + '</code><span class=\"pill pill-info\">' + esc(t.workspace) + '</span></div></div>'
        ).join('');
      }
    }
  }

  function setVoicePhase(phase, vsId) {
    state.voicePhase = phase;
    if (vsId) state.activeVoiceId = vsId;
    const orb = document.getElementById('voice-orb');
    const lbl = document.getElementById('voice-phase-label');
    if (orb) {
      orb.setAttribute('data-phase', phase);
      orb.textContent = phase.toUpperCase();
    }
    if (lbl) lbl.textContent = vsId ? (phase + ' · ' + vsId) : phase;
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
      data = await callApi('POST', '/api/conversations/' + encodeURIComponent(input.conversationId) + '/voice', {});
      if (data && data.ok && data.voiceSessionId) {
        setActiveConv(input.conversationId);
        setVoicePhase('listening', data.voiceSessionId);
        const s1 = document.getElementById('spoken-vs');
        const s2 = document.getElementById('stop-vs');
        if (s1) s1.value = data.voiceSessionId;
        if (s2) s2.value = data.voiceSessionId;
        await refreshSilent();
      }
    } else if (toolname === 'submitSpokenTurn') {
      data = await callApi('POST', '/api/voice/' + encodeURIComponent(input.voiceSessionId) + '/turns', {transcript: input.transcript});
      if (data && data.ok) {
        const txInput = document.getElementById('spoken-tx');
        if (txInput) txInput.value = '';
        await refreshSilent();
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

(defn- pi-header [title subtitle active-page]
  [:header {:class "pi-header"}
   [:div {:class "pi-brand"}
    [:div {:class "pi-mark" :aria-hidden "true"} "✦"]
    [:div
     [:h1 title]
     [:div {:class "pi-sub"} subtitle]]]
   [:nav {:class "pi-nav" :aria-label "Primary"}
    [:span {:id "owner-badge" :class "pill pi-sub"} "Tailnet"]
    [:a {:class "pi-tab" :href "/" :aria-current (when (= active-page :workspace) "page")} "Workspace"]
    [:a {:class "pi-tab" :href "/voice" :aria-current (when (= active-page :voice) "page")} "Voice"]
    [:button {:id "theme-toggle" :type "button" :class "pi-theme-btn"} "Light mode"]]])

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
          (pi-header "Kipinä" "Owner session & task core" :workspace)
          [:main {:class "pi-shell"}
           ;; Left rail: start conversation + live sessions list + compact refresh
           [:aside {:class "stack"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Conversations"]
              [:span {:id "conv-count" :class "pill pill-accent"} "0"]]
             [:form {:toolname "startConversation" :method "post" :action "/api/conversations"}
              [:label {:for "conv-title"} "Conversation title"]
              [:input {:id "conv-title" :name "title" :type "text" :placeholder "Release prep"}]
              [:button {:type "submit"} "New conversation"]]
             [:div {:role "alert" :data-result ""}]
             [:div {:id "conv-list" :class "list"}
              [:div {:class "empty-state"} "No conversations yet."]]]
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Workspace"]
              [:span {:class "pill"} "SQLite WAL"]]
             [:form {:toolname "readWorkspace" :method "get" :action "/api/workspace"}
              [:button {:type "submit" :class "btn-secondary"} "Refresh"]]
             [:div {:role "alert" :data-result ""}]]]

           ;; Center stage: live transcript + composer (first on mobile)
           [:section {:class "stack pi-main-stage"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Active transcript"]
              [:span {:class "pill pill-info"} "TEXT + VOICE"]]
             [:div {:id "transcript-feed" :class "transcript"}
              [:div {:class "empty-state"} "Select or start a conversation and send a turn."]]
             [:form {:toolname "submitTurn" :method "post" :action "/api/conversations/{conversationId}/turns"}
              [:label {:for "turn-conv"} "Conversation"]
              [:input {:id "turn-conv" :name "conversationId" :type "text" :required true :placeholder "conv-..."}]
              [:label {:for "turn-msg"} "Message"]
              [:input {:id "turn-msg" :name "message" :type "text" :required true :placeholder "Summarize today's open tasks"}]
              [:button {:type "submit"} "Send"]]
             [:div {:role "alert" :data-result ""}]]]

           ;; Right rail: idempotent task admission + accepted queue
           [:aside {:class "stack"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Admit task"]
              [:span {:id "task-count" :class "pill"} "0"]]
             [:form {:toolname "admitTask" :method "post" :action "/api/tasks"}
              [:label {:for "task-req"} "Request ID"]
              [:input {:id "task-req" :name "requestId" :type "text" :required true :placeholder "req-1"}]
              [:label {:for "task-ws"} "Workspace"]
              [:input {:id "task-ws" :name "workspace" :type "text" :required true :value "main"}]
              [:div {:class "chips" :aria-label "Eligible workspaces"}
               [:button {:type "button" :class "chip" :data-ws-chip "main" :aria-pressed "true"} "main"]
               [:button {:type "button" :class "chip" :data-ws-chip "docs" :aria-pressed "false"} "docs"]]
              [:label {:for "task-instr"} "Instruction"]
              [:input {:id "task-instr" :name "instruction" :type "text" :required true :placeholder "Check release notes"}]
              [:button {:type "submit"} "Admit task"]]
             [:div {:role "alert" :data-result ""}]
             [:div {:id "task-list" :class "list"}
              [:div {:class "empty-state"} "No admitted tasks yet."]]]]]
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
          (pi-header "Kipinä Voice" "Explicit voice turn & barge-in" :voice)
          [:main {:class "pi-voice-shell"}
           ;; Left column: voice orb + explicit start + barge-in stop
           [:aside {:class "stack"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Voice session"]
              [:span {:id "voice-phase-label" :class "pill"} "ready"]]
             [:div {:class "voice-stage"}
              [:div {:id "voice-orb" :class "voice-orb" :data-phase "ready"} "READY"]
              [:div {:class "pi-sub"} "Microphone activates only on explicit Start voice."]]
             [:form {:toolname "startVoiceSession" :method "post" :action "/api/conversations/{conversationId}/voice"}
              [:label {:for "voice-conv"} "Conversation"]
              [:input {:id "voice-conv" :name "conversationId" :type "text" :required true :placeholder "conv-12345678"}]
              [:button {:type "submit"} "Start voice"]]
             [:div {:role "alert" :data-result ""}]]
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Interrupt / Stop"]
              [:span {:class "pill pill-danger"} "BARGE-IN"]]
             [:form {:toolname "stopVoiceSession" :method "post" :action "/api/voice/{voiceSessionId}/stop"}
              [:label {:for "stop-vs"} "Voice session"]
              [:input {:id "stop-vs" :name "voiceSessionId" :type "text" :required true}]
              [:label {:for "stop-reason"} "Stop reason"]
              [:input {:id "stop-reason" :name "reason" :type "text" :placeholder "barge-in"}]
              [:button {:type "submit" :class "btn-danger"} "Stop voice"]]
             [:div {:role "alert" :data-result ""}]]]

           ;; Right column: live spoken transcript feed + spoken turn composer
           [:section {:class "stack"}
            [:article {:class "card"}
             [:div {:class "card-head"}
              [:h2 "Spoken turn"]
              [:span {:class "pill pill-accent"} "SHARED HISTORY"]]
             [:div {:id "voice-transcript" :class "transcript"}
              [:div {:class "empty-state"} "Start a voice session and speak or enter a transcript."]]
             [:form {:toolname "submitSpokenTurn" :method "post" :action "/api/voice/{voiceSessionId}/turns"}
              [:label {:for "spoken-vs"} "Voice session"]
              [:input {:id "spoken-vs" :name "voiceSessionId" :type "text" :required true}]
              [:label {:for "spoken-tx"} "Spoken transcript"]
              [:input {:id "spoken-tx" :name "transcript" :type "text" :required true :placeholder "Check open release tasks"}]
              [:button {:type "submit"} "Send spoken turn"]]
             [:div {:role "alert" :data-result ""}]]]]
          [:script {:src "/client.js"}]]])))
