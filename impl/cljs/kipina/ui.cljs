(ns kipina.ui
  (:require ["node:fs" :refer [readFileSync]]
            ["node:path" :refer [join dirname]]
            ["node:url" :refer [fileURLToPath]]))

(defonce cached-tokens* (atom nil))

(defn load-tokens []
  (if @cached-tokens*
    @cached-tokens*
    (let [here (dirname (fileURLToPath js/import.meta.url))
          candidates [(join here "../../resources/tokens.json")
                      (join here "../../../docs/plan/tokens.json")]]
      (loop [paths candidates]
        (if (zero? (.-length paths))
          (throw (js/Error. "Unable to locate tokens.json"))
          (let [p (aget paths 0)]
            (try
              (let [parsed (js/JSON.parse (readFileSync p "utf8"))]
                (reset! cached-tokens* parsed)
                parsed)
              (catch :default _e
                (recur (.slice paths 1))))))))))

(defn tok-color [tokens k]
  (let [entry (aget (aget tokens "color") k)]
    (.-hex (aget entry "$value"))))

(defn tok-dim [tokens k]
  (let [v (aget (aget tokens k) "$value")]
    (str (.-value v) (.-unit v))))

(defn tok-dur [tokens k]
  (let [v (aget (aget tokens k) "$value")]
    (str (.-value v) (.-unit v))))

(defn esc-html [raw]
  (-> (str (or raw ""))
      (.replace (js/RegExp. "&" "g") "&amp;")
      (.replace (js/RegExp. "<" "g") "&lt;")
      (.replace (js/RegExp. ">" "g") "&gt;")
      (.replace (js/RegExp. "\"" "g") "&quot;")
      (.replace (js/RegExp. "'" "g") "&#39;")))

(defn safe-json-script [obj]
  (-> (js/JSON.stringify obj)
      (.replace (js/RegExp. "<" "g") "\\u003c")
      (.replace (js/RegExp. ">" "g") "\\u003e")
      (.replace (js/RegExp. "&" "g") "\\u0026")))

(defn build-css [tokens]
  (let [ff (.join (.map (aget (aget tokens "font-family") "$value")
                        (fn [f] (if (.includes f " ") (str "'" f "'") f)))
                  ", ")
        dark-keys ["canvas" "surface" "surface-raised" "border" "border-strong"
                   "text" "text-muted" "accent" "accent-strong" "accent-text"
                   "focus" "info" "warning" "danger"]
        dark-vars (.join (.map dark-keys (fn [k] (str "  --color-" k ": " (tok-color tokens k) ";"))) "\n")
        light-vars (.join (.map dark-keys (fn [k] (str "  --color-" k ": " (tok-color tokens (str "light-" k)) ";"))) "\n")]
    (str
":root {
" dark-vars "
  --font-family: " ff ";
  --font-body: " (tok-dim tokens "font-body") ";
  --font-small: " (tok-dim tokens "font-small") ";
  --size-header: " (tok-dim tokens "size-header") ";
  --size-touch: " (tok-dim tokens "size-touch") ";
  --size-content: " (tok-dim tokens "size-content") ";
  --size-focus: " (tok-dim tokens "size-focus") ";
  --size-icon: " (tok-dim tokens "size-icon") ";
  --radius: " (tok-dim tokens "radius") ";
  --radius-sm: " (tok-dim tokens "radius-sm") ";
  --radius-lg: " (tok-dim tokens "radius-lg") ";
  --radius-pill: " (tok-dim tokens "radius-pill") ";
  --space-1: " (tok-dim tokens "space-1") ";
  --space-2: " (tok-dim tokens "space-2") ";
  --space-3: " (tok-dim tokens "space-3") ";
  --space-4: " (tok-dim tokens "space-4") ";
  --space-5: " (tok-dim tokens "space-5") ";
  --space-6: " (tok-dim tokens "space-6") ";
  --space-8: " (tok-dim tokens "space-8") ";
  --space-10: " (tok-dim tokens "space-10") ";
  --motion-fast: " (tok-dur tokens "motion-fast") ";
  --motion-standard: " (tok-dur tokens "motion-standard") ";
}
[data-theme='light'] {
" light-vars "
}
*, *::before, *::after { box-sizing: border-box; }
html, body {
  margin: 0;
  padding: 0;
  max-width: 100%;
  overflow-x: hidden;
  background: var(--color-canvas);
  color: var(--color-text);
  font-family: var(--font-family);
  font-size: var(--font-body);
  line-height: 1.5;
}
a { color: var(--color-info); text-decoration: none; }
a:hover { text-decoration: underline; }
:focus-visible {
  outline: var(--size-focus) solid var(--color-focus);
  outline-offset: 2px;
}
.pi-header {
  position: sticky;
  top: 0;
  z-index: 30;
  min-height: var(--size-header);
  background: var(--color-surface);
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-2) var(--space-4);
}
.brand-link {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--color-text);
  font-weight: 700;
  white-space: nowrap;
  flex-shrink: 0;
}
.brand-mark {
  width: 28px;
  height: 28px;
  border-radius: var(--radius-sm);
  background: var(--color-accent);
  color: var(--color-accent-text);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.nav-pills {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-1);
}
.nav-pill {
  display: inline-flex;
  align-items: center;
  min-height: 36px;
  padding: 0 var(--space-3);
  border-radius: var(--radius-pill);
  border: 1px solid var(--color-border);
  background: var(--color-surface-raised);
  color: var(--color-text);
  font-size: var(--font-small);
  font-weight: 600;
  white-space: nowrap;
  transition: border-color var(--motion-fast) ease;
}
.nav-pill[aria-current='page'] {
  border-color: var(--color-accent);
  background: var(--color-accent);
  color: var(--color-accent-text);
}
.header-right {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-shrink: 0;
}
.owner-badge {
  padding: var(--space-1) var(--space-3);
  border-radius: var(--radius-pill);
  border: 1px solid var(--color-border-strong);
  background: var(--color-surface-raised);
  color: var(--color-text-muted);
  font-size: var(--font-small);
  white-space: nowrap;
}
.theme-toggle {
  min-height: 36px;
  padding: 0 var(--space-3);
  border-radius: var(--radius-pill);
  border: 1px solid var(--color-border-strong);
  background: var(--color-surface-raised);
  color: var(--color-text);
  font-family: inherit;
  font-size: var(--font-small);
  cursor: pointer;
}
.page-shell {
  max-width: var(--size-content);
  margin: 0 auto;
  padding: var(--space-4);
}
.page-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}
h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
}
h2, h3 {
  margin: 0 0 var(--space-2) 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text);
}
.subtitle {
  color: var(--color-text-muted);
  font-size: var(--font-small);
}
.workspace-grid {
  display: grid;
  grid-template-columns: minmax(250px, 1fr) minmax(360px, 1.7fr) minmax(270px, 1.1fr);
  gap: var(--space-4);
  align-items: start;
}
.pane, .card {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  padding: var(--space-4);
  min-width: 0;
}
.action-card {
  background: var(--color-surface-raised);
  border: 1px solid var(--color-border);
  border-radius: var(--radius);
  padding: var(--space-3);
  margin-bottom: var(--space-3);
}
.stack { display: flex; flex-direction: column; gap: var(--space-3); }
.row { display: flex; flex-wrap: wrap; gap: var(--space-2); align-items: center; }
.field {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  margin-bottom: var(--space-2);
}
.field label {
  font-size: var(--font-small);
  font-weight: 600;
  color: var(--color-text);
}
.field input[type='text'] {
  width: 100%;
  min-height: var(--size-touch);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border-strong);
  background: var(--color-canvas);
  color: var(--color-text);
  font-family: inherit;
  font-size: var(--font-body);
}
.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: var(--size-touch);
  padding: 0 var(--space-4);
  border-radius: var(--radius-sm);
  border: 1px solid transparent;
  font-family: inherit;
  font-size: var(--font-body);
  font-weight: 700;
  cursor: pointer;
  transition: background var(--motion-fast) ease, border-color var(--motion-fast) ease;
}
.btn-primary {
  background: var(--color-accent);
  color: var(--color-accent-text);
  border-color: var(--color-accent-strong);
}
.btn-primary:hover { background: var(--color-accent-strong); }
.btn-outline {
  background: transparent;
  color: var(--color-text);
  border-color: var(--color-border-strong);
}
.btn-outline:hover { border-color: var(--color-accent); }
.btn-danger {
  background: var(--color-danger);
  color: var(--color-accent-text);
  border-color: var(--color-danger);
}
.action-alert {
  margin-top: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-info);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: var(--font-small);
  word-break: break-word;
}
.action-alert:empty { display: none; }
.action-alert[data-tone='ok'] { border-color: var(--color-accent); color: var(--color-accent); }
.action-alert[data-tone='error'] { border-color: var(--color-danger); color: var(--color-danger); }
.conv-list, .task-list, .note-list, .canvas-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
.conv-item {
  width: 100%;
  text-align: left;
  padding: var(--space-3);
  border-radius: var(--radius);
  border: 1px solid var(--color-border);
  background: var(--color-surface-raised);
  color: var(--color-text);
  font-family: inherit;
  font-size: var(--font-body);
  cursor: pointer;
}
.conv-item.active {
  border-color: var(--color-accent);
  border-width: 2px;
}
.transcript-box {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  max-height: 440px;
  overflow-y: auto;
  margin-bottom: var(--space-3);
}
.turn-bubble {
  padding: var(--space-3);
  border-radius: var(--radius);
  border: 1px solid var(--color-border);
  background: var(--color-surface-raised);
  max-width: 92%;
}
.turn-bubble.owner {
  align-self: flex-end;
  border-color: var(--color-border-strong);
}
.turn-bubble.assistant {
  align-self: flex-start;
  border-color: var(--color-info);
}
.turn-meta {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-1);
  font-size: var(--font-small);
  color: var(--color-text-muted);
}
.pill {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  border: 1px solid var(--color-border-strong);
  font-size: 11px;
  font-weight: 700;
  text-transform: uppercase;
}
.pill-text { border-color: var(--color-info); color: var(--color-info); }
.pill-voice { border-color: var(--color-accent); color: var(--color-accent); }
.pill-proposed { border-color: var(--color-warning); color: var(--color-warning); }
.pill-confirmed { border-color: var(--color-accent); color: var(--color-accent); }
.pill-rejected { border-color: var(--color-danger); color: var(--color-danger); }
.pill-superseded { border-color: var(--color-text-muted); color: var(--color-text-muted); }
.two-col {
  display: grid;
  grid-template-columns: minmax(300px, 1fr) minmax(360px, 1.3fr);
  gap: var(--space-4);
  align-items: start;
}
.voice-orb-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-4);
  background: var(--color-surface-raised);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  margin-bottom: var(--space-3);
}
.voice-orb {
  width: 92px;
  height: 92px;
  border-radius: var(--radius-pill);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-small);
  font-weight: 700;
  letter-spacing: 0.06em;
  border: 2px solid var(--color-border-strong);
  background: var(--color-surface);
  color: var(--color-text);
  transition: box-shadow var(--motion-standard) ease, border-color var(--motion-standard) ease;
}
.voice-orb[data-phase='LISTENING'] {
  border-color: var(--color-accent);
  color: var(--color-accent);
  box-shadow: 0 0 0 6px var(--color-surface-raised), 0 0 24px var(--color-accent);
}
.voice-orb[data-phase='STOPPED'] {
  border-color: var(--color-danger);
  color: var(--color-danger);
}
.note-card {
  width: 100%;
  text-align: left;
  padding: var(--space-3);
  border-radius: var(--radius);
  border: 1px solid var(--color-border);
  background: var(--color-surface-raised);
  color: var(--color-text);
  cursor: pointer;
}
.note-card[data-status='proposed'] {
  border-style: dashed;
  border-color: var(--color-warning);
}
.note-card[data-status='confirmed'] {
  border-color: var(--color-accent);
}
.note-card[data-status='rejected'] {
  border-color: var(--color-danger);
}
.note-card.selected {
  outline: 2px solid var(--color-focus);
}
.attr-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-top: var(--space-2);
  padding: var(--space-2);
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border);
  background: var(--color-canvas);
}
.attr-avatar {
  width: 32px;
  height: 32px;
  border-radius: var(--radius-pill);
  object-fit: cover;
  border: 1px solid var(--color-border-strong);
  flex-shrink: 0;
}
.attr-initials {
  width: 32px;
  height: 32px;
  border-radius: var(--radius-pill);
  background: var(--color-surface-raised);
  border: 1px solid var(--color-accent);
  color: var(--color-accent);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-small);
  font-weight: 700;
  flex-shrink: 0;
}
.sandbox-frame {
  width: 100%;
  min-height: 360px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius);
  background: var(--color-canvas);
}
pre.export-preview {
  margin: var(--space-2) 0 0 0;
  padding: var(--space-3);
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border);
  background: var(--color-canvas);
  color: var(--color-text);
  font-size: var(--font-small);
  overflow-x: auto;
  max-height: 260px;
}
@media (max-width: 1080px) {
  .workspace-grid {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  }
  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 600px) {
  .pi-header {
    height: 56px;
    min-height: 56px;
    max-height: 56px;
    padding: 0 var(--space-2);
    gap: var(--space-2);
    flex-wrap: nowrap;
  }
  .brand-link span:not(.brand-mark) {
    display: none;
  }
  .nav-pills {
    flex-wrap: nowrap;
    overflow-x: auto;
    min-width: 0;
    flex: 1 1 auto;
    scrollbar-width: none;
  }
  .nav-pills::-webkit-scrollbar {
    display: none;
  }
  .nav-pill {
    min-height: 32px;
    padding: 0 var(--space-2);
    font-size: 11px;
  }
  .theme-toggle {
    min-height: 32px;
    padding: 0 var(--space-2);
    font-size: 11px;
    white-space: nowrap;
  }
  .owner-badge { display: none; }
  .workspace-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }
  .pane-transcript {
    order: -1;
  }
  .page-shell {
    padding: var(--space-2);
  }
}
")))

