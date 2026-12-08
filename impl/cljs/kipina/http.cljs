(ns kipina.http
  (:require ["node:http" :as http]
            [kipina.llm :as llm]
            [kipina.ui :as ui]
            [kipina.service.auth :as auth]
            [kipina.service.conversation :as conv]
            [kipina.service.voice :as voice]
            [kipina.service.canvas :as canvas]
            [kipina.service.tasks :as tasks]
            [kipina.service.digital-twin :as dt]
            [kipina.service.diagnostics :as diag]
            [kipina.bridge.mattermost :as mm-bridge]))

(defn send-json [res status obj]
  (let [body (js/JSON.stringify obj)]
    (.writeHead res status #js {"Content-Type" "application/json; charset=utf-8"
                                "Cache-Control" "no-store"})
    (.end res body)))

(defn send-html [res status html]
  (.writeHead res status #js {"Content-Type" "text/html; charset=utf-8"
                              "Cache-Control" "no-store"})
  (.end res html))

(defn send-text [res status content-type body]
  (.writeHead res status #js {"Content-Type" content-type
                              "Cache-Control" "no-store"})
  (.end res body))

(defn read-body-json [req]
  (js/Promise.
   (fn [resolve reject]
     (let [chunks #js []
           total-len (atom 0)]
       (.on req "data"
            (fn [chunk]
              (swap! total-len + (.-length chunk))
              (if (> @total-len (* 2 1024 1024))
                (reject (js/Error. "PayloadTooLarge"))
                (.push chunks chunk))))
       (.on req "end"
            (fn []
              (let [raw (.trim (.toString (js/Buffer.concat chunks) "utf8"))]
                (if (= raw "")
                  (resolve #js {})
                  (try
                    (let [parsed (js/JSON.parse raw)]
                      (if (and parsed (= (js/typeof parsed) "object") (not (js/Array.isArray parsed)))
                        (resolve parsed)
                        (reject (js/Error. "InvalidJSON"))))
                    (catch :default _e
                      (reject (js/Error. "InvalidJSON"))))))))
       (.on req "error" reject)))))

(defn unauth-message-for [method path]
  (cond
    (= path "/api/workspace") "Sign in as the workspace owner to view this workspace."
    (and (= method "POST") (= path "/api/conversations")) "Sign in as the workspace owner to start a conversation."
    (and (= method "POST") (.endsWith path "/voice")) "Sign in as the workspace owner to start a voice session."
    (and (= method "POST") (= path "/api/knowledge")) "Sign in as the workspace owner to capture knowledge notes."
    (and (= method "GET") (= path "/api/knowledge/export")) "Sign in as the workspace owner to export personal knowledge."
    (and (= method "GET") (= path "/api/raw/export")) "Sign in as the workspace owner to export raw discovery captures."
    (and (= method "GET") (= path "/api/knowledge")) "Sign in as the workspace owner to search knowledge notes."
    (and (= method "POST") (.endsWith path "/supersede")) "Sign in as the workspace owner to supersede knowledge notes."
    (and (= method "POST") (.endsWith path "/attributions")) "Sign in as the workspace owner to credit sources."
    (and (= method "GET") (= path "/api/briefing")) "Sign in as the workspace owner to read your catch-up briefing."
    (and (= method "POST") (= path "/api/canvas")) "Sign in as the workspace owner to transform replies."
    (and (= method "POST") (.endsWith path "/edits")) "Sign in as the workspace owner to edit canvases."
    (and (= method "POST") (.endsWith path "/promote")) "Sign in as the workspace owner to capture insights."
    (and (= method "GET") (.startsWith path "/api/canvas")) "Sign in as the workspace owner to view canvases."
    :else "Sign in as the workspace owner to access this workspace."))

(defn match-segments [pathname]
  (let [raw (.split pathname "/")]
    (-> raw
        (.filter (fn [s] (not= s "")))
        (.map (fn [s]
                (try (js/decodeURIComponent s)
                     (catch :default _e s)))))))

(defn build-page-state [ctx owner-id path]
  (if-not owner-id
    #js {}
    (let [st (.-store ctx)]
      (cond
        (= path "/voice")
        #js {:conversations (conv/list-conversations st owner-id)
             :voiceSessions (voice/list-voice-sessions st owner-id)}

        (= path "/knowledge")
        (let [search-res (dt/search-knowledge st owner-id #js {})]
          #js {:conversations (conv/list-conversations st owner-id)
               :notes (:notes search-res)
               :topics (:topics search-res)})

        (= path "/briefing")
        #js {:briefing (dt/read-catch-up-briefing st owner-id nil)}

        (= path "/canvas")
        (let [canv-res (canvas/list-canvases st owner-id nil)]
          #js {:conversations (conv/list-conversations st owner-id)
               :canvases (:canvases canv-res)})

        (= path "/diagnostics")
        #js {:diagnosticsData (diag/list-diagnostics st owner-id)}

        :else
        #js {:conversations (conv/list-conversations st owner-id)
             :tasks (tasks/list-tasks st owner-id)}))))

