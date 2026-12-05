(ns kipina.ui
  "Hiccup2 SSR + DTCG token CSS + progressive WebMCP client dispatcher (ADR-003).
   All colors derive strictly from docs/plan/tokens.json; all screens, forms, ARIA labels,
   alert boxes, and toolname bindings follow docs/plan/*/affordances.yaml."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [hiccup2.core :as h]
            [kipina.tokens :as tokens]))

(def ^:private base-css
  "
*, *::before, *::after { box-sizing: border-box; }
html, body {
  margin: 0; padding: 0; max-width: 100%; overflow-x: hidden;
  background: var(--color-canvas); color: var(--color-text);
  font-family: var(--font-family); font-size: var(--font-body); line-height: 1.5;
}
a { color: var(--color-info); text-decoration: none; }
a:hover { text-decoration: underline; }
:focus-visible { outline: var(--size-focus) solid var(--color-focus); outline-offset: 2px; }

.pi-header {
  position: sticky; top: 0; z-index: 20;
  display: flex; align-items: center; justify-content: space-between; gap: var(--space-3);
  height: var(--size-header); padding: 0 var(--space-4);
  background: var(--color-surface); border-bottom: 1px solid var(--color-border);
}
.pi-brand { display: flex; align-items: center; gap: var(--space-3); min-width: 0; }
.pi-mark {
  display: inline-flex; align-items: center; justify-content: center;
  width: 36px; height: 36px; border-radius: var(--radius);
  border: 1px solid var(--color-accent-strong);
  background: var(--color-surface-raised); color: var(--color-accent); font-weight: 700;
  flex-shrink: 0;
}
.pi-title-wrap { min-width: 0; }
.pi-title-wrap h1 { margin: 0; font-size: 16px; line-height: 1.2; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.pi-subtitle { font-size: var(--font-small); color: var(--color-text-muted); }

.pi-nav { display: flex; align-items: center; gap: var(--space-2); flex-wrap: wrap; }
.pi-nav a {
  display: inline-flex; align-items: center; min-height: 36px; padding: 0 var(--space-3);
  border-radius: var(--radius-pill); border: 1px solid var(--color-border);
  background: var(--color-surface-raised); color: var(--color-text);
  font-size: var(--font-small); transition: border-color var(--motion-fast);
}
.pi-nav a[aria-current='page'] {
  border-color: var(--color-accent); color: var(--color-accent);
}
.pi-meta { display: flex; align-items: center; gap: var(--space-2); flex-shrink: 0; }
.owner-badge {
  display: inline-flex; align-items: center; gap: var(--space-2);
  padding: 4px var(--space-3); border-radius: var(--radius-pill);
  border: 1px solid var(--color-border); background: var(--color-surface-raised);
  font-size: var(--font-small); color: var(--color-text-muted);
}
.status-dot { width: 8px; height: 8px; border-radius: var(--radius-pill); background: var(--color-accent); display: inline-block; }
.status-dot.unauth { background: var(--color-warning); }

.container { max-width: var(--size-content); margin: 0 auto; padding: var(--space-4); width: 100%; }
.workspace-grid {
  display: grid; gap: var(--space-4);
  grid-template-columns: 280px minmax(0, 1fr) 360px;
  align-items: start;
}
.pane { display: flex; flex-direction: column; gap: var(--space-4); min-width: 0; }
.two-col-grid { display: grid; gap: var(--space-4); grid-template-columns: minmax(0, 1.15fr) minmax(0, 0.85fr); align-items: start; }
.knowledge-grid { display: grid; gap: var(--space-4); grid-template-columns: 240px minmax(0, 1fr) 380px; align-items: start; }

@media (max-width: 1080px) {
  .workspace-grid { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); }
  .pane-tasks { grid-column: 1 / -1; }
  .knowledge-grid { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); }
  .knowledge-detail-col { grid-column: 1 / -1; }
  .two-col-grid { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 600px) {
  .pi-header { height: 56px; padding: 0 var(--space-3); gap: var(--space-2); }
  .owner-badge, .pi-subtitle { display: none; }
  .pi-brand { flex-shrink: 0; }
  .pi-nav { flex-wrap: nowrap; overflow-x: auto; max-width: 100%; scrollbar-width: none; }
  .pi-nav a { padding: 0 var(--space-2); min-height: 32px; font-size: 11px; white-space: nowrap; flex-shrink: 0; }
  .container { padding: var(--space-3); }
  .workspace-grid, .knowledge-grid, .two-col-grid { grid-template-columns: minmax(0, 1fr); }
  .pane-transcript { order: -1; }
}

.card {
  background: var(--color-surface); border: 1px solid var(--color-border);
  border-radius: var(--radius-lg); padding: var(--space-4); min-width: 0;
}
.card h2, .card h3 { margin: 0 0 var(--space-2) 0; font-size: 15px; }
.muted { color: var(--color-text-muted); font-size: var(--font-small); }

.form-field { display: flex; flex-direction: column; gap: var(--space-1); margin-bottom: var(--space-3); }
.form-field label { font-size: var(--font-small); color: var(--color-text-muted); font-weight: 600; }
input[type='text'], input[type='url'], textarea, select {
  width: 100%; max-width: 100%; min-height: var(--size-touch);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius); border: 1px solid var(--color-border-strong);
  background: var(--color-surface-raised); color: var(--color-text);
  font-family: var(--font-family); font-size: var(--font-body);
}
textarea { min-height: 76px; resize: vertical; }

button, .btn {
  display: inline-flex; align-items: center; justify-content: center; gap: var(--space-2);
  min-height: var(--size-touch); padding: 0 var(--space-4);
  border-radius: var(--radius); border: 1px solid var(--color-accent-strong);
  background: var(--color-accent); color: var(--color-accent-text);
  font-family: var(--font-family); font-size: var(--font-body); font-weight: 700;
  cursor: pointer; transition: opacity var(--motion-fast);
}
button:hover, .btn:hover { opacity: 0.92; }
button.btn-outline {
  background: transparent; color: var(--color-text); border-color: var(--color-border-strong);
}
button.btn-danger {
  background: var(--color-danger); color: var(--color-on-danger); border-color: var(--color-danger);
}
button.btn-sm { min-height: 36px; padding: 0 var(--space-3); font-size: var(--font-small); }

.action-alert {
  margin-top: var(--space-3); padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm); font-size: var(--font-small); display: none;
}
.action-alert.is-visible { display: block; }
.action-alert.is-ok {
  border: 1px solid var(--color-accent-strong); background: var(--color-surface-raised); color: var(--color-accent);
}
.action-alert.is-error {
  border: 1px solid var(--color-danger); background: var(--color-surface-raised); color: var(--color-danger);
}

.conv-list, .task-list, .note-list, .topic-list { display: flex; flex-direction: column; gap: var(--space-2); }
.conv-item {
  width: 100%; text-align: left; justify-content: flex-start; min-height: auto;
  padding: var(--space-3); border-radius: var(--radius);
  background: var(--color-surface-raised); color: var(--color-text);
  border: 1px solid var(--color-border); font-weight: 500;
}
.conv-item.is-active { border-color: var(--color-accent); }

.transcript-box { display: flex; flex-direction: column; gap: var(--space-3); min-height: 160px; max-height: 460px; overflow-y: auto; padding: var(--space-2) 0; }
.bubble {
  padding: var(--space-3); border-radius: var(--radius);
  border: 1px solid var(--color-border); background: var(--color-surface-raised);
  max-width: 92%;
}
.bubble.owner { align-self: flex-end; border-color: var(--color-border-strong); }
.bubble.assistant { align-self: flex-start; border-color: var(--color-border); }
.bubble-meta { display: flex; align-items: center; gap: var(--space-2); margin-bottom: var(--space-1); font-size: var(--font-small); color: var(--color-text-muted); }
.pill {
  display: inline-flex; align-items: center; padding: 2px 8px;
  border-radius: var(--radius-pill); font-size: 11px; font-weight: 700;
  border: 1px solid var(--color-border-strong); color: var(--color-text-muted);
  background: var(--color-surface);
}
.pill.text { color: var(--color-info); border-color: var(--color-info); }
.pill.voice { color: var(--color-accent); border-color: var(--color-accent); }
.pill.proposed { color: var(--color-warning); border-color: var(--color-warning); }
.pill.confirmed { color: var(--color-accent); border-color: var(--color-accent); }
.pill.rejected { color: var(--color-danger); border-color: var(--color-danger); }
.pill.superseded { color: var(--color-text-muted); border-color: var(--color-border-strong); }

.voice-orb-wrap { display: flex; align-items: center; gap: var(--space-4); padding: var(--space-3); border-radius: var(--radius); background: var(--color-surface-raised); border: 1px solid var(--color-border); }
.voice-orb {
  width: 56px; height: 56px; border-radius: var(--radius-pill);
  border: 2px solid var(--color-border-strong); background: var(--color-surface);
  display: flex; align-items: center; justify-content: center; flex-shrink: 0;
  font-size: 11px; font-weight: 700; color: var(--color-text-muted);
}
.voice-orb.listening {
  border-color: var(--color-accent); color: var(--color-accent);
  box-shadow: 0 0 0 4px var(--color-border);
}
.voice-orb.stopped { border-color: var(--color-danger); color: var(--color-danger); }

.canvas-box {
  padding: var(--space-4); border-radius: var(--radius);
  border: 1px dashed var(--color-border-strong); background: var(--color-canvas);
  overflow-x: auto; font-size: var(--font-small);
}
.dot-grid-map {
  min-height: 220px; padding: var(--space-4); border-radius: var(--radius);
  border: 1px solid var(--color-border);
  background-color: var(--color-canvas);
  background-image: radial-gradient(var(--color-border-strong) 1px, transparent 1px);
  background-size: 16px 16px;
  display: flex; flex-wrap: wrap; gap: var(--space-3); align-items: center; justify-content: center;
}
.map-node {
  padding: var(--space-2) var(--space-3); border-radius: var(--radius);
  border: 1px solid var(--color-accent-strong); background: var(--color-surface);
  color: var(--color-text); font-size: var(--font-small); cursor: pointer;
}
.map-node.topic { border-radius: var(--radius-pill); border-color: var(--color-info); color: var(--color-info); }
.attr-card {
  display: flex; align-items: center; gap: var(--space-3);
  padding: var(--space-3); border-radius: var(--radius);
  border: 1px solid var(--color-border); background: var(--color-surface-raised);
  margin-top: var(--space-2);
}
.avatar {
  width: 40px; height: 40px; border-radius: var(--radius-pill);
  border: 1px solid var(--color-accent); background: var(--color-surface);
  display: inline-flex; align-items: center; justify-content: center;
  font-weight: 700; color: var(--color-accent); object-fit: cover; flex-shrink: 0;
}
")

(def ^:private client-js
  "
(function () {
  var THEME_KEY = 'kipina-theme';
  function applyTheme(t) {
    if (t === 'light') document.documentElement.setAttribute('data-theme', 'light');
    else document.documentElement.removeAttribute('data-theme');
    var btn = document.getElementById('theme-toggle');
    if (btn) {
      btn.setAttribute('aria-pressed', t === 'light' ? 'true' : 'false');
      btn.textContent = t === 'light' ? 'Dark' : 'Light';
    }
  }
  applyTheme(localStorage.getItem(THEME_KEY) || 'dark');
  var toggleBtn = document.getElementById('theme-toggle');
  if (toggleBtn) {
    toggleBtn.addEventListener('click', function () {
      var next = document.documentElement.getAttribute('data-theme') === 'light' ? 'dark' : 'light';
      localStorage.setItem(THEME_KEY, next);
      applyTheme(next);
    });
  }

  function genReqId() {
    if (window.crypto && crypto.randomUUID) return 'req-' + crypto.randomUUID().slice(0, 8);
    return 'req-' + Math.random().toString(36).slice(2, 10);
  }
  var reqInput = document.querySelector('form[toolname=\"admitTask\"] input[name=\"requestId\"]');
  if (reqInput && !reqInput.value) reqInput.value = genReqId();

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/\"/g, '&quot;');
  }

  function bindConversationId(cid) {
    if (!cid) return;
    document.querySelectorAll('input[name=\"conversationId\"]').forEach(function (el) {
      el.value = cid;
    });
    document.querySelectorAll('.conv-item').forEach(function (el) {
      el.classList.toggle('is-active', el.getAttribute('data-conv-id') === cid);
    });
  }

  function bindVoiceSessionId(vsid, state) {
    if (vsid) {
      document.querySelectorAll('input[name=\"voiceSessionId\"]').forEach(function (el) {
        el.value = vsid;
      });
    }
    var orb = document.getElementById('voice-orb');
    if (orb && state) {
      orb.className = 'voice-orb ' + state;
      orb.textContent = state.toUpperCase();
    }
  }

  function bindNoteId(nid) {
    if (!nid) return;
    document.querySelectorAll('form[toolname=\"approveNote\"] input[name=\"noteId\"], form[toolname=\"rejectNote\"] input[name=\"noteId\"], form[toolname=\"supersedeNote\"] input[name=\"noteId\"], form[toolname=\"attributeNoteSource\"] input[name=\"noteId\"]').forEach(function (el) {
      el.value = nid;
    });
  }

  function renderTranscript(turns) {
    var box = document.getElementById('transcript-box');
    if (!box) return;
    if (!turns || !turns.length) {
      box.innerHTML = '<div class=\"muted\">No turns yet. Start speaking or send a message.</div>';
      return;
    }
    box.innerHTML = turns.map(function (t) {
      var mod = (t.modality || 'text').toUpperCase();
      var cls = t.author === 'owner' ? 'owner' : 'assistant';
      return '<div class=\"bubble ' + cls + '\">' +
        '<div class=\"bubble-meta\"><strong>' + esc(t.author) + '</strong>' +
        '<span class=\"pill ' + esc(t.modality || 'text') + '\">' + esc(mod) + '</span></div>' +
        '<div>' + esc(t.message) + '</div></div>';
    }).join('');
  }

  function renderWorkspace(data) {
    if (data.conversations) {
      var clist = document.getElementById('conv-list');
      if (clist) {
        clist.innerHTML = data.conversations.length ? data.conversations.map(function (c) {
          return '<button type=\"button\" class=\"conv-item\" data-conv-id=\"' + esc(c.id) + '\">' +
            '<div><strong>' + esc(c.title) + '</strong></div>' +
            '<div class=\"muted\">' + esc(c.id) + ' · ' + (c.turnCount || (c.turns ? c.turns.length : 0)) + ' turns</div></button>';
        }).join('') : '<div class=\"muted\">No conversations yet.</div>';
        clist.querySelectorAll('.conv-item').forEach(function (btn) {
          btn.addEventListener('click', function () {
            var cid = btn.getAttribute('data-conv-id');
            bindConversationId(cid);
            var match = (data.conversations || []).find(function (x) { return x.id === cid; });
            if (match) renderTranscript(match.turns || []);
          });
        });
      }
      var active = data.conversation || data.activeConversation || data.conversations[0];
      if (active) {
        bindConversationId(active.id);
        renderTranscript(active.turns || data.turns || []);
      }
    } else if (data.turns) {
      renderTranscript(data.turns);
    }
    if (data.tasks) {
      var tlist = document.getElementById('task-list');
      if (tlist) {
        tlist.innerHTML = data.tasks.length ? data.tasks.map(function (t) {
          return '<div class=\"card\" style=\"padding: var(--space-3);\">' +
            '<div style=\"display:flex;justify-content:space-between;gap:var(--space-2);align-items:center;\">' +
            '<strong>' + esc(t.instruction) + '</strong>' +
            '<span class=\"pill\">' + esc((t.status || 'accepted').toUpperCase()) + '</span></div>' +
            '<div class=\"muted\">' + esc(t.id) + ' · ws=' + esc(t.workspace) + ' · req=' + esc(t.requestId) + '</div></div>';
        }).join('') : '<div class=\"muted\">No admitted tasks yet.</div>';
      }
    }
    if (data.voiceSessionId || (data.voiceSession && data.voiceSession.id)) {
      var vs = data.voiceSession || {};
      bindVoiceSessionId(data.voiceSessionId || vs.id, data.state || vs.state || 'listening');
    }
    if (data.canvas && data.canvas.content) {
      var cb = document.getElementById('live-canvas-box');
      if (cb) cb.innerHTML = '<pre style=\"margin:0;white-space:pre-wrap;\">' + esc(data.canvas.content) + '</pre>';
    }
    if (data.notes) {
      var nlist = document.getElementById('note-list');
      if (nlist) {
        nlist.innerHTML = data.notes.length ? data.notes.map(function (n) {
          var attrs = (n.attributions || []).map(function (a) {
            return '<div class=\"attr-card\">' +
              (a.avatarUrl ? '<img class=\"avatar\" src=\"' + esc(a.avatarUrl) + '\" alt=\"' + esc(a.person) + '\"/>' : '<div class=\"avatar\">' + esc((a.person || '?').slice(0,2).toUpperCase()) + '</div>') +
              '<div><div><strong>' + esc(a.person) + '</strong></div>' +
              '<div class=\"muted\"><a href=\"' + esc(a.url) + '\" target=\"_blank\" rel=\"noopener noreferrer\">' + esc(a.source) + '</a></div></div></div>';
          }).join('');
          var lineage = (n.supersedesNoteId ? '<div class=\"muted\">Supersedes: ' + esc(n.supersedesNoteId) + '</div>' : '') +
                        (n.supersededBy ? '<div class=\"muted\">Superseded by: ' + esc(n.supersededBy) + ' (valid_to ' + esc(n.validTo) + ')</div>' : '');
          return '<div class=\"card note-card\" data-note-id=\"' + esc(n.id) + '\" style=\"padding: var(--space-3); cursor:pointer;\">' +
            '<div style=\"display:flex;justify-content:space-between;gap:var(--space-2);align-items:center;\">' +
            '<strong>' + esc(n.title) + '</strong>' +
            '<span class=\"pill ' + esc(n.status) + '\">' + esc(n.status.toUpperCase()) + '</span></div>' +
            '<div class=\"muted\">' + esc(n.id) + (n.conversationId ? ' · src=' + esc(n.conversationId) : '') + '</div>' +
            '<p style=\"margin:var(--space-2) 0;\">' + esc(n.summary) + '</p>' +
            (n.topics && n.topics.length ? '<div style=\"display:flex;gap:4px;flex-wrap:wrap;\">' + n.topics.map(function (tp) { return '<span class=\"pill\">#' + esc(tp) + '</span>'; }).join('') + '</div>' : '') +
            lineage + attrs + '</div>';
        }).join('') : '<div class=\"muted\">No matching notes found.</div>';
        nlist.querySelectorAll('.note-card').forEach(function (card) {
          card.addEventListener('click', function () {
            bindNoteId(card.getAttribute('data-note-id'));
          });
        });
      }
      if (data.note && data.note.id) bindNoteId(data.note.id);
    }
    if (data.summary && document.getElementById('briefing-output')) {
      var bo = document.getElementById('briefing-output');
      bo.innerHTML = '<div class=\"card\"><h3>Briefing Summary</h3><p>' + esc(data.summary) + '</p>' +
        '<div class=\"muted\">Window since: ' + esc(data.since) + '</div>' +
        '<h4>Recent Sessions (' + (data.sessions || []).length + ')</h4>' +
        '<ul>' + (data.sessions || []).map(function (s) { return '<li>' + esc(s.title) + ' (' + s.turnCount + ' turns)</li>'; }).join('') + '</ul>' +
        '<h4>Tasks (' + (data.tasks || []).length + ')</h4>' +
        '<ul>' + (data.tasks || []).map(function (t) { return '<li>[' + esc(t.status) + '] ' + esc(t.instruction) + '</li>'; }).join('') + '</ul>' +
        '<h4>Decision Evolutions (' + (data.supersededDecisions || []).length + ')</h4>' +
        '<ul>' + (data.supersededDecisions || []).map(function (d) { return '<li>' + esc(d.priorTitle) + ' -> ' + esc(d.newTitle) + '</li>'; }).join('') + '</ul>' +
        '<h4>Credited Teachers & Sources (' + (data.attributions || []).length + ')</h4>' +
        '<ul>' + (data.attributions || []).map(function (a) { return '<li><strong>' + esc(a.person) + '</strong>: <a href=\"' + esc(a.url) + '\" target=\"_blank\" rel=\"noopener noreferrer\">' + esc(a.source) + '</a></li>'; }).join('') + '</ul>' +
        '</div>';
    }
  }

  function buildUrl(template, vals, method) {
    var used = {};
    var path = template.replace(/\\{([^}]+)\\}/g, function (_, k) {
      used[k] = true;
      var v = vals[k] != null ? String(vals[k]).trim() : '';
      return encodeURIComponent(v || '_missing');
    });
    if (method === 'GET') {
      var qs = Object.keys(vals).filter(function (k) { return !used[k] && vals[k] != null && String(vals[k]).trim() !== ''; })
        .map(function (k) { return encodeURIComponent(k) + '=' + encodeURIComponent(String(vals[k]).trim()); }).join('&');
      return qs ? path + '?' + qs : path;
    }
    var body = {};
    Object.keys(vals).forEach(function (k) { if (!used[k]) body[k] = vals[k]; });
    return { path: path, body: body };
  }

  async function invokeFormAction(form, overrideArgs) {
    var method = (form.getAttribute('data-method') || 'POST').toUpperCase();
    var tpl = form.getAttribute('data-path') || form.getAttribute('action');
    var vals = {};
    new FormData(form).forEach(function (v, k) { vals[k] = v; });
    if (overrideArgs && typeof overrideArgs === 'object') {
      Object.keys(overrideArgs).forEach(function (k) { if (overrideArgs[k] !== undefined) vals[k] = overrideArgs[k]; });
    }
    var headers = { 'Accept': 'application/json' };
    var savedTok = sessionStorage.getItem('kipina-bearer-token');
    if (savedTok) headers['Authorization'] = 'Bearer ' + savedTok;

    var opts = { method: method, headers: headers };
    var targetUrl;
    if (method === 'GET') {
      targetUrl = buildUrl(tpl, vals, 'GET');
    } else {
      var built = buildUrl(tpl, vals, method);
      targetUrl = built.path;
      headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(built.body);
    }

    var card = form.closest('.action-card') || form.parentElement;
    var alertEl = card ? card.querySelector('[role=\"alert\"]') : null;
    try {
      var resp = await fetch(targetUrl, opts);
      var data = await resp.json();
      if (alertEl) {
        alertEl.textContent = data.message || (resp.ok ? 'Done.' : 'Request refused.');
        alertEl.className = 'action-alert is-visible ' + (resp.ok && data.ok !== false ? 'is-ok' : 'is-error');
      }
      if (resp.ok && data.ok !== false) {
        renderWorkspace(data);
        if (form.getAttribute('toolname') === 'admitTask' && reqInput) {
          reqInput.value = genReqId();
        }
      }
      return data;
    } catch (err) {
      if (alertEl) {
        alertEl.textContent = 'Request failed: ' + err.message;
        alertEl.className = 'action-alert is-visible is-error';
      }
      return { ok: false, error: err.message };
    }
  }

  window.__kipinaTools = {};
  document.querySelectorAll('form[toolname]').forEach(function (form) {
    var toolName = form.getAttribute('toolname');
    var props = {};
    var req = [];
    form.querySelectorAll('input[name], textarea[name], select[name]').forEach(function (inp) {
      var n = inp.getAttribute('name');
      props[n] = { type: 'string', description: inp.getAttribute('aria-label') || n };
      if (inp.hasAttribute('required')) req.push(n);
    });
    var schema = { type: 'object', properties: props };
    if (req.length) schema.required = req;
    var execFn = function (args) { return invokeFormAction(form, args); };
    window.__kipinaTools[toolName] = { name: toolName, inputSchema: schema, execute: execFn };

    form.addEventListener('submit', function (e) {
      e.preventDefault();
      invokeFormAction(form, null);
    });

    if (navigator.modelContext && typeof navigator.modelContext.registerTool === 'function') {
      try {
        navigator.modelContext.registerTool({
          name: toolName,
          description: form.getAttribute('data-intent') || toolName,
          inputSchema: schema,
          execute: execFn
        });
      } catch (_e) {}
    }
  });

  // Initial client-side interactive bindings on SSR hydrated lists
  var initConvsEl = document.getElementById('kipina-initial-conversations');
  var initConvs = [];
  if (initConvsEl) {
    try { initConvs = JSON.parse(initConvsEl.textContent || '[]'); } catch (_e) {}
  }
  document.querySelectorAll('.conv-item').forEach(function (btn) {
    btn.addEventListener('click', function () {
      var cid = btn.getAttribute('data-conv-id');
      bindConversationId(cid);
      var match = initConvs.find(function (x) { return x.id === cid; });
      if (match) renderTranscript(match.turns || []);
    });
  });
  document.querySelectorAll('.note-card').forEach(function (card) {
    card.addEventListener('click', function () {
      bindNoteId(card.getAttribute('data-note-id'));
    });
  });

  // Non-toolname voice controls (barge-in keeping :listening open, mute toggle)
  var bargeBtn = document.getElementById('btn-barge-in');
  if (bargeBtn) {
    bargeBtn.addEventListener('click', async function () {
      var vsInp = document.querySelector('form[toolname=\"submitSpokenTurn\"] input[name=\"voiceSessionId\"]');
      var vsid = vsInp ? vsInp.value.trim() : '';
      var headers = { 'Accept': 'application/json', 'Content-Type': 'application/json' };
      var savedTok = sessionStorage.getItem('kipina-bearer-token');
      if (savedTok) headers['Authorization'] = 'Bearer ' + savedTok;
      var resp = await fetch('/api/voice/' + encodeURIComponent(vsid || '_missing') + '/interrupt', { method: 'POST', headers: headers, body: '{}' });
      var data = await resp.json();
      var st = document.getElementById('voice-stage-status');
      if (st) st.textContent = data.message || '';
      if (resp.ok && data.ok) bindVoiceSessionId(data.voiceSessionId, data.state || 'listening');
    });
  }
  var muteBtn = document.getElementById('btn-voice-mute');
  if (muteBtn) {
    muteBtn.addEventListener('click', async function () {
      var vsInp = document.querySelector('form[toolname=\"submitSpokenTurn\"] input[name=\"voiceSessionId\"]');
      var vsid = vsInp ? vsInp.value.trim() : '';
      var headers = { 'Accept': 'application/json', 'Content-Type': 'application/json' };
      var savedTok = sessionStorage.getItem('kipina-bearer-token');
      if (savedTok) headers['Authorization'] = 'Bearer ' + savedTok;
      var resp = await fetch('/api/voice/' + encodeURIComponent(vsid || '_missing') + '/mute', { method: 'POST', headers: headers, body: '{}' });
      var data = await resp.json();
      if (resp.ok && data.ok) muteBtn.textContent = data.muted ? 'Unmute' : 'Mute';
    });
  }
})();
")

(defn- page-shell [{:keys [title heading current-path owner-id authenticated? body]}]
  (str "<!DOCTYPE html>\n"
       (h/html
         [:html {:lang "en"}
          [:head
           [:meta {:charset "utf-8"}]
           [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
           [:title title]
           [:style (h/raw (str (tokens/css-variables) "\n" base-css))]]
          [:body
           [:header.pi-header
            [:div.pi-brand
             [:div.pi-mark {:aria-hidden "true"} "K"]
             [:div.pi-title-wrap
              [:h1 heading]
              [:div.pi-subtitle "Audio stays on your private host · Audience of One"]]]
            [:nav.pi-nav {:aria-label "Primary"}
             [:a {:href "/" :aria-current (when (= current-path "/") "page")} "Workspace"]
             [:a {:href "/voice" :aria-current (when (= current-path "/voice") "page")} "Voice"]
             [:a {:href "/canvas" :aria-current (when (= current-path "/canvas") "page")} "Canvas"]
             [:a {:href "/knowledge" :aria-current (when (= current-path "/knowledge") "page")} "Knowledge"]
             [:a {:href "/briefing" :aria-current (when (= current-path "/briefing") "page")} "Briefing"]]
            [:div.pi-meta
             [:span.owner-badge
              [:span {:class (str "status-dot" (when-not authenticated? " unauth"))}]
              (if authenticated? owner-id "Unauthenticated")]
             [:button#theme-toggle.btn-outline.btn-sm {:type "button" :aria-pressed "false"} "Light"]]]
           [:main.container
            (when-not authenticated?
              [:div.card {:style "margin-bottom: var(--space-4); border-color: var(--color-warning);"}
               [:div {:role "alert"} "Sign in as the workspace owner to view this workspace."]])
            body]
           [:script (h/raw client-js)]]])))

(defn- field [{:keys [id name label value placeholder required? type]}]
  [:div.form-field
   [:label {:for id} label]
   [:input (cond-> {:id id
                    :name name
                    :type (or type "text")
                    :value (or value "")
                    :placeholder (or placeholder "")}
             required? (assoc :required "required"))]])

(defn- action-card [{:keys [action toolname intent method path submit-label submit-class fields initial-alert]}]
  [:section.card.action-card {:data-action action}
   [:h3 action]
   [:form {:toolname toolname
           :data-action action
           :data-intent intent
           :data-method method
           :data-path path
           :method (if (= method "GET") "GET" "POST")
           :action path
           :novalidate "novalidate"}
    (for [f fields] (field f))
    [:button {:type "submit" :class (or submit-class "")} submit-label]]
   [:div.action-alert {:role "alert"
                       :class (when initial-alert "is-visible is-error")}
    (or initial-alert "")]])

(defn render-workspace-page [{:keys [authenticated? owner-id conversations tasks]}]
  (let [active-conv (first conversations)
        active-cid (or (:id active-conv) "")]
    (page-shell
      {:title "Kipinä — Workspace"
       :heading "Kipinä"
       :current-path "/"
       :owner-id owner-id
       :authenticated? authenticated?
       :body
       [:div.workspace-grid
        ;; Left pane: Conversations + StartConversation + ReadWorkspace
        [:div.pane.pane-conversations
         [:section.card
          [:div {:style "display:flex;justify-content:space-between;align-items:center;gap:var(--space-2);margin-bottom:var(--space-2);"}
           [:h2 {:style "margin:0;"} "Conversations"]
           [:a.muted {:href "/voice"} "Voice"]]
          [:div#conv-list.conv-list
           (if (seq conversations)
             (for [c conversations]
               [:button.conv-item {:type "button"
                                   :data-conv-id (:id c)
                                   :class (when (= (:id c) active-cid) "is-active")}
                [:div [:strong (:title c)]]
                [:div.muted (str (:id c) " · " (:turnCount c) " turns")]])
             [:div.muted (if authenticated? "No conversations yet." "Private conversations hidden until signed in.")])]]
         (action-card
           {:action "StartConversation"
            :toolname "startConversation"
            :intent "Start a fresh persistent conversation without losing previous history"
            :method "POST"
            :path "/api/conversations"
            :submit-label "New conversation"
            :fields [{:id "start-conv-title" :name "title" :label "Conversation title" :placeholder "Release prep"}]})
         (action-card
           {:action "ReadWorkspace"
            :toolname "readWorkspace"
            :intent "Read the authenticated owner's conversations and accepted tasks"
            :method "GET"
            :path "/api/workspace"
            :submit-label "Refresh"
            :submit-class "btn-outline"
            :fields []})]

        ;; Center pane: Active Transcript + SubmitTurn
        [:div.pane.pane-transcript
         [:section.card
          [:h2 "Active Transcript"]
          [:div#transcript-box.transcript-box
           (if (and active-conv (seq (:turns active-conv)))
             (for [t (:turns active-conv)]
               [:div.bubble {:class (if (= "owner" (:author t)) "owner" "assistant")}
                [:div.bubble-meta
                 [:strong (:author t)]
                 [:span.pill {:class (:modality t)} (str/upper-case (or (:modality t) "text"))]]
                [:div (:message t)]])
             [:div.muted "No turns yet. Start speaking or send a message."])]]
         (action-card
           {:action "SubmitTurn"
            :toolname "submitTurn"
            :intent "Append one owner turn to the active conversation and receive a bounded reply"
            :method "POST"
            :path "/api/conversations/{conversationId}/turns"
            :submit-label "Send"
            :fields [{:id "turn-conv-id" :name "conversationId" :label "Conversation" :value active-cid :required? true}
                     {:id "turn-message" :name "message" :label "Message" :placeholder "Summarize today's open tasks" :required? true}]})]

        ;; Right pane: Tasks + AdmitTask + Links
        [:div.pane.pane-tasks
         [:section.card
          [:div {:style "display:flex;justify-content:space-between;align-items:center;gap:var(--space-2);margin-bottom:var(--space-2);"}
           [:h2 {:style "margin:0;"} "Tasks"]
           [:div {:style "display:flex;gap:var(--space-2);"}
            [:a.muted {:href "/knowledge"} "Knowledge"]
            [:a.muted {:href "/briefing"} "Briefing"]]]
          [:div#task-list.task-list
           (if (seq tasks)
             (for [t tasks]
               [:div.card {:style "padding: var(--space-3);"}
                [:div {:style "display:flex;justify-content:space-between;gap:var(--space-2);align-items:center;"}
                 [:strong (:instruction t)]
                 [:span.pill (str/upper-case (or (:status t) "accepted"))]]
                [:div.muted (str (:id t) " · ws=" (:workspace t) " · req=" (:requestId t))]])
             [:div.muted (if authenticated? "No admitted tasks yet." "Tasks hidden until signed in.")])]]
         (action-card
           {:action "AdmitTask"
            :toolname "admitTask"
            :intent "Submit one bounded task with a stable request identity for idempotent admission"
            :method "POST"
            :path "/api/tasks"
            :submit-label "Admit task"
            :fields [{:id "task-req-id" :name "requestId" :label "Request ID" :placeholder "req-1" :required? true}
                     {:id "task-workspace" :name "workspace" :label "Workspace" :value "main" :required? true}
                     {:id "task-instruction" :name "instruction" :label "Instruction" :placeholder "Check release notes" :required? true}]})
         (when authenticated?
           [:script#kipina-initial-conversations {:type "application/json"}
            (h/raw (str/replace (json/generate-string (or conversations [])) "</" "<\\/"))])]]})))

(defn render-voice-page [{:keys [authenticated? owner-id conversations voice-sessions]}]
  (let [active-conv (first conversations)
        active-cid (or (:id active-conv) "")
        active-vs (first (filter #(= "listening" (:state %)) voice-sessions))
        active-vsid (or (:id active-vs) "")
        phase (or (:state active-vs) "ready")]
    (page-shell
      {:title "Kipinä Voice"
       :heading "Kipinä Voice"
       :current-path "/voice"
       :owner-id owner-id
       :authenticated? authenticated?
       :body
       [:div.two-col-grid
        [:div.pane
         [:section.card
          [:div.voice-orb-wrap
           [:div#voice-orb.voice-orb {:class phase} (str/upper-case phase)]
           [:div
            [:h2 {:style "margin:0;"} "Live Voice Stage"]
            [:div#voice-stage-status.muted "Explicit start required — microphone never activates on page open."]]]
          [:div {:style "display:flex;gap:var(--space-2);flex-wrap:wrap;margin-top:var(--space-3);"}
           [:button#btn-barge-in.btn-outline.btn-sm {:type "button"} "Barge-in (keep listening)"]
           [:button#btn-voice-mute.btn-outline.btn-sm {:type "button"} "Mute"]
           [:a.muted {:href "/diagnostics" :style "align-self:center;"} "Audio Diagnostics"]]]
         [:section.card
          [:h2 "Live Response · Interactive Canvas"]
          [:div#live-canvas-box.canvas-box
           [:pre {:style "margin:0;"} "Voice -> Kipinä -> Waiting for explicit voice session"]]]
         [:section.card
          [:h2 "Active Conversation Transcript"]
          [:div#transcript-box.transcript-box
           (if (and active-conv (seq (:turns active-conv)))
             (for [t (:turns active-conv)]
               [:div.bubble {:class (if (= "owner" (:author t)) "owner" "assistant")}
                [:div.bubble-meta
                 [:strong (:author t)]
                 [:span.pill {:class (:modality t)} (str/upper-case (or (:modality t) "text"))]]
                [:div (:message t)]])
             [:div.muted "No turns recorded yet."])]]]
        [:div.pane
         (action-card
           {:action "StartVoiceSession"
            :toolname "startVoiceSession"
            :intent "Explicitly open a voice listening session bound to one owned conversation"
            :method "POST"
            :path "/api/conversations/{conversationId}/voice"
            :submit-label "Start voice"
            :fields [{:id "voice-conv-id" :name "conversationId" :label "Conversation" :value active-cid :required? true}]})
         (action-card
           {:action "SubmitSpokenTurn"
            :toolname "submitSpokenTurn"
            :intent "Record a spoken transcript turn into the active voice session's conversation"
            :method "POST"
            :path "/api/voice/{voiceSessionId}/turns"
            :submit-label "Send spoken turn"
            :fields [{:id "voice-turn-session-id" :name "voiceSessionId" :label "Voice session" :value active-vsid :required? true}
                     {:id "voice-transcript" :name "transcript" :label "Spoken transcript" :placeholder "Check open release tasks" :required? true}]})
         (action-card
           {:action "StopVoiceSession"
            :toolname "stopVoiceSession"
            :intent "Explicitly stop or barge-in on an active voice session"
            :method "POST"
            :path "/api/voice/{voiceSessionId}/stop"
            :submit-label "Stop voice"
            :submit-class "btn-danger"
            :fields [{:id "voice-stop-session-id" :name "voiceSessionId" :label "Voice session" :value active-vsid :required? true}
                     {:id "voice-stop-reason" :name "reason" :label "Stop reason" :placeholder "owner-stop"}]})]]})))

(defn render-knowledge-page [{:keys [authenticated? owner-id notes topics]}]
  (let [selected (first notes)
        sel-id (or (:id selected) "")]
    (page-shell
      {:title "Journal & knowledge — Kipinä"
       :heading "Journal & knowledge"
       :current-path "/knowledge"
       :owner-id owner-id
       :authenticated? authenticated?
       :body
       [:div.knowledge-grid
        ;; Left: Topic Rail + SearchKnowledge
        [:div.pane
         (action-card
           {:action "SearchKnowledge"
            :toolname "searchKnowledge"
            :intent "Search and filter the authenticated owner's personal knowledge notes by keyword, topic, or status"
            :method "GET"
            :path "/api/knowledge"
            :submit-label "Search"
            :fields [{:id "kn-q" :name "q" :label "Search notes" :placeholder "Search notes, sources, topics..."}
                     {:id "kn-topic" :name "topic" :label "Topic" :placeholder "User experience"}
                     {:id "kn-status" :name "status" :label "Status" :placeholder "confirmed"}]})
         [:section.card
          [:h2 "Topics"]
          [:div.topic-list
           (if (seq topics)
             (for [tp topics]
               [:div {:style "display:flex;justify-content:space-between;"}
                [:span (str "# " (:topic tp))]
                [:span.pill (:count tp)]])
             [:div.muted "No topics indexed yet."])]]]

        ;; Center: Knowledge Map + Note List + CaptureNote
        [:div.pane
         [:section.card
          [:h2 "Knowledge map"]
          [:div.dot-grid-map
           (if (seq notes)
             (for [n (take 8 notes)]
               [:div.map-node {:data-note-id (:id n)}
                [:span.pill {:class (:status n)} (str/upper-case (:status n))]
                " " (:title n)])
             [:div.muted "Confirmed and proposed nodes will appear here."])]]
         [:section.card
          [:h2 "Notes & Journal Review"]
          [:div#note-list.note-list
           (if (seq notes)
             (for [n notes]
               [:div.card.note-card {:data-note-id (:id n) :style "padding:var(--space-3); cursor:pointer;"}
                [:div {:style "display:flex;justify-content:space-between;gap:var(--space-2);align-items:center;"}
                 [:strong (:title n)]
                 [:span.pill {:class (:status n)} (str/upper-case (:status n))]]
                [:div.muted (str (:id n) (when (:conversationId n) (str " · src=" (:conversationId n))))]
                [:p {:style "margin:var(--space-2) 0;"} (:summary n)]
                (when (seq (:topics n))
                  [:div {:style "display:flex;gap:4px;flex-wrap:wrap;"}
                   (for [tp (:topics n)] [:span.pill (str "#" tp)])])
                (when (:supersedesNoteId n)
                  [:div.muted (str "Supersedes: " (:supersedesNoteId n))])
                (when (:supersededBy n)
                  [:div.muted (str "Superseded by: " (:supersededBy n) " (valid_to " (:validTo n) ")")])
                (for [a (:attributions n)]
                  [:div.attr-card
                   (if (:avatarUrl a)
                     [:img.avatar {:src (:avatarUrl a) :alt (:person a)}]
                     [:div.avatar (str/upper-case (subs (:person a) 0 (min 2 (count (:person a)))))])
                   [:div
                    [:div [:strong (:person a)]]
                    [:div.muted [:a {:href (:url a) :target "_blank" :rel "noopener noreferrer"} (:source a)]]]])])
             [:div.muted (if authenticated? "No knowledge notes captured yet." "Knowledge notes hidden until signed in.")])]]
         (action-card
           {:action "CaptureNote"
            :toolname "captureNote"
            :intent "Distill a completed turn or insight into a proposed knowledge note with topic tags and source provenance"
            :method "POST"
            :path "/api/knowledge"
            :submit-label "Capture note"
            :fields [{:id "cap-title" :name "title" :label "Note title" :placeholder "Selecting a topic keeps journal and map in sync" :required? true}
                     {:id "cap-summary" :name "summary" :label "Summary" :placeholder "Clicking a topic filters the journal list." :required? true}
                     {:id "cap-topics" :name "topics" :label "Topics" :placeholder "User experience, Knowledge review"}
                     {:id "cap-conv" :name "conversationId" :label "Source conversation"}]})]

        ;; Right: Review (Approve / Reject) + SupersedeNote + AttributeNoteSource
        [:div.pane.knowledge-detail-col
         (action-card
           {:action "ApproveNote"
            :toolname "approveNote"
            :intent "Explicitly confirm a proposed knowledge note as an owner-verified fact"
            :method "POST"
            :path "/api/knowledge/{noteId}/approve"
            :submit-label "Approve"
            :fields [{:id "app-note-id" :name "noteId" :label "Note" :value sel-id :required? true}]})
         (action-card
           {:action "RejectNote"
            :toolname "rejectNote"
            :intent "Explicitly reject a proposed knowledge note"
            :method "POST"
            :path "/api/knowledge/{noteId}/reject"
            :submit-label "Reject"
            :submit-class "btn-danger"
            :fields [{:id "rej-note-id" :name "noteId" :label "Note" :value sel-id :required? true}]})
         (action-card
           {:action "SupersedeNote"
            :toolname "supersedeNote"
            :intent "Supersede an earlier confirmed knowledge note with newer understanding while preserving bi-temporal history"
            :method "POST"
            :path "/api/knowledge/{noteId}/supersede"
            :submit-label "Supersede note"
            :fields [{:id "sup-note-id" :name "noteId" :label "Prior note" :value sel-id :required? true}
                     {:id "sup-title" :name "title" :label "Replacement title" :placeholder "Barge-in keeps voice listening" :required? true}
                     {:id "sup-summary" :name "summary" :label "Replacement summary" :placeholder "Interrupt active speech without closing the voice session." :required? true}]})
         (action-card
           {:action "AttributeNoteSource"
            :toolname "attributeNoteSource"
            :intent "Credit a person (with optional portrait) and external talk or source link on an owned knowledge note"
            :method "POST"
            :path "/api/knowledge/{noteId}/attributions"
            :submit-label "Credit source"
            :fields [{:id "attr-note-id" :name "noteId" :label "Note" :value sel-id :required? true}
                     {:id "attr-person" :name "person" :label "Person" :placeholder "Chad Fowler" :required? true}
                     {:id "attr-avatar" :name "avatarUrl" :label "Portrait URL" :placeholder "https://example.com/chad.png"}
                     {:id "attr-source" :name "source" :label "Talk or source title" :placeholder "Ep. #11: Durable Systems, Disposable Code" :required? true}
                     {:id "attr-conf" :name "conference" :label "Conference" :placeholder "GOTO / ClojureConj"}
                     {:id "attr-url" :name "url" :label "Source URL" :placeholder "https://www.youtube.com/watch?v=3SxrSf3W0XQ" :required? true}]})]]})))

(defn render-briefing-page [{:keys [authenticated? owner-id briefing]}]
  (page-shell
    {:title "Catch me up — Kipinä"
     :heading "Catch me up"
     :current-path "/briefing"
     :owner-id owner-id
     :authenticated? authenticated?
     :body
     [:div.two-col-grid
      [:div.pane
       (action-card
         {:action "ReadCatchUpBriefing"
          :toolname "readCatchUpBriefing"
          :intent "Read a private, time-bounded catch-up briefing summarizing recent sessions, tasks, decision changes, and attributed sources"
          :method "GET"
          :path "/api/briefing"
          :submit-label "Catch me up"
          :fields [{:id "br-since" :name "since" :label "Since date" :placeholder "2026-12-01"}]})]
      [:div#briefing-output.pane
       (if (and authenticated? briefing)
         [:section.card
          [:h2 "Recent Briefing"]
          [:p (:summary briefing)]
          [:div.muted (str "Window since: " (:since briefing))]
          [:h3 "Sessions (" (count (:sessions briefing)) ")"]
          [:ul (for [s (:sessions briefing)] [:li (str (:title s) " (" (:turnCount s) " turns)")])]
          [:h3 "Tasks (" (count (:tasks briefing)) ")"]
          [:ul (for [t (:tasks briefing)] [:li (str "[" (:status t) "] " (:instruction t))])]
          [:h3 "Decision Evolutions (" (count (:supersededDecisions briefing)) ")"]
          [:ul (for [d (:supersededDecisions briefing)] [:li (str (:priorTitle d) " -> " (:newTitle d))])]
          [:h3 "Credited Teachers & Sources (" (count (:attributions briefing)) ")"]
          [:ul (for [a (:attributions briefing)]
                 [:li [:strong (:person a)] ": " [:a {:href (:url a) :target "_blank" :rel "noopener noreferrer"} (:source a)]])]]
         [:section.card
          [:h2 "Catch-Me-Up Briefing"]
          [:div.muted "Request a read-only summary across recent sessions, tasks, decision changes, and attributed sources."]])]]}))

(defn render-diagnostics-page [{:keys [authenticated? owner-id filter-mode diagnostics]}]
  (page-shell
    {:title "Audio Diagnostics — Kipinä"
     :heading "Audio Diagnostics"
     :current-path "/diagnostics"
     :owner-id owner-id
     :authenticated? authenticated?
     :body
     [:div.pane
      [:section.card
       [:h2 "Server-side Filter & Retention"]
       [:div.muted (str "Active filter: " (or filter-mode "voxlock") " · Bounded to 5 most recent sessions per owner · Audio stays on your private host")]]
      (if (seq diagnostics)
        (for [d diagnostics]
          [:section.card
           [:div {:style "display:flex;justify-content:space-between;"}
            [:strong (str "Session " (:voiceSessionId d))]
            [:span.pill (:filterMode d)]]
           [:div.muted (str "Duration: " (:durationMs d) "ms · Dropped chunks: " (:droppedChunks d) " · SNR: " (:snrDb d) " dB")]])
        [:section.card
         [:div.muted "No completed voice diagnostics recorded yet."]])]}))

(defn render-canvas-page [{:keys [authenticated? owner-id conversations canvases]}]
  (let [active-conv (or (:id (first conversations)) "")
        active-canvas (first canvases)
        active-cid (or (:id active-canvas) "")
        sandbox-doc (str "<!doctype html><html><head><meta charset='utf-8'><style>"
                         "body{margin:12px;font-family:system-ui,sans-serif;background:#11161d;color:#e6edf3;}"
                         ".tag{display:inline-block;padding:2px 8px;border:1px solid #2ea043;border-radius:999px;font-size:12px;color:#3fb950;}"
                         "pre{white-space:pre-wrap;background:#161b22;border:1px solid #30363d;border-radius:8px;padding:10px;}"
                         "</style></head><body>"
                         "<div id='sandbox-check' class='tag'>SANDBOXED VIEW</div>"
                         "<h3>" (if active-canvas (str (:title active-canvas) " (v" (:version active-canvas) " · " (:modality active-canvas) ")") "No canvas yet") "</h3>"
                         "<pre id='canvas-body'>" (or (:content active-canvas) "Transform a conversation reply into a diagram, slides, editable canvas, or audio transform.") "</pre>"
                         "<script>var iso=false;try{var _=window.parent.document.cookie;}catch(e){iso=true;}document.getElementById('sandbox-check').textContent=iso?'SANDBOX_ISOLATED':'BREACH';</script>"
                         "</body></html>")]
    (page-shell
      {:title "Multimodal canvas — Kipinä"
       :heading "Multimodal canvas"
       :current-path "/canvas"
       :owner-id owner-id
       :authenticated? authenticated?
       :body
       [:div.two-col-grid
        [:div.pane
         [:section.card
          [:h2 "Sandboxed Multimodal Stage"]
          [:div.muted "Runs inside an isolated iframe (sandbox=\"allow-scripts\", no allow-same-origin). State changes only through authenticated owner commands."]
          [:iframe#canvas-sandbox {:sandbox "allow-scripts"
                                   :title "Isolated Multimodal Canvas"
                                   :srcdoc sandbox-doc
                                   :style "width:100%;height:220px;margin-top:var(--space-3);border:1px solid var(--color-border);border-radius:var(--radius);background:var(--color-canvas);"}]]
         [:section.card
          [:h2 "Canvas History (" (count canvases) ")"]
          (if (seq canvases)
            [:div {:style "display:flex;flex-direction:column;gap:var(--space-2);"}
             (for [c canvases]
               [:div {:style "padding:var(--space-2);border:1px solid var(--color-border);border-radius:var(--radius);"}
                [:div {:style "display:flex;justify-content:space-between;gap:var(--space-2);"}
                 [:strong (:title c)]
                 [:span.pill (str (:modality c) " · v" (:version c))]]
                [:div.muted (str (:id c) " · " (count (:versions c)) " version(s)")]])]
            [:div.muted "No canvases created yet."])]]
        [:div.pane
         (action-card
           {:heading "TransformReply"
            :toolname "transformReply"
            :method "POST"
            :path "/api/canvas"
            :submit-label "Transform reply"
            :fields [{:id "cv-conv" :name "conversationId" :label "Source conversation" :required true :value active-conv :placeholder "conv-..."}
                     {:id "cv-mod" :name "modality" :label "Modality" :required true :value "diagram" :placeholder "diagram | slides | canvas | audio_transform"}
                     {:id "cv-title" :name "title" :label "Canvas title" :required true :placeholder "Discovery to C4 flow"}
                     {:id "cv-content" :name "content" :label "Initial content" :required true :type :textarea :placeholder "Event Storming -> Event Modeling -> C4"}]})
         (action-card
           {:heading "SaveCanvasEdit"
            :toolname "saveCanvasEdit"
            :method "POST"
            :path "/api/canvas/{canvasId}/edits"
            :submit-label "Save canvas edit"
            :fields [{:id "ce-id" :name "canvasId" :label "Canvas ID" :required true :value active-cid}
                     {:id "ce-content" :name "content" :label "Updated content" :required true :type :textarea}
                     {:id "ce-sum" :name "summary" :label "Edit note" :placeholder "Clarified bounded context boundary"}]})
         (action-card
           {:heading "ReadCanvas"
            :toolname "readCanvas"
            :method "GET"
            :path "/api/canvas"
            :submit-label "Load canvas"
            :fields [{:id "cr-id" :name "canvasId" :label "Canvas ID" :value active-cid}]})
         (action-card
           {:heading "PromoteCanvasInsight"
            :toolname "promoteCanvasInsight"
            :method "POST"
            :path "/api/canvas/{canvasId}/promote"
            :submit-label "Capture insight"
            :fields [{:id "cp-id" :name "canvasId" :label "Canvas ID" :required true :value active-cid}
                     {:id "cp-title" :name "title" :label "Insight title" :required true}
                     {:id "cp-sum" :name "summary" :label "Insight summary" :required true :type :textarea}]})]]})))