(defn spark-svg []
  "<svg width='18' height='18' viewBox='0 0 24 24' fill='none' aria-hidden='true'><path d='M12 2L14.5 9.5L22 12L14.5 14.5L12 22L9.5 14.5L2 12L9.5 9.5L12 2Z' fill='currentColor'/></svg>")

(defn render-header [active-path owner-id]
  (let [tabs [["/" "Workspace"]
              ["/voice" "Voice"]
              ["/canvas" "Canvas"]
              ["/knowledge" "Knowledge"]
              ["/briefing" "Briefing"]
              ["/diagnostics" "Diagnostics"]]
        links-html (.join (.map tabs (fn [[href label]]
                                       (str "<a class='nav-pill' href='" href "'"
                                            (when (= href active-path) " aria-current='page'")
                                            ">" (esc-html label) "</a>")))
                          "")
        badge-txt (if owner-id (str "owner: " owner-id) "unauthenticated")]
    (str "<header class='pi-header'>"
         "<a class='brand-link' href='/' aria-label='Kipinä Home'>"
         "<span class='brand-mark'>" (spark-svg) "</span>"
         "<span>Kipinä</span>"
         "</a>"
         "<nav class='nav-pills' aria-label='Primary'>" links-html "</nav>"
         "<div class='header-right'>"
         "<span class='owner-badge'>" (esc-html badge-txt) "</span>"
         "<button type='button' id='theme-toggle' class='theme-toggle' aria-label='Toggle theme'>Light mode</button>"
         "</div>"
         "</header>")))

(defn render-input-field [id name label value placeholder required?]
  (str "<div class='field'>"
       "<label for='" (esc-html id) "'>" (esc-html label) "</label>"
       "<input id='" (esc-html id) "' name='" (esc-html name) "' type='text'"
       (when required? " aria-required='true'")
       (when (and value (not= value "")) (str " value='" (esc-html value) "'"))
       (when (and placeholder (not= placeholder "")) (str " placeholder='" (esc-html placeholder) "'"))
       " />"
       "</div>"))

(defn render-action-card [title toolname method action fields-html submit-label btn-class]
  (str "<section class='action-card' data-tool='" (esc-html toolname) "'>"
       (when title (str "<h3>" (esc-html title) "</h3>"))
       "<form toolname='" (esc-html toolname) "' method='" (esc-html method) "' action='" (esc-html action) "' novalidate>"
       fields-html
       "<button type='submit' class='btn " (or btn-class "btn-primary") "'>" (esc-html submit-label) "</button>"
       "</form>"
       "<div role='alert' class='action-alert'></div>"
       "</section>"))