(defn ^:async handle-request [ctx req res]
  (let [method (.toUpperCase (or (.-method req) "GET"))
        raw-url (or (.-url req) "/")
        url-obj (js/URL. raw-url "http://127.0.0.1")
        pathname (.-pathname url-obj)
        sp (.-searchParams url-obj)
        store (.-store ctx)
        durable (.-durable ctx)
        oxigraph-url (.-oxigraphUrl ctx)
        token-map (.-tokenMap ctx)]
    (try
      (cond
        (and (= method "GET") (= pathname "/health"))
        (send-json res 200 #js {:ok true :service "kipina" :runtime "squint-cljs+pi-durable"})

        (and (= method "GET") (= pathname "/api/llm/status"))
        (send-json res 200 (llm/llm-status))

        (and (= method "GET")
             (or (= pathname "/") (= pathname "/voice") (= pathname "/knowledge")
                 (= pathname "/briefing") (= pathname "/canvas") (= pathname "/diagnostics")))
        (let [auth-res (auth/authenticate-request req token-map)
              owner-id (when (:authenticated auth-res) (:ownerId auth-res))
              state (build-page-state ctx owner-id pathname)]
          (send-html res 200 (ui/render-page pathname owner-id state)))

        (.startsWith pathname "/api/")
        (let [auth-res (auth/authenticate-request req token-map)]
          (if-not (:authenticated auth-res)
            (send-json res 401 #js {:ok false
                                    :error "Unauthenticated"
                                    :reason (:reason auth-res)
                                    :message (unauth-message-for method pathname)})
            (let [owner-id (:ownerId auth-res)
                  segs (match-segments pathname)
                  n-segs (.-length segs)
                  body (if (or (= method "POST") (= method "PUT") (= method "PATCH"))
                         (js-await (read-body-json req))
                         #js {})]
              (cond
                ;; Workspace
                (and (= method "GET") (= pathname "/api/workspace"))
                (let [convs (conv/list-conversations store owner-id)
                      tsks (tasks/list-tasks store owner-id)
                      route (tasks/get-active-route store owner-id)]
                  (send-json res 200 #js {:ok true
                                          :owner owner-id
                                          :conversations convs
                                          :tasks tsks
                                          :activeRoute (when route #js {:taskId (.-task_id route) :conversationId (.-conversation_id route)})
                                          :message "Workspace loaded."}))

                ;; Events audit (owner-scoped)
                (and (= method "GET") (= pathname "/api/events"))
                (let [evts ((.-readEvents store) owner-id #js {:aggregateId (.get sp "aggregateId")
                                                              :eventType (.get sp "eventType")
                                                              :since (.get sp "since")})]
                  (send-json res 200 #js {:ok true :events evts}))

                ;; Conversations
                (and (= method "GET") (= pathname "/api/conversations"))
                (send-json res 200 #js {:ok true :conversations (conv/list-conversations store owner-id)})

                (and (= method "POST") (= pathname "/api/conversations"))
                (let [r (conv/start-conversation store owner-id (.-title body))]
                  (send-json res (:status r) r))

                (and (= method "GET") (= n-segs 3) (= (aget segs 0) "api") (= (aget segs 1) "conversations"))
                (let [c (conv/get-conversation store owner-id (aget segs 2))]
                  (if c
                    (send-json res 200 (assoc c :ok true))
                    (send-json res 404 #js {:ok false :error "UnknownConversation" :message (str "Conversation " (aget segs 2) " was not found for this owner.")})))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "conversations") (= (aget segs 3) "turns"))
                (let [r (js-await (conv/submit-turn store owner-id (aget segs 2) (.-message body) body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 6) (= (aget segs 0) "api") (= (aget segs 1) "conversations") (= (aget segs 3) "turns") (= (aget segs 5) "abort"))
                (let [r (conv/abort-turn store owner-id (aget segs 2) (aget segs 4))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "conversations") (= (aget segs 3) "compact"))
                (let [r (conv/compact-context store owner-id (aget segs 2) (.-commandId body) body)]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "conversations") (= (aget segs 3) "compaction-ack"))
                (let [r (conv/acknowledge-compaction-hold store owner-id (aget segs 2) (.-commandId body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "conversations") (= (aget segs 3) "voice"))
                (let [r (voice/start-voice-session store owner-id (aget segs 2))]
                  (send-json res (:status r) r))

                ;; Voice
                (and (= method "GET") (= pathname "/api/voice"))
                (send-json res 200 #js {:ok true
                                        :voiceSessions (voice/list-voice-sessions store owner-id)
                                        :conversations (conv/list-conversations store owner-id)})

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "voice") (= (aget segs 3) "turns"))
                (let [r (js-await (voice/submit-spoken-turn store owner-id (aget segs 2) (.-transcript body)))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "voice") (= (aget segs 3) "interrupt"))
                (let [r (voice/interrupt-voice-session store owner-id (aget segs 2))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "voice") (= (aget segs 3) "mute"))
                (let [r (voice/toggle-voice-mute store owner-id (aget segs 2))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "voice") (= (aget segs 3) "stop"))
                (let [r (voice/stop-voice-session store owner-id (aget segs 2) (.-reason body))]
                  (send-json res (:status r) r))

                ;; Tasks
                (and (= method "GET") (= pathname "/api/tasks"))
                (send-json res 200 #js {:ok true :tasks (tasks/list-tasks store owner-id)})

                (and (= method "POST") (= pathname "/api/tasks"))
                (let [r (tasks/admit-task store owner-id (.-requestId body) (.-workspace body) (.-instruction body))]
                  (send-json res (:status r) r))

                (and (= method "GET") (= n-segs 3) (= (aget segs 0) "api") (= (aget segs 1) "tasks"))
                (let [t (tasks/get-task store owner-id (aget segs 2))]
                  (if t
                    (send-json res 200 (assoc t :ok true))
                    (send-json res 404 #js {:ok false :error "UnknownTask" :message (str "Task " (aget segs 2) " was not found for this owner.")})))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "run"))
                (let [r (js-await (tasks/run-task store durable owner-id (aget segs 2) body))]
                  (send-json res (:status r) r))

                (and (= method "GET") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "audit"))
                (let [r (js-await (tasks/read-task-audit store durable owner-id (aget segs 2)))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "route"))
                (let [r (tasks/attach-route store owner-id (aget segs 2) (.-conversationId body))]
                  (send-json res (:status r) r))

                (and (= method "DELETE") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "route"))
                (let [r (tasks/detach-route store owner-id (aget segs 2))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "progress"))
                (let [r (tasks/record-progress store owner-id (aget segs 2) (.-summary body) (.-percent body) (.-status body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "traces"))
                (let [r (tasks/record-trace store owner-id (aget segs 2) (.-action body) (.-summary body) (.-url body) (.-screenshotRef body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "artifacts"))
                (let [r (tasks/store-artifact store owner-id (aget segs 2) (.-name body) (.-content body) (.-contentType body))]
                  (send-json res (:status r) r))

                (and (= method "GET") (= n-segs 5) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "artifacts"))
                (if (or (.includes raw-url "..") (.includes (.toLowerCase raw-url) "%2e%2e"))
                  (send-json res 400 #js {:ok false :error "InvalidArtifactName" :message "Artifact name must be a safe filename without path traversal."})
                  (let [r (tasks/get-artifact store owner-id (aget segs 2) (aget segs 4))]
                    (if (:ok r)
                      (send-text res 200 (:contentType r) (:content r))
                      (send-json res (:status r) r))))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "tasks") (= (aget segs 3) "cancel"))
                (let [r (js-await (tasks/cancel-task store durable owner-id (aget segs 2)))]
                  (send-json res (:status r) r))

                ;; Knowledge & Digital Twin (export BEFORE :id!)
                (and (= method "GET") (= pathname "/api/knowledge/export"))
                (let [r (dt/export-knowledge store owner-id (.get sp "format"))]
                  (if (:ok r)
                    (send-text res 200 (:contentType r) (:body r))
                    (send-json res (:status r) r)))

                (and (= method "GET") (= pathname "/api/raw/export"))
                (let [r (dt/export-raw-bundle store owner-id (.get sp "topic"))]
                  (send-json res (:status r) r))

                ;; Mattermost Team Edition bridge (ADR-011)
                (and (= method "GET") (= pathname "/api/bridges/mattermost/status"))
                (send-json res 200 (mm-bridge/bridge-status))

                (and (= method "POST") (= pathname "/api/bridges/mattermost/action"))
                (let [r (js-await (mm-bridge/handle-button-action store oxigraph-url owner-id body))]
                  (send-json res (:status r) r))

                (and (= method "GET") (= pathname "/api/knowledge"))
                (let [r (dt/search-knowledge store owner-id #js {:q (.get sp "q")
                                                                :topic (.get sp "topic")
                                                                :person (.get sp "person")
                                                                :status (.get sp "status")
                                                                :includeSuperseded (.get sp "includeSuperseded")})]
                  (send-json res (:status r) r))

                (and (= method "POST") (= pathname "/api/knowledge"))
                (let [r (dt/capture-note store oxigraph-url owner-id (.-title body) (.-summary body) (.-topics body) (.-conversationId body) body)]
                  (send-json res (:status r) r))

                (and (= method "GET") (= n-segs 3) (= (aget segs 0) "api") (= (aget segs 1) "knowledge"))
                (let [n (dt/get-note store owner-id (aget segs 2))]
                  (if n
                    (send-json res 200 (assoc n :ok true))
                    (send-json res 404 #js {:ok false :error "UnknownNote" :message (str "Knowledge note " (aget segs 2) " was not found for this owner.")})))

                (and (= method "GET") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "knowledge") (= (aget segs 3) "history"))
                (let [r (dt/get-note-history store owner-id (aget segs 2))]
                  (if r
                    (send-json res 200 r)
                    (send-json res 404 #js {:ok false :error "UnknownNote" :message (str "Knowledge note " (aget segs 2) " was not found for this owner.")})))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "knowledge") (= (aget segs 3) "approve"))
                (let [r (dt/approve-note store oxigraph-url owner-id (aget segs 2))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "knowledge") (= (aget segs 3) "reject"))
                (let [r (dt/reject-note store oxigraph-url owner-id (aget segs 2))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "knowledge") (= (aget segs 3) "evidence"))
                (let [r (dt/correct-evidence store owner-id (aget segs 2) (.-quote body) (.-start body) (.-end body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "knowledge") (= (aget segs 3) "supersede"))
                (let [r (dt/supersede-note store oxigraph-url owner-id (aget segs 2) (.-title body) (.-summary body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "knowledge") (= (aget segs 3) "attributions"))
                (let [r (dt/attribute-note-source store oxigraph-url owner-id (aget segs 2) (.-person body) (.-avatarUrl body) (.-source body) (.-conference body) (.-url body))]
                  (send-json res (:status r) r))

                ;; Briefing
                (and (= method "GET") (= pathname "/api/briefing"))
                (let [r (dt/read-catch-up-briefing store owner-id (.get sp "since"))]
                  (send-json res (:status r) r))

                ;; Canvas
                (and (= method "GET") (= pathname "/api/canvas"))
                (let [r (canvas/list-canvases store owner-id (.get sp "canvasId"))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= pathname "/api/canvas"))
                (let [r (canvas/transform-reply store owner-id (.-conversationId body) (.-modality body) (.-title body) (.-content body))]
                  (send-json res (:status r) r))

                (and (= method "GET") (= n-segs 3) (= (aget segs 0) "api") (= (aget segs 1) "canvas"))
                (let [c (canvas/get-canvas store owner-id (aget segs 2))]
                  (if c
                    (send-json res 200 (assoc c :ok true))
                    (send-json res 404 #js {:ok false :error "UnknownCanvas" :message (str "Canvas " (aget segs 2) " was not found for this owner.")})))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "canvas") (= (aget segs 3) "edits"))
                (let [r (canvas/save-canvas-edit store owner-id (aget segs 2) (.-content body) (.-summary body))]
                  (send-json res (:status r) r))

                (and (= method "POST") (= n-segs 4) (= (aget segs 0) "api") (= (aget segs 1) "canvas") (= (aget segs 3) "promote"))
                (let [r (canvas/promote-canvas-insight store owner-id (aget segs 2) (.-title body) (.-summary body))]
                  (send-json res (:status r) r))

                ;; Diagnostics
                (and (= method "GET") (= pathname "/api/diagnostics"))
                (send-json res 200 (assoc (diag/list-diagnostics store owner-id) :ok true))

                (and (= method "POST") (= pathname "/api/diagnostics/filter"))
                (let [r (diag/select-filter store owner-id (.-filter body))]
                  (send-json res (:status r) r))

                :else
                (send-json res 404 #js {:ok false :error "NotFound" :message (str "Route not found: " method " " pathname)})))))

        :else
        (send-json res 404 #js {:ok false :error "NotFound" :message (str "Route not found: " method " " pathname)}))
      (catch :default err
        (let [msg (or (.-message err) "Internal error")]
          (cond
            (= msg "InvalidJSON") (send-json res 400 #js {:ok false :error "InvalidJSON" :message "Request body must be valid JSON."})
            (= msg "PayloadTooLarge") (send-json res 413 #js {:ok false :error "PayloadTooLarge" :message "Request body exceeds 2 MB limit."})
            :else (send-json res 500 #js {:ok false :error "InternalError" :message msg})))))))

(defn create-server [ctx]
  (.createServer http (^:async fn [req res] (js-await (handle-request ctx req res)))))