(defn render-turns-html [turns]
  (if (or (nil? turns) (zero? (.-length turns)))
    "<div class='subtitle' id='empty-transcript'>No turns recorded yet. Start a conversation and send a message.</div>"
    (.join (.map turns
                 (fn [t]
                   (let [author (or (.-author t) (:author t))
                         mod (or (.-modality t) (:modality t) "text")
                         msg (or (.-message t) (:message t))
                         pill-cls (if (= mod "voice") "pill-voice" "pill-text")]
                     (str "<div class='turn-bubble " (esc-html author) "'>"
                          "<div class='turn-meta'><span>" (esc-html author) "</span>"
                          "<span class='pill " pill-cls "'>" (esc-html (.toUpperCase mod)) "</span></div>"
                          "<div>" (esc-html msg) "</div>"
                          "</div>"))))
           "")))

(defn render-workspace-body [state]
  (let [convs (or (.-conversations state) #js [])
        tasks (or (.-tasks state) #js [])
        active-conv (aget convs 0)
        active-cid (if active-conv (or (.-conversationId active-conv) (:conversationId active-conv)) "")
        active-turns (if active-conv (or (.-turns active-conv) (:turns active-conv) #js []) #js [])
        default-req-id (str "req-" (.slice (js/String (js/Date.now)) -6))
        conv-list-html (if (zero? (.-length convs))
                         "<div class='subtitle'>No conversations yet.</div>"
                         (.join (.map convs
                                      (fn [c idx]
                                        (let [cid (or (.-conversationId c) (:conversationId c))
                                              ttl (or (.-title c) (:title c))
                                              tcnt (.-length (or (.-turns c) (:turns c) #js []))]
                                          (str "<button type='button' class='conv-item" (when (= idx 0) " active") "' data-conv-id='" (esc-html cid) "'>"
                                               "<div><strong>" (esc-html ttl) "</strong></div>"
                                               "<div class='subtitle'>" (esc-html cid) " · " tcnt " turn(s)</div>"
                                               "</button>"))))
                                ""))
        task-list-html (if (zero? (.-length tasks))
                         "<div class='subtitle'>No tasks admitted yet.</div>"
                         (.join (.map tasks
                                      (fn [t]
                                        (let [tid (or (.-taskId t) (:taskId t))
                                              ws (or (.-workspace t) (:workspace t))
                                              instr (or (.-instruction t) (:instruction t))
                                              st (or (.-status t) (:status t))
                                              rid (or (.-requestId t) (:requestId t))]
                                          (str "<div class='action-card' data-task-id='" (esc-html tid) "'>"
                                               "<div class='row'><strong>" (esc-html tid) "</strong><span class='pill'>" (esc-html st) "</span></div>"
                                               "<div class='subtitle'>ws: " (esc-html ws) " · req: " (esc-html rid) "</div>"
                                               "<div>" (esc-html instr) "</div>"
                                               "</div>"))))
                                ""))]
    (str "<div class='page-title-row'>"
         "<div><h1>Kipinä</h1><div class='subtitle'>Private owner workspace · conversations &amp; durable tasks</div></div>"
         "</div>"
         "<div class='workspace-grid'>"
         "<section class='pane pane-conversations'>"
         "<h2>Conversations</h2>"
         (render-action-card nil "startConversation" "post" "/api/conversations"
                             (render-input-field "start-conv-title" "title" "Conversation title" "" "Release prep" false)
                             "New conversation" "btn-primary")
         (render-action-card nil "readWorkspace" "get" "/api/workspace" "" "Refresh" "btn-outline")
         "<div id='conversations-list' class='conv-list'>" conv-list-html "</div>"
         "</section>"
         "<section class='pane pane-transcript'>"
         "<h2>Active Transcript</h2>"
         "<div id='active-transcript' class='transcript-box'>" (render-turns-html active-turns) "</div>"
         (render-action-card nil "submitTurn" "post" "/api/conversations/{conversationId}/turns"
                             (str (render-input-field "submit-turn-conv" "conversationId" "Conversation" active-cid "conv-..." true)
                                  (render-input-field "submit-turn-msg" "message" "Message" "" "Summarize today's open tasks" true))
                             "Send" "btn-primary")
         "</section>"
         "<section class='pane pane-tasks'>"
         "<h2>Tasks</h2>"
         (render-action-card nil "admitTask" "post" "/api/tasks"
                             (str (render-input-field "admit-req-id" "requestId" "Request ID" default-req-id "req-1" true)
                                  (render-input-field "admit-workspace" "workspace" "Workspace" "main" "main" true)
                                  (render-input-field "admit-instruction" "instruction" "Instruction" "" "Check release notes" true))
                             "Admit task" "btn-primary")
         "<div id='tasks-list' class='task-list'>" task-list-html "</div>"
         "</section>"
         "</div>")))

(defn render-voice-body [state]
  (let [convs (or (.-conversations state) #js [])
        vs-list (or (.-voiceSessions state) #js [])
        active-conv (aget convs 0)
        active-cid (if active-conv (or (.-conversationId active-conv) (:conversationId active-conv)) "")
        active-turns (if active-conv (or (.-turns active-conv) (:turns active-conv) #js []) #js [])
        latest-vs (aget vs-list 0)
        active-vs-id (if latest-vs (or (.-voiceSessionId latest-vs) (:voiceSessionId latest-vs)) "")
        vs-state (if latest-vs (or (.-state latest-vs) (:state latest-vs)) "ready")
        orb-phase (cond (= vs-state "listening") "LISTENING"
                        (= vs-state "stopped") "STOPPED"
                        :else "READY")]
    (str "<div class='page-title-row'>"
         "<div><h1>Kipinä Voice</h1><div class='subtitle'>Audio stays on your private host · explicit start only</div></div>"
         "<a class='nav-pill' href='/'>Workspace</a>"
         "</div>"
         "<div class='two-col'>"
         "<section class='pane'>"
         "<div class='voice-orb-wrap'>"
         "<div id='voice-orb' class='voice-orb' data-phase='" orb-phase "'>" orb-phase "</div>"
         "<div class='subtitle' id='voice-status-text'>Explicit owner consent required before listening.</div>"
         "</div>"
         (render-action-card "Start listening" "startVoiceSession" "post" "/api/conversations/{conversationId}/voice"
                             (render-input-field "voice-start-conv" "conversationId" "Conversation" active-cid "conv-12345678" true)
                             "Start voice" "btn-primary")
         (render-action-card "Speak turn" "submitSpokenTurn" "post" "/api/voice/{voiceSessionId}/turns"
                             (str (render-input-field "voice-turn-vs" "voiceSessionId" "Voice session" active-vs-id "vs-..." true)
                                  (render-input-field "voice-turn-transcript" "transcript" "Spoken transcript" "" "Check open release tasks" true))
                             "Send spoken turn" "btn-primary")
         (render-action-card "Stop or barge-in" "stopVoiceSession" "post" "/api/voice/{voiceSessionId}/stop"
                             (str (render-input-field "voice-stop-vs" "voiceSessionId" "Voice session" active-vs-id "vs-..." true)
                                  (render-input-field "voice-stop-reason" "reason" "Stop reason" "" "barge-in" false))
                             "Stop voice" "btn-danger")
         "</section>"
         "<section class='pane'>"
         "<h2>Shared Conversation Transcript</h2>"
         "<div id='voice-transcript' class='transcript-box'>" (render-turns-html active-turns) "</div>"
         "</section>"
         "</div>")))

(defn render-notes-list-html [notes]
  (if (or (nil? notes) (zero? (.-length notes)))
    "<div class='subtitle'>No knowledge notes match your current filter.</div>"
    (.join (.map notes
                 (fn [n]
                   (let [nid (or (.-noteId n) (:noteId n))
                         ttl (or (.-title n) (:title n))
                         sum (or (.-summary n) (:summary n))
                         st (or (.-status n) (:status n) "proposed")
                         topics (or (.-topics n) (:topics n) #js [])
                         attrs (or (.-attributions n) (:attributions n) #js [])
                         sup-by (or (.-supersededBy n) (:supersededBy n))
                         sup-of (or (.-supersedesNoteId n) (:supersedesNoteId n))
                         pill-cls (str "pill-" st)
                         topics-html (.join (.map topics (fn [t] (str "<span class='pill'>" (esc-html t) "</span>"))) "")
                         attrs-html (.join (.map attrs
                                                 (fn [a]
                                                   (let [person (or (.-person a) (:person a))
                                                         av (or (.-avatarUrl a) (:avatarUrl a))
                                                         src (or (.-source a) (:source a))
                                                         conf (or (.-conference a) (:conference a))
                                                         url (or (.-url a) (:url a))
                                                         initials (.toUpperCase (.slice (str person) 0 2))]
                                                     (str "<div class='attr-row'>"
                                                          (if (and av (not= av ""))
                                                            (str "<img class='attr-avatar' src='" (esc-html av) "' alt='" (esc-html person) "' />")
                                                            (str "<span class='attr-initials' aria-hidden='true'>" (esc-html initials) "</span>"))
                                                          "<div><div><strong>" (esc-html person) "</strong>"
                                                          (when (and conf (not= conf "")) (str " · <span class='subtitle'>" (esc-html conf) "</span>"))
                                                          "</div>"
                                                          "<a href='" (esc-html url) "' target='_blank' rel='noopener noreferrer'>" (esc-html src) "</a></div>"
                                                          "</div>"))))
                                           "")]
                     (str "<div class='note-card' role='button' tabindex='0' data-note-id='" (esc-html nid) "' data-status='" (esc-html st) "'>"
                          "<div class='row'><strong>" (esc-html ttl) "</strong>"
                          "<span class='pill " pill-cls "'>" (esc-html st) "</span>"
                          "<span class='subtitle'>" (esc-html nid) "</span></div>"
                          "<div>" (esc-html sum) "</div>"
                          (when (or sup-of sup-by)
                            (str "<div class='subtitle'>"
                                 (when sup-of (str "Supersedes: " (esc-html sup-of) " "))
                                 (when sup-by (str "Superseded by: " (esc-html sup-by)))
                                 "</div>"))
                          "<div class='row' style='margin-top:4px'>" topics-html "</div>"
                          attrs-html
                          "</div>"))))
           "")))

(defn render-knowledge-body [state]
  (let [notes (or (.-notes state) #js [])
        topics (or (.-topics state) #js [])
        convs (or (.-conversations state) #js [])
        active-cid (if (aget convs 0) (or (.-conversationId (aget convs 0)) (:conversationId (aget convs 0))) "")
        first-nid (if (aget notes 0) (or (.-noteId (aget notes 0)) (:noteId (aget notes 0))) "")
        topic-pills (.join (.map topics
                                 (fn [t]
                                   (let [tn (or (.-topic t) (:topic t))
                                         cnt (or (.-count t) (:count t))]
                                     (str "<button type='button' class='nav-pill topic-chip' data-topic='" (esc-html tn) "'>"
                                          (esc-html tn) " (" cnt ")</button>"))))
                           "")]
    (str "<div class='page-title-row'>"
         "<div><h1>Journal &amp; knowledge</h1><div class='subtitle'>Capture proposed insights, review facts, evolve bi-temporal memory, and credit teachers</div></div>"
         "<div class='row'><a class='nav-pill' href='/'>Workspace</a><a class='nav-pill' href='/briefing'>Briefing</a></div>"
         "</div>"
         "<div class='two-col'>"
         "<section class='pane'>"
         "<h2>Actions</h2>"
         (render-action-card "Search & filter" "searchKnowledge" "get" "/api/knowledge"
                             (str (render-input-field "search-q" "q" "Search notes" "" "architecture or Chad Fowler" false)
                                  (render-input-field "search-topic" "topic" "Topic" "" "User experience" false)
                                  (render-input-field "search-person" "person" "Person" "" "Chad Fowler" false)
                                  (render-input-field "search-status" "status" "Status" "" "confirmed" false))
                             "Search" "btn-outline")
         (render-action-card "Capture note" "captureNote" "post" "/api/knowledge"
                             (str (render-input-field "cap-title" "title" "Note title" "" "Selecting a topic keeps journal and map in sync" true)
                                  (render-input-field "cap-summary" "summary" "Summary" "" "Clicking a topic filters the journal list and highlights connected nodes." true)
                                  (render-input-field "cap-topics" "topics" "Topics" "" "User experience, Knowledge review" false)
                                  (render-input-field "cap-conv" "conversationId" "Source conversation" active-cid "conv-..." false))
                             "Capture note" "btn-primary")
         (render-action-card "Approve note" "approveNote" "post" "/api/knowledge/{noteId}/approve"
                             (render-input-field "approve-note-id" "noteId" "Note" first-nid "note-..." true)
                             "Approve" "btn-primary")
         (render-action-card "Reject note" "rejectNote" "post" "/api/knowledge/{noteId}/reject"
                             (render-input-field "reject-note-id" "noteId" "Note" first-nid "note-..." true)
                             "Reject" "btn-danger")
         (render-action-card "Supersede confirmed note" "supersedeNote" "post" "/api/knowledge/{noteId}/supersede"
                             (str (render-input-field "sup-note-id" "noteId" "Prior note" first-nid "note-..." true)
                                  (render-input-field "sup-title" "title" "Replacement title" "" "Barge-in keeps voice listening" true)
                                  (render-input-field "sup-summary" "summary" "Replacement summary" "" "Interrupt active speech without closing the voice session." true))
                             "Supersede note" "btn-primary")
         (render-action-card "Credit person & source" "attributeNoteSource" "post" "/api/knowledge/{noteId}/attributions"
                             (str (render-input-field "attr-note-id" "noteId" "Note" first-nid "note-..." true)
                                  (render-input-field "attr-person" "person" "Person" "" "Chad Fowler" true)
                                  (render-input-field "attr-avatar" "avatarUrl" "Portrait URL" "" "https://example.com/portrait.jpg" false)
                                  (render-input-field "attr-source" "source" "Talk or source title" "" "Ep. #11: Durable Systems, Disposable Code" true)
                                  (render-input-field "attr-conf" "conference" "Conference" "" "GOTO / Podcast" false)
                                  (render-input-field "attr-url" "url" "Source URL" "" "https://www.youtube.com/watch?v=3SxrSf3W0XQ" true))
                             "Credit source" "btn-primary")
         (render-action-card "Export W3C Digital Twin" "exportKnowledge" "get" "/api/knowledge/export"
                             (render-input-field "export-format" "format" "Export format" "jsonld" "jsonld or nquads" false)
                             "Export knowledge" "btn-outline")
         "</section>"
         "<section class='pane'>"
         "<h2>Topic Rail &amp; Notes</h2>"
         "<div id='topic-rail' class='row' style='margin-bottom:12px'>" topic-pills "</div>"
         "<div id='notes-list' class='note-list'>" (render-notes-list-html notes) "</div>"
         "<pre id='export-output' class='export-preview' hidden></pre>"
         "</section>"
         "</div>")))

(defn render-briefing-body [state]
  (let [brief (or (.-briefing state) #js {})
        sessions (or (.-sessions brief) #js [])
        tasks (or (.-tasks brief) #js [])
        changes (or (.-decisionChanges brief) #js [])
        attrs (or (.-attributedSources brief) #js [])]
    (str "<div class='page-title-row'>"
         "<div><h1>Catch me up</h1><div class='subtitle'>Read-only temporal briefing across recent sessions, tasks, decisions, and credited teachers</div></div>"
         "<div class='row'><a class='nav-pill' href='/'>Workspace</a><a class='nav-pill' href='/knowledge'>Knowledge</a></div>"
         "</div>"
         "<div class='two-col'>"
         "<section class='pane'>"
         (render-action-card "Generate briefing" "readCatchUpBriefing" "get" "/api/briefing"
                             (render-input-field "brief-since" "since" "Since date" "" "2026-12-01" false)
                             "Catch me up" "btn-primary")
         "</section>"
         "<section class='pane' id='briefing-content'>"
         "<h2>Chronological Summary</h2>"
         "<p class='subtitle'>" (esc-html (or (.-summary brief) "Submit Catch me up to load your private temporal summary.")) "</p>"
         "<h3>Recent Sessions (" (.-length sessions) ")</h3>"
         "<div class='stack'>" (.join (.map sessions (fn [s] (str "<div class='action-card'><strong>" (esc-html (.-title s)) "</strong> · " (.-turnCount s) " turn(s)</div>"))) "") "</div>"
         "<h3>Tasks (" (.-length tasks) ")</h3>"
         "<div class='stack'>" (.join (.map tasks (fn [t] (str "<div class='action-card'><strong>" (esc-html (.-instruction t)) "</strong> <span class='pill'>" (esc-html (.-status t)) "</span></div>"))) "") "</div>"
         "<h3>Decision Changes (" (.-length changes) ")</h3>"
         "<div class='stack'>" (.join (.map changes (fn [d] (str "<div class='action-card'><strong>" (esc-html (.-title d)) "</strong> <span class='pill'>" (esc-html (.-status d)) "</span></div>"))) "") "</div>"
         "<h3>Credited Teachers &amp; Sources (" (.-length attrs) ")</h3>"
         "<div class='stack'>" (.join (.map attrs (fn [a] (str "<div class='action-card'><strong>" (esc-html (.-person a)) "</strong> — <a href='" (esc-html (.-url a)) "' target='_blank' rel='noopener noreferrer'>" (esc-html (.-source a)) "</a></div>"))) "") "</div>"
         "</section>"
         "</div>")))

(defn build-canvas-srcdoc [canvas tokens]
  (let [cid (if canvas (or (.-canvasId canvas) (:canvasId canvas) "") "")
        ttl (if canvas (or (.-title canvas) (:title canvas) "No canvas loaded") "No canvas loaded")
        mod (if canvas (or (.-modality canvas) (:modality canvas) "canvas") "canvas")
        vers (if canvas (or (.-versions canvas) (:versions canvas) #js []) #js [])
        latest (if (> (.-length vers) 0) (aget vers (dec (.-length vers))) nil)
        cnt (if latest (or (.-content latest) (:content latest) "") "Transform a reply to render inside this isolated sandbox.")
        ver-num (if latest (or (.-version latest) (:version latest) 1) 0)
        bg (tok-color tokens "canvas")
        surf (tok-color tokens "surface")
        fg (tok-color tokens "text")
        muted (tok-color tokens "text-muted")
        accent (tok-color tokens "accent")
        accent-text (tok-color tokens "accent-text")
        border (tok-color tokens "border-strong")]
    (str "<!doctype html><html><head><meta charset='utf-8'><style>"
         "body{margin:0;padding:16px;background:" bg ";color:" fg ";font-family:monospace;}"
         ".box{background:" surf ";border:1px solid " border ";border-radius:9px;padding:14px;}"
         ".badge{display:inline-block;padding:2px 8px;border:1px solid " accent ";color:" accent ";border-radius:999px;font-size:12px;}"
         "textarea{width:100%;min-height:90px;margin-top:8px;background:" bg ";color:" fg ";border:1px solid " border ";padding:8px;border-radius:6px;box-sizing:border-box;}"
         "button{margin-top:8px;margin-right:8px;padding:8px 12px;border-radius:6px;border:none;background:" accent ";color:" accent-text ";font-weight:700;cursor:pointer;}"
         "</style></head><body><div class='box'>"
         "<div><span class='badge'>" (esc-html mod) " · v" ver-num "</span> <strong>" (esc-html ttl) "</strong></div>"
         "<p style='color:" muted "'>Isolated sandboxed view (no allow-same-origin). Edits dispatch via postMessage.</p>"
         "<pre id='preview' style='white-space:pre-wrap'>" (esc-html cnt) "</pre>"
         "<textarea id='sandbox-edit'>" (esc-html cnt) "</textarea>"
         "<div>"
         "<button id='btn-edit' type='button'>Propose sandbox edit</button>"
         "<button id='btn-promote' type='button'>Promote sandbox insight</button>"
         "</div></div>"
         "<script>"
         "const cid=" (js/JSON.stringify cid) ";"
         "document.getElementById('btn-edit').onclick=()=>{"
         "  window.parent.postMessage({type:'kipina.canvas.edit',canvasId:cid,content:document.getElementById('sandbox-edit').value,summary:'Edited in sandbox'},'*');"
         "};"
         "document.getElementById('btn-promote').onclick=()=>{"
         "  window.parent.postMessage({type:'kipina.canvas.promote',canvasId:cid,title:'Canvas insight: '+(" (js/JSON.stringify ttl) "),summary:document.getElementById('sandbox-edit').value},'*');"
         "};"
         "</script></body></html>")))

(defn render-canvas-body [state tokens]
  (let [canvases (or (.-canvases state) #js [])
        convs (or (.-conversations state) #js [])
        active-cid (if (aget convs 0) (or (.-conversationId (aget convs 0)) (:conversationId (aget convs 0))) "")
        active-canvas (aget canvases 0)
        active-canvas-id (if active-canvas (or (.-canvasId active-canvas) (:canvasId active-canvas)) "")
        srcdoc (build-canvas-srcdoc active-canvas tokens)
        list-html (if (zero? (.-length canvases))
                    "<div class='subtitle'>No canvas artifacts yet.</div>"
                    (.join (.map canvases
                                 (fn [c]
                                   (let [id (or (.-canvasId c) (:canvasId c))
                                         ttl (or (.-title c) (:title c))
                                         mod (or (.-modality c) (:modality c))
                                         vers (or (.-versions c) (:versions c) #js [])
                                         ver-html (.join (.map vers (fn [v]
                                                                      (str "<div class='subtitle'>v" (or (.-version v) (:version v)) ": "
                                                                           (esc-html (or (.-summary v) (:summary v) "")) " — "
                                                                           (esc-html (or (.-content v) (:content v) "")) "</div>")))
                                                         "")]
                                     (str "<div class='action-card canvas-item' data-canvas-id='" (esc-html id) "'>"
                                          "<div class='row'><strong>" (esc-html ttl) "</strong><span class='pill'>" (esc-html mod) "</span><span class='subtitle'>v" (.-length vers) "</span></div>"
                                          "<div class='subtitle'>" (esc-html id) "</div>"
                                          ver-html
                                          "</div>"))))
                           ""))]
    (str "<div class='page-title-row'>"
         "<div><h1>Multimodal canvas</h1><div class='subtitle'>Diagram, interactive slides, editable canvas &amp; audio transform inside sandboxed view</div></div>"
         "<a class='nav-pill' href='/'>Workspace</a>"
         "</div>"
         "<div class='two-col'>"
         "<section class='pane'>"
         (render-action-card "Transform reply" "transformReply" "post" "/api/canvas"
                             (str (render-input-field "tr-conv" "conversationId" "Source conversation" active-cid "conv-..." true)
                                  (render-input-field "tr-mod" "modality" "Modality" "diagram" "diagram" true)
                                  (render-input-field "tr-title" "title" "Canvas title" "" "Discovery to C4 flow" true)
                                  (render-input-field "tr-content" "content" "Initial content" "" "Event Storming -> Event Modeling -> C4" true))
                             "Transform reply" "btn-primary")
         (render-action-card "Save canvas edit" "saveCanvasEdit" "post" "/api/canvas/{canvasId}/edits"
                             (str (render-input-field "ed-cid" "canvasId" "Canvas ID" active-canvas-id "canvas-..." true)
                                  (render-input-field "ed-content" "content" "Updated content" "" "Updated diagram flow" true)
                                  (render-input-field "ed-summary" "summary" "Edit note" "" "Clarified bounded context boundary" false))
                             "Save canvas edit" "btn-primary")
         (render-action-card "Load canvas history" "readCanvas" "get" "/api/canvas"
                             (render-input-field "rd-cid" "canvasId" "Canvas ID" "" "canvas-..." false)
                             "Load canvas" "btn-outline")
         (render-action-card "Promote insight to knowledge" "promoteCanvasInsight" "post" "/api/canvas/{canvasId}/promote"
                             (str (render-input-field "pr-cid" "canvasId" "Canvas ID" active-canvas-id "canvas-..." true)
                                  (render-input-field "pr-title" "title" "Insight title" "" "Clean bounded context split" true)
                                  (render-input-field "pr-summary" "summary" "Insight summary" "" "Distilled from architecture canvas." true))
                             "Capture insight" "btn-primary")
         "</section>"
         "<section class='pane'>"
         "<h2>Isolated Canvas Surface</h2>"
         "<iframe id='canvas-sandbox' class='sandbox-frame' title='Sandboxed Multimodal Canvas' sandbox='allow-scripts' srcdoc=\"" (esc-html srcdoc) "\"></iframe>"
         "<h3 style='margin-top:12px'>Version History</h3>"
         "<div id='canvas-history' class='canvas-list'>" list-html "</div>"
         "</section>"
         "</div>")))

(defn render-diagnostics-body [state]
  (let [diag-info (or (.-diagnosticsData state) #js {})
        cur-filter (or (.-filter diag-info) "voxlock")
        items (or (.-diagnostics diag-info) #js [])
        rows-html (if (zero? (.-length items))
                    "<div class='subtitle'>No completed voice diagnostics recorded yet. Stop a voice session to capture metrics.</div>"
                    (.join (.map items
                                 (fn [d]
                                   (let [wf (or (.-waveform d) #js [0.2 0.5 0.8 0.4])
                                         bars (.join (.map wf (fn [v idx]
                                                                (let [h (js/Math.max 4 (js/Math.round (* v 28)))
                                                                      x (* idx 12)
                                                                      y (- 32 h)]
                                                                  (str "<rect x='" x "' y='" y "' width='8' height='" h "' rx='2' fill='currentColor'/>"))))
                                                     "")]
                                     (str "<div class='action-card'>"
                                          "<div class='row'><strong>" (esc-html (.-diagId d)) "</strong><span class='pill'>" (esc-html (.-filter d)) "</span></div>"
                                          "<div class='subtitle'>session: " (esc-html (.-voiceSessionId d)) " · duration: " (.-durationMs d) "ms · dropped: " (.-droppedChunks d) " · RMS: " (.-rmsDb d) " dB · SNR: " (.-snrDb d) " dB</div>"
                                          "<svg width='150' height='36' viewBox='0 0 150 36' style='color:var(--color-accent);margin-top:6px' aria-label='Waveform'>" bars "</svg>"
                                          "</div>"))))
                           ""))]
    (str "<div class='page-title-row'>"
         "<div><h1>Audio diagnostics</h1><div class='subtitle'>Private host-only audio filter tuning and bounded 5-session ring buffer (filter: " (esc-html cur-filter) ")</div></div>"
         "<a class='nav-pill' href='/voice'>Voice</a>"
         "</div>"
         "<section class='pane'>"
         "<div class='row' style='margin-bottom:12px'>"
         "<span>Active input filter:</span>"
         (.join (.map #js ["raw" "voxlock" "rnnoise"]
                      (fn [f]
                        (str "<button type='button' class='nav-pill diag-filter-btn' data-filter='" f "'"
                             (when (= f cur-filter) " aria-current='page'") ">" f "</button>")))
                "")
         "</div>"
         "<div id='diagnostics-list' class='stack'>" rows-html "</div>"
         "</section>")))

(def CLIENT_JS "
(() => {
  const root = document.documentElement;
  const savedTheme = localStorage.getItem('kipina-theme') || 'dark';
  root.setAttribute('data-theme', savedTheme);
  const toggleBtn = document.getElementById('theme-toggle');
  const syncThemeLabel = () => {
    if (!toggleBtn) return;
    const isLight = root.getAttribute('data-theme') === 'light';
    toggleBtn.textContent = isLight ? 'Dark mode' : 'Light mode';
  };
  syncThemeLabel();
  if (toggleBtn) {
    toggleBtn.addEventListener('click', () => {
      const next = root.getAttribute('data-theme') === 'light' ? 'dark' : 'light';
      root.setAttribute('data-theme', next);
      localStorage.setItem('kipina-theme', next);
      syncThemeLabel();
    });
  }

  const esc = (s) => String(s ?? '').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/\"/g,'&quot;');

  const setAlert = (toolname, msg, ok) => {
    const form = document.querySelector(`form[toolname='${toolname}']`);
    if (!form) return;
    const card = form.closest('.action-card');
    const alertEl = card && card.querySelector('[role=alert]');
    if (!alertEl) return;
    alertEl.setAttribute('data-tone', ok ? 'ok' : 'error');
    alertEl.textContent = msg || '';
  };

  const bindConvId = (cid) => {
    if (!cid) return;
    document.querySelectorAll(\"input[name='conversationId']\").forEach((el) => { el.value = cid; });
    document.querySelectorAll('.conv-item').forEach((btn) => {
      btn.classList.toggle('active', btn.getAttribute('data-conv-id') === cid);
    });
  };

  const bindNoteId = (nid) => {
    if (!nid) return;
    document.querySelectorAll(\"input[name='noteId']\").forEach((el) => { el.value = nid; });
    document.querySelectorAll('.note-card').forEach((el) => {
      el.classList.toggle('selected', el.getAttribute('data-note-id') === nid);
    });
  };

  const bindCanvasId = (cid) => {
    if (!cid) return;
    document.querySelectorAll(\"input[name='canvasId']\").forEach((el) => { el.value = cid; });
  };

  const renderTurns = (el, turns) => {
    if (!el) return;
    if (!turns || !turns.length) {
      el.innerHTML = \"<div class='subtitle'>No turns recorded yet.</div>\";
      return;
    }
    el.innerHTML = turns.map((t) => {
      const mod = (t.modality || 'text').toUpperCase();
      const cls = mod === 'VOICE' ? 'pill-voice' : 'pill-text';
      return `<div class='turn-bubble ${esc(t.author)}'><div class='turn-meta'><span>${esc(t.author)}</span><span class='pill ${cls}'>${esc(mod)}</span></div><div>${esc(t.message)}</div></div>`;
    }).join('');
  };

  const renderNotes = (notes, topics) => {
    const rail = document.getElementById('topic-rail');
    if (rail && Array.isArray(topics)) {
      rail.innerHTML = topics.map((t) => `<button type='button' class='nav-pill topic-chip' data-topic='${esc(t.topic)}'>${esc(t.topic)} (${t.count})</button>`).join('');
    }
    const list = document.getElementById('notes-list');
    if (!list) return;
    if (!notes || !notes.length) {
      list.innerHTML = \"<div class='subtitle'>No knowledge notes match your current filter.</div>\";
      return;
    }
    list.innerHTML = notes.map((n) => {
      const tHtml = (n.topics || []).map((t) => `<span class='pill'>${esc(t)}</span>`).join('');
      const aHtml = (n.attributions || []).map((a) => {
        const av = a.avatarUrl ? `<img class='attr-avatar' src='${esc(a.avatarUrl)}' alt='${esc(a.person)}' />` : `<span class='attr-initials'>${esc(String(a.person || '').slice(0,2).toUpperCase())}</span>`;
        return `<div class='attr-row'>${av}<div><div><strong>${esc(a.person)}</strong>${a.conference ? ' · ' + esc(a.conference) : ''}</div><a href='${esc(a.url)}' target='_blank' rel='noopener noreferrer'>${esc(a.source)}</a></div></div>`;
      }).join('');
      const supInfo = (n.supersedesNoteId || n.supersededBy)
        ? `<div class='subtitle'>${n.supersedesNoteId ? 'Supersedes: ' + esc(n.supersedesNoteId) + ' ' : ''}${n.supersededBy ? 'Superseded by: ' + esc(n.supersededBy) : ''}</div>`
        : '';
      return `<div class='note-card' role='button' tabindex='0' data-note-id='${esc(n.noteId)}' data-status='${esc(n.status)}'><div class='row'><strong>${esc(n.title)}</strong><span class='pill pill-${esc(n.status)}'>${esc(n.status)}</span><span class='subtitle'>${esc(n.noteId)}</span></div><div>${esc(n.summary)}</div>${supInfo}<div class='row' style='margin-top:4px'>${tHtml}</div>${aHtml}</div>`;
    }).join('');
  };

  const renderCanvases = (canvases, active) => {
    const list = document.getElementById('canvas-history');
    if (list && Array.isArray(canvases)) {
      list.innerHTML = canvases.map((c) => {
        const vCount = (c.versions || []).length;
        const verList = (c.versions || []).map((v) => `<div class='subtitle'>v${v.version}: ${esc(v.summary || '')} — ${esc(v.content)}</div>`).join('');
        return `<div class='action-card canvas-item' data-canvas-id='${esc(c.canvasId)}'><div class='row'><strong>${esc(c.title)}</strong><span class='pill'>${esc(c.modality)}</span><span class='subtitle'>v${vCount}</span></div><div class='subtitle'>${esc(c.canvasId)}</div>${verList}</div>`;
      }).join('');
    }
    const frame = document.getElementById('canvas-sandbox');
    if (frame && active) {
      const vers = active.versions || [];
      const latest = vers[vers.length - 1] || {};
      const cs = getComputedStyle(root);
      const bg = cs.getPropertyValue('--color-canvas').trim();
      const surf = cs.getPropertyValue('--color-surface').trim();
      const fg = cs.getPropertyValue('--color-text').trim();
      const muted = cs.getPropertyValue('--color-text-muted').trim();
      const accent = cs.getPropertyValue('--color-accent').trim();
      const accentText = cs.getPropertyValue('--color-accent-text').trim();
      const border = cs.getPropertyValue('--color-border-strong').trim();
      frame.srcdoc = `<!doctype html><html><head><meta charset='utf-8'><style>body{margin:0;padding:16px;background:${bg};color:${fg};font-family:monospace;}.box{background:${surf};border:1px solid ${border};border-radius:9px;padding:14px;}.badge{display:inline-block;padding:2px 8px;border:1px solid ${accent};color:${accent};border-radius:999px;font-size:12px;}textarea{width:100%;min-height:90px;margin-top:8px;background:${bg};color:${fg};border:1px solid ${border};padding:8px;border-radius:6px;box-sizing:border-box;}button{margin-top:8px;margin-right:8px;padding:8px 12px;border-radius:6px;border:none;background:${accent};color:${accentText};font-weight:700;cursor:pointer;}</style></head><body><div class='box'><div><span class='badge'>${esc(active.modality)} · v${latest.version || 1}</span> <strong>${esc(active.title)}</strong></div><p style='color:${muted}'>Isolated sandboxed view (no allow-same-origin). Edits dispatch via postMessage.</p><pre id='preview' style='white-space:pre-wrap'>${esc(latest.content || '')}</pre><textarea id='sandbox-edit'>${esc(latest.content || '')}</textarea><div><button id='btn-edit' type='button'>Propose sandbox edit</button><button id='btn-promote' type='button'>Promote sandbox insight</button></div></div><script>const cid=${JSON.stringify(active.canvasId)};document.getElementById('btn-edit').onclick=()=>window.parent.postMessage({type:'kipina.canvas.edit',canvasId:cid,content:document.getElementById('sandbox-edit').value,summary:'Edited in sandbox'},'*');document.getElementById('btn-promote').onclick=()=>window.parent.postMessage({type:'kipina.canvas.promote',canvasId:cid,title:'Canvas insight: '+${JSON.stringify(active.title)},summary:document.getElementById('sandbox-edit').value},'*');<\\/script></body></html>`;
    }
  };

  const refreshWorkspace = async () => {
    const res = await fetch('/api/workspace', { credentials: 'same-origin' });
    const data = await res.json();
    if (!res.ok) return { ok: false, data };
    const convList = document.getElementById('conversations-list');
    if (convList) {
      const convs = data.conversations || [];
      convList.innerHTML = convs.map((c, idx) => `<button type='button' class='conv-item ${idx === 0 ? 'active' : ''}' data-conv-id='${esc(c.conversationId)}'><div><strong>${esc(c.title)}</strong></div><div class='subtitle'>${esc(c.conversationId)} · ${(c.turns || []).length} turn(s)</div></button>`).join('') || \"<div class='subtitle'>No conversations yet.</div>\";
      if (convs[0]) {
        bindConvId(convs[0].conversationId);
        renderTurns(document.getElementById('active-transcript'), convs[0].turns);
      }
    }
    const taskList = document.getElementById('tasks-list');
    if (taskList) {
      const tasks = data.tasks || [];
      taskList.innerHTML = tasks.map((t) => `<div class='action-card' data-task-id='${esc(t.taskId)}'><div class='row'><strong>${esc(t.taskId)}</strong><span class='pill'>${esc(t.status)}</span></div><div class='subtitle'>ws: ${esc(t.workspace)} · req: ${esc(t.requestId)}</div><div>${esc(t.instruction)}</div></div>`).join('') || \"<div class='subtitle'>No tasks admitted yet.</div>\";
    }
    return { ok: true, data };
  };

  const apiJson = async (url, method, body) => {
    const opts = { method, credentials: 'same-origin', headers: {} };
    if (body !== undefined) {
      opts.headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(body);
    }
    const res = await fetch(url, opts);
    const ct = res.headers.get('content-type') || '';
    if (ct.includes('json')) {
      const data = await res.json();
      return { res, data };
    }
    const text = await res.text();
    return { res, data: { message: 'Exported personal knowledge.', body: text } };
  };

  const executeTool = async (toolname, input) => {
    if (toolname === 'startConversation') {
      const { res, data } = await apiJson('/api/conversations', 'POST', { title: input.title || '' });
      if (res.ok) {
        bindConvId(data.conversationId);
        await refreshWorkspace();
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message || 'Sign in as the workspace owner to start a conversation.', false);
      }
      return data;
    }
    if (toolname === 'submitTurn') {
      const cid = encodeURIComponent((input.conversationId || '').trim());
      const { res, data } = await apiJson(`/api/conversations/${cid}/turns`, 'POST', { message: input.message || '' });
      if (res.ok) {
        renderTurns(document.getElementById('active-transcript'), data.turns);
        const msgEl = document.querySelector(\"form[toolname='submitTurn'] input[name='message']\");
        if (msgEl) msgEl.value = '';
        await refreshWorkspace();
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'admitTask') {
      const { res, data } = await apiJson('/api/tasks', 'POST', {
        requestId: input.requestId || '',
        workspace: input.workspace || '',
        instruction: input.instruction || ''
      });
      if (res.ok) {
        const reqEl = document.querySelector(\"form[toolname='admitTask'] input[name='requestId']\");
        if (reqEl) reqEl.value = 'req-' + Math.random().toString(36).slice(2, 8);
        await refreshWorkspace();
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'readWorkspace') {
      const r = await refreshWorkspace();
      if (r.ok) setAlert(toolname, r.data.message || 'Workspace loaded.', true);
      else setAlert(toolname, r.data.message || 'Sign in as the workspace owner to view this workspace.', false);
      return r.data;
    }
    if (toolname === 'startVoiceSession') {
      const cid = encodeURIComponent((input.conversationId || '').trim());
      const { res, data } = await apiJson(`/api/conversations/${cid}/voice`, 'POST', {});
      if (res.ok) {
        document.querySelectorAll(\"input[name='voiceSessionId']\").forEach((el) => { el.value = data.voiceSessionId; });
        const orb = document.getElementById('voice-orb');
        if (orb) { orb.setAttribute('data-phase', 'LISTENING'); orb.textContent = 'LISTENING'; }
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'submitSpokenTurn') {
      const vsid = encodeURIComponent((input.voiceSessionId || '').trim());
      const { res, data } = await apiJson(`/api/voice/${vsid}/turns`, 'POST', { transcript: input.transcript || '' });
      if (res.ok) {
        renderTurns(document.getElementById('voice-transcript'), data.turns);
        const trEl = document.querySelector(\"form[toolname='submitSpokenTurn'] input[name='transcript']\");
        if (trEl) trEl.value = '';
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'stopVoiceSession') {
      const vsid = encodeURIComponent((input.voiceSessionId || '').trim());
      const { res, data } = await apiJson(`/api/voice/${vsid}/stop`, 'POST', { reason: input.reason || '' });
      if (res.ok) {
        const orb = document.getElementById('voice-orb');
        if (orb) { orb.setAttribute('data-phase', 'STOPPED'); orb.textContent = 'STOPPED'; }
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'captureNote') {
      const { res, data } = await apiJson('/api/knowledge', 'POST', {
        title: input.title || '',
        summary: input.summary || '',
        topics: input.topics || '',
        conversationId: input.conversationId || ''
      });
      if (res.ok) {
        bindNoteId(data.noteId);
        await executeTool('searchKnowledge', {});
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'approveNote') {
      const nid = encodeURIComponent((input.noteId || '').trim());
      const { res, data } = await apiJson(`/api/knowledge/${nid}/approve`, 'POST', {});
      if (res.ok) {
        await executeTool('searchKnowledge', {});
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'rejectNote') {
      const nid = encodeURIComponent((input.noteId || '').trim());
      const { res, data } = await apiJson(`/api/knowledge/${nid}/reject`, 'POST', {});
      if (res.ok) {
        await executeTool('searchKnowledge', {});
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'searchKnowledge') {
      const qs = new URLSearchParams();
      if (input.q) qs.set('q', input.q);
      if (input.topic) qs.set('topic', input.topic);
      if (input.person) qs.set('person', input.person);
      if (input.status) qs.set('status', input.status);
      const qstr = qs.toString();
      const { res, data } = await apiJson('/api/knowledge' + (qstr ? '?' + qstr : ''), 'GET');
      if (res.ok) {
        renderNotes(data.notes, data.topics);
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'supersedeNote') {
      const nid = encodeURIComponent((input.noteId || '').trim());
      const { res, data } = await apiJson(`/api/knowledge/${nid}/supersede`, 'POST', {
        title: input.title || '',
        summary: input.summary || ''
      });
      if (res.ok) {
        bindNoteId(data.newNoteId);
        await executeTool('searchKnowledge', {});
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'attributeNoteSource') {
      const nid = encodeURIComponent((input.noteId || '').trim());
      const { res, data } = await apiJson(`/api/knowledge/${nid}/attributions`, 'POST', {
        person: input.person || '',
        avatarUrl: input.avatarUrl || '',
        source: input.source || '',
        conference: input.conference || '',
        url: input.url || ''
      });
      if (res.ok) {
        await executeTool('searchKnowledge', {});
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'exportKnowledge') {
      const qs = new URLSearchParams();
      if (input.format !== undefined && input.format !== '') qs.set('format', input.format);
      const qstr = qs.toString();
      const { res, data } = await apiJson('/api/knowledge/export' + (qstr ? '?' + qstr : ''), 'GET');
      const outEl = document.getElementById('export-output');
      if (res.ok) {
        if (outEl) {
          outEl.hidden = false;
          outEl.textContent = typeof data.body === 'string' ? data.body : JSON.stringify(data, null, 2);
        }
        setAlert(toolname, 'Exported personal knowledge.', true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'readCatchUpBriefing') {
      const qs = new URLSearchParams();
      if (input.since) qs.set('since', input.since);
      const qstr = qs.toString();
      const { res, data } = await apiJson('/api/briefing' + (qstr ? '?' + qstr : ''), 'GET');
      if (res.ok) {
        const box = document.getElementById('briefing-content');
        if (box) {
          box.innerHTML = `<h2>Chronological Summary</h2><p class='subtitle'>${esc(data.summary)}</p>` +
            `<h3>Recent Sessions (${(data.sessions || []).length})</h3><div class='stack'>${(data.sessions || []).map((s) => `<div class='action-card'><strong>${esc(s.title)}</strong> · ${s.turnCount} turn(s)</div>`).join('')}</div>` +
            `<h3>Tasks (${(data.tasks || []).length})</h3><div class='stack'>${(data.tasks || []).map((t) => `<div class='action-card'><strong>${esc(t.instruction)}</strong> <span class='pill'>${esc(t.status)}</span></div>`).join('')}</div>` +
            `<h3>Decision Changes (${(data.decisionChanges || []).length})</h3><div class='stack'>${(data.decisionChanges || []).map((d) => `<div class='action-card'><strong>${esc(d.title)}</strong> <span class='pill'>${esc(d.status)}</span></div>`).join('')}</div>` +
            `<h3>Credited Teachers &amp; Sources (${(data.attributedSources || []).length})</h3><div class='stack'>${(data.attributedSources || []).map((a) => `<div class='action-card'><strong>${esc(a.person)}</strong> — <a href='${esc(a.url)}' target='_blank' rel='noopener noreferrer'>${esc(a.source)}</a></div>`).join('')}</div>`;
        }
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'transformReply') {
      const { res, data } = await apiJson('/api/canvas', 'POST', {
        conversationId: input.conversationId || '',
        modality: input.modality || '',
        title: input.title || '',
        content: input.content || ''
      });
      if (res.ok) {
        bindCanvasId(data.canvasId);
        const listRes = await apiJson('/api/canvas', 'GET');
        if (listRes.res.ok) renderCanvases(listRes.data.canvases, data.canvas);
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'saveCanvasEdit') {
      const cid = encodeURIComponent((input.canvasId || '').trim());
      const { res, data } = await apiJson(`/api/canvas/${cid}/edits`, 'POST', {
        content: input.content || '',
        summary: input.summary || ''
      });
      if (res.ok) {
        const listRes = await apiJson('/api/canvas', 'GET');
        if (listRes.res.ok) renderCanvases(listRes.data.canvases, data.canvas);
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'readCanvas') {
      const qs = input.canvasId ? ('?canvasId=' + encodeURIComponent(input.canvasId.trim())) : '';
      const { res, data } = await apiJson('/api/canvas' + qs, 'GET');
      if (res.ok) {
        renderCanvases(data.canvases, data.canvas);
        setAlert(toolname, data.message, true);
      } else {
        setAlert(toolname, data.message, false);
      }
      return data;
    }
    if (toolname === 'promoteCanvasInsight') {
      const cid = encodeURIComponent((input.canvasId || '').trim());
      const { res, data } = await apiJson(`/api/canvas/${cid}/promote`, 'POST', {
        title: input.title || '',
        summary: input.summary || ''
      });
      if (res.ok) setAlert(toolname, data.message, true);
      else setAlert(toolname, data.message, false);
      return data;
    }
  };

  document.querySelectorAll('form[toolname]').forEach((form) => {
    const toolname = form.getAttribute('toolname');
    form.addEventListener('submit', async (ev) => {
      ev.preventDefault();
      const fd = new FormData(form);
      const input = {};
      fd.forEach((v, k) => { input[k] = String(v); });
      await executeTool(toolname, input);
    });
    if (navigator.modelContext && typeof navigator.modelContext.registerTool === 'function') {
      try {
        navigator.modelContext.registerTool({
          name: toolname,
          execute: (args) => executeTool(toolname, args || {})
        });
      } catch (_e) {}
    }
  });

  document.addEventListener('click', async (ev) => {
    const convBtn = ev.target.closest('.conv-item');
    if (convBtn) {
      const cid = convBtn.getAttribute('data-conv-id');
      bindConvId(cid);
      const { res, data } = await apiJson(`/api/conversations/${encodeURIComponent(cid)}`, 'GET');
      if (res.ok) renderTurns(document.getElementById('active-transcript'), data.turns);
      return;
    }
    const noteBtn = ev.target.closest('.note-card');
    if (noteBtn && !ev.target.closest('a')) {
      bindNoteId(noteBtn.getAttribute('data-note-id'));
      return;
    }
    const topicChip = ev.target.closest('.topic-chip');
    if (topicChip) {
      const t = topicChip.getAttribute('data-topic') || '';
      const tInput = document.querySelector(\"form[toolname='searchKnowledge'] input[name='topic']\");
      if (tInput) tInput.value = t;
      await executeTool('searchKnowledge', { topic: t });
      return;
    }
    const canvasItem = ev.target.closest('.canvas-item');
    if (canvasItem) {
      const cid = canvasItem.getAttribute('data-canvas-id');
      bindCanvasId(cid);
      await executeTool('readCanvas', { canvasId: cid });
      return;
    }
    const diagBtn = ev.target.closest('.diag-filter-btn');
    if (diagBtn) {
      const f = diagBtn.getAttribute('data-filter');
      const { res } = await apiJson('/api/diagnostics/filter', 'POST', { filter: f });
      if (res.ok) {
        document.querySelectorAll('.diag-filter-btn').forEach((b) => {
          if (b.getAttribute('data-filter') === f) b.setAttribute('aria-current', 'page');
          else b.removeAttribute('aria-current');
        });
      }
    }
  });

  document.addEventListener('keydown', (ev) => {
    if (ev.key !== 'Enter' && ev.key !== ' ') return;
    const noteBtn = ev.target.closest('.note-card');
    if (noteBtn) {
      ev.preventDefault();
      bindNoteId(noteBtn.getAttribute('data-note-id'));
    }
  });

  window.addEventListener('message', async (ev) => {
    const frame = document.getElementById('canvas-sandbox');
    if (!frame || ev.source !== frame.contentWindow) return;
    const msg = ev.data || {};
    if (msg.type === 'kipina.canvas.edit' && msg.canvasId) {
      await executeTool('saveCanvasEdit', {
        canvasId: msg.canvasId,
        content: msg.content || '',
        summary: msg.summary || 'Edited in sandbox'
      });
    } else if (msg.type === 'kipina.canvas.promote' && msg.canvasId) {
      await executeTool('promoteCanvasInsight', {
        canvasId: msg.canvasId,
        title: msg.title || 'Sandbox insight',
        summary: msg.summary || ''
      });
    }
  });
})();
")

(defn render-page [path owner-id state]
  (let [tokens (load-tokens)
        css (build-css tokens)
        title (cond
                (= path "/voice") "Kipinä Voice"
                (= path "/knowledge") "Journal & knowledge"
                (= path "/briefing") "Catch me up"
                (= path "/canvas") "Multimodal canvas"
                (= path "/diagnostics") "Audio diagnostics"
                :else "Kipinä")
        body-html (cond
                    (= path "/voice") (render-voice-body state)
                    (= path "/knowledge") (render-knowledge-body state)
                    (= path "/briefing") (render-briefing-body state)
                    (= path "/canvas") (render-canvas-body state tokens)
                    (= path "/diagnostics") (render-diagnostics-body state)
                    :else (render-workspace-body state))]
    (str "<!doctype html>"
         "<html lang='en' data-theme='dark'>"
         "<head>"
         "<meta charset='utf-8' />"
         "<meta name='viewport' content='width=device-width, initial-scale=1' />"
         "<title>" (esc-html title) "</title>"
         "<style>" css "</style>"
         "</head>"
         "<body>"
         (render-header path owner-id)
         "<main class='page-shell'>" body-html "</main>"
         "<script>" CLIENT_JS "</script>"
         "</body>"
         "</html>")))
