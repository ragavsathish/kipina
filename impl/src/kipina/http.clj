(ns kipina.http
  "HTTP + WebMCP router & handlers for Kipinä Modular Monolith."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.db :as db]
            [kipina.service.auth :as auth]
            [kipina.service.canvas :as canvas]
            [kipina.service.conversation :as conv]
            [kipina.service.diagnostics :as diag]
            [kipina.service.digital-twin :as twin]
            [kipina.service.tasks :as tasks]
            [kipina.service.voice :as voice]
            [kipina.ui :as ui])
  (:import [java.net URLDecoder]))

(defn- url-decode [s]
  (try (URLDecoder/decode (str s) "UTF-8")
       (catch Throwable _ (str s))))

(defn parse-query-params [qs]
  (if (str/blank? qs)
    {}
    (reduce (fn [m part]
              (let [[k v] (str/split part #"=" 2)]
                (if (str/blank? k)
                  m
                  (assoc m (keyword (url-decode k)) (url-decode (or v ""))))))
            {}
            (str/split qs #"&"))))

(defn parse-body [req]
  (let [ctype (str/lower-case (str (get-in req [:headers "content-type"] "")))
        raw (when-let [b (:body req)]
              (cond
                (string? b) b
                (bytes? b) (String. ^bytes b "UTF-8")
                :else (slurp b)))]
    (cond
      (str/blank? raw) {}
      (str/includes? ctype "application/x-www-form-urlencoded") (parse-query-params raw)
      :else
      (try
        (let [parsed (json/parse-string raw true)]
          (if (map? parsed) parsed {}))
        (catch Throwable _
          {:__invalid_json true})))))

(defn json-resp [status body]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"
             "Cache-Control" "no-store"}
   :body (json/generate-string body)})

(defn html-resp [status html]
  {:status status
   :headers {"Content-Type" "text/html; charset=utf-8"
             "Cache-Control" "no-store"}
   :body html})

(defn- unauth-message-for-req [method uri]
  (cond
    (and (= method :post) (= uri "/api/knowledge"))
    "Sign in as the workspace owner to capture knowledge notes."

    (and (= method :post) (str/includes? uri "/supersede"))
    "Sign in as the workspace owner to supersede knowledge notes."

    (and (= method :post) (str/includes? uri "/attributions"))
    "Sign in as the workspace owner to credit sources."

    (str/starts-with? uri "/api/knowledge")
    "Sign in as the workspace owner to search knowledge notes."

    (and (= method :post) (re-matches #"^/api/conversations/[^/]*/voice$" uri))
    "Sign in as the workspace owner to start a voice session."

    (str/starts-with? uri "/api/conversations")
    "Sign in as the workspace owner to start a conversation."

    (str/starts-with? uri "/api/voice")
    "Sign in as the workspace owner to start a voice session."

    (str/starts-with? uri "/api/briefing")
    "Sign in as the workspace owner to read your catch-up briefing."

    :else
    "Sign in as the workspace owner to view this workspace."))

(defn- unauth-resp [method uri & [custom-msg]]
  (json-resp 401 {:ok false
                  :error "Unauthenticated"
                  :code "Unauthenticated"
                  :message (or custom-msg (unauth-message-for-req method uri))}))

(defn- service-result->http [res]
  (json-resp (or (:status res) (if (:ok res) 200 400)) res))

(defn- clean-id [s]
  (let [d (url-decode (or s ""))]
    (if (= d "_missing") "" d)))

(defn- handle-api [ds req owner-id]
  (let [method (:request-method req)
        uri (:uri req)
        qparams (parse-query-params (:query-string req))
        body (if (#{:post :put :patch} method) (parse-body req) {})]
    (if (:__invalid_json body)
      (json-resp 400 {:ok false :error "InvalidJson" :code "InvalidJson" :message "Request body must be valid JSON."})
      (cond
        ;; Workspace & Conversations (Slice 01)
        (and (= method :get) (= uri "/api/workspace"))
        (service-result->http (conv/read-workspace ds owner-id tasks/list-tasks))

        (and (= method :get) (= uri "/api/conversations"))
        (json-resp 200 {:ok true :conversations (conv/list-conversations ds owner-id)})

        (and (= method :post) (= uri "/api/conversations"))
        (service-result->http (conv/start-conversation! ds owner-id body))

        (and (= method :get) (re-matches #"^/api/conversations/([^/]+)$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)$" uri)]
          (if-let [c (conv/get-conversation ds owner-id (clean-id cid))]
            (json-resp 200 {:ok true :conversation c :turns (:turns c)})
            (json-resp 404 {:ok false :code "UnknownConversation" :error "UnknownConversation"
                            :message (str "Conversation " (clean-id cid) " was not found for this owner.")})))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]*)/turns$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]*)/turns$" uri)]
          (service-result->http (conv/submit-turn! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/uncertain$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)/uncertain$" uri)]
          (service-result->http (conv/mark-turn-uncertain! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/abort-turn$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)/abort-turn$" uri)]
          (service-result->http (conv/abort-turn! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/compact$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)/compact$" uri)]
          (service-result->http (conv/compact-context! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/acknowledge-hold$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)/acknowledge-hold$" uri)]
          (service-result->http (conv/acknowledge-hold! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/transform$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)/transform$" uri)]
          (service-result->http (voice/transform-modality! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/canvas-edit$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]+)/canvas-edit$" uri)]
          (service-result->http (voice/submit-canvas-edit! ds owner-id (clean-id cid) body)))

        ;; Voice (Slice 02)
        (and (= method :post) (re-matches #"^/api/conversations/([^/]*)/voice$" uri))
        (let [[_ cid] (re-matches #"^/api/conversations/([^/]*)/voice$" uri)]
          (service-result->http (voice/start-voice-session! ds owner-id (clean-id cid))))

        (and (= method :get) (= uri "/api/voice"))
        (json-resp 200 {:ok true :voiceSessions (voice/list-voice-sessions ds owner-id)})

        (and (= method :get) (re-matches #"^/api/voice/([^/]+)$" uri))
        (let [[_ vsid] (re-matches #"^/api/voice/([^/]+)$" uri)]
          (if-let [vs (voice/get-voice-session ds owner-id (clean-id vsid))]
            (json-resp 200 {:ok true :voiceSession vs :turns (:turns vs)})
            (json-resp 404 {:ok false :code "UnknownVoiceSession" :error "UnknownVoiceSession"
                            :message (str "Voice session " (clean-id vsid) " was not found for this owner.")})))

        (and (= method :post) (re-matches #"^/api/voice/([^/]*)/turns$" uri))
        (let [[_ vsid] (re-matches #"^/api/voice/([^/]*)/turns$" uri)]
          (service-result->http (voice/submit-spoken-turn! ds owner-id (clean-id vsid) body)))

        (and (= method :post) (re-matches #"^/api/voice/([^/]*)/interrupt$" uri))
        (let [[_ vsid] (re-matches #"^/api/voice/([^/]*)/interrupt$" uri)]
          (service-result->http (voice/interrupt-voice! ds owner-id (clean-id vsid))))

        (and (= method :post) (re-matches #"^/api/voice/([^/]*)/mute$" uri))
        (let [[_ vsid] (re-matches #"^/api/voice/([^/]*)/mute$" uri)]
          (service-result->http (voice/toggle-mute! ds owner-id (clean-id vsid))))

        (and (= method :post) (re-matches #"^/api/voice/([^/]*)/stop$" uri))
        (let [[_ vsid] (re-matches #"^/api/voice/([^/]*)/stop$" uri)]
          (service-result->http (voice/stop-voice-session! ds owner-id (clean-id vsid) body)))

        ;; Tasks (Slice 01 + UR-04)
        (and (= method :get) (= uri "/api/tasks"))
        (json-resp 200 {:ok true :tasks (tasks/list-tasks ds owner-id)})

        (and (= method :post) (= uri "/api/tasks"))
        (service-result->http (tasks/admit-task! ds owner-id body))

        (and (= method :get) (re-matches #"^/api/tasks/([^/]+)$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)$" uri)]
          (if-let [t (tasks/get-task ds owner-id (clean-id tid))]
            (json-resp 200 {:ok true :task t})
            (json-resp 404 {:ok false :code "UnknownTask" :error "UnknownTask"
                            :message (str "Task " (clean-id tid) " was not found for this owner.")})))

        (and (= method :post) (re-matches #"^/api/tasks/([^/]+)/route$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)/route$" uri)]
          (service-result->http (tasks/attach-routing! ds owner-id (clean-id tid))))

        (and (= method :delete) (re-matches #"^/api/tasks/([^/]+)/route$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)/route$" uri)]
          (service-result->http (tasks/detach-routing! ds owner-id (clean-id tid))))

        (and (= method :post) (re-matches #"^/api/tasks/([^/]+)/progress$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)/progress$" uri)]
          (service-result->http (tasks/record-progress! ds owner-id (clean-id tid) body)))

        (and (= method :post) (re-matches #"^/api/tasks/([^/]+)/cancel$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)/cancel$" uri)]
          (service-result->http (tasks/cancel-task! ds owner-id (clean-id tid))))

        (and (= method :post) (re-matches #"^/api/tasks/([^/]+)/traces$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)/traces$" uri)]
          (service-result->http (tasks/record-trace! ds owner-id (clean-id tid) body)))

        (and (= method :post) (re-matches #"^/api/tasks/([^/]+)/artifacts$" uri))
        (let [[_ tid] (re-matches #"^/api/tasks/([^/]+)/artifacts$" uri)]
          (service-result->http (tasks/save-artifact! ds owner-id (clean-id tid) body)))

        (and (= method :get) (re-matches #"^/api/tasks/([^/]+)/artifacts/(.+)$" uri))
        (let [[_ tid raw-name] (re-matches #"^/api/tasks/([^/]+)/artifacts/(.+)$" uri)
              res (tasks/read-artifact ds owner-id (clean-id tid) (url-decode raw-name))]
          (if (:ok res)
            {:status 200
             :headers {"Content-Type" (:contentType res)
                       "Cache-Control" "no-store"}
             :body (:body res)}
            (service-result->http res)))

        ;; Knowledge & Digital Twin (Slice 03 + Slice 04 + ADR-009 W3C Export)
        (and (= method :get) (= uri "/api/knowledge"))
        (service-result->http (twin/search-knowledge ds owner-id qparams))

        (and (= method :post) (= uri "/api/knowledge"))
        (service-result->http (twin/capture-note! ds owner-id body))

        (and (= method :get) (= uri "/api/knowledge/export"))
        (let [res (twin/export-knowledge ds owner-id (:format qparams))]
          (if (:ok res)
            {:status 200
             :headers {"Content-Type" (:contentType res)
                       "Cache-Control" "no-store"}
             :body (if (:jsonld res)
                     (json/generate-string (:jsonld res))
                     (:body res))}
            (service-result->http res)))

        (and (= method :get) (re-matches #"^/api/knowledge/([^/]+)$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]+)$" uri)]
          (if-let [note (twin/get-note ds owner-id (clean-id nid))]
            (json-resp 200 {:ok true :note note})
            (json-resp 404 {:ok false :code "UnknownNote" :error "UnknownNote"
                            :message (str "Knowledge note " (clean-id nid) " was not found for this owner.")})))

        (and (= method :get) (re-matches #"^/api/knowledge/([^/]+)/history$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]+)/history$" uri)]
          (if-let [hist (twin/get-note-history ds owner-id (clean-id nid))]
            (json-resp 200 hist)
            (json-resp 404 {:ok false :code "UnknownNote" :error "UnknownNote"
                            :message (str "Knowledge note " (clean-id nid) " was not found for this owner.")})))

        (and (= method :post) (re-matches #"^/api/knowledge/([^/]*)/evidence$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]*)/evidence$" uri)]
          (service-result->http (twin/correct-evidence! ds owner-id (clean-id nid) body)))

        (and (= method :post) (re-matches #"^/api/knowledge/([^/]*)/approve$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]*)/approve$" uri)]
          (service-result->http (twin/approve-note! ds owner-id (clean-id nid))))

        (and (= method :post) (re-matches #"^/api/knowledge/([^/]*)/reject$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]*)/reject$" uri)]
          (service-result->http (twin/reject-note! ds owner-id (clean-id nid))))

        (and (= method :post) (re-matches #"^/api/knowledge/([^/]*)/supersede$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]*)/supersede$" uri)]
          (service-result->http (twin/supersede-note! ds owner-id (clean-id nid) body)))

        (and (= method :post) (re-matches #"^/api/knowledge/([^/]*)/attributions$" uri))
        (let [[_ nid] (re-matches #"^/api/knowledge/([^/]*)/attributions$" uri)]
          (service-result->http (twin/attribute-source! ds owner-id (clean-id nid) body)))

        ;; Catch-Me-Up Briefing (Slice 04)
        (and (= method :get) (= uri "/api/briefing"))
        (service-result->http (twin/read-catch-up-briefing ds owner-id qparams))

        ;; Audio Diagnostics (UR-09)
        (and (= method :get) (= uri "/api/diagnostics"))
        (service-result->http (diag/list-diagnostics ds owner-id))

        (and (= method :post) (= uri "/api/diagnostics/filter"))
        (service-result->http (diag/select-filter! ds owner-id (:filterMode body)))

        ;; Owner-scoped Domain Event Audit Log
        (and (= method :get) (= uri "/api/events"))
        (let [rows (db/query ds ["SELECT seq, event_id, owner_id, event_type, aggregate_type, aggregate_id, payload_json, created_at
                                  FROM domain_events WHERE owner_id = ? ORDER BY seq ASC" owner-id])]
          (json-resp 200 {:ok true
                          :events (mapv (fn [r]
                                          {:seq (:seq r)
                                           :eventId (:event_id r)
                                           :ownerId (:owner_id r)
                                           :eventType (:event_type r)
                                           :aggregateType (:aggregate_type r)
                                           :aggregateId (:aggregate_id r)
                                           :payload (json/parse-string (:payload_json r) true)
                                           :createdAt (:created_at r)})
                                          rows)}))

        ;; Multimodal Canvas (Slice 05 / UR-03)
        (and (= method :get) (= uri "/api/canvas"))
        (json-resp 200 {:ok true
                        :canvases (canvas/list-canvases ds owner-id)
                        :message "Loaded canvas history."})

        (and (= method :post) (= uri "/api/canvas"))
        (service-result->http (canvas/transform-reply! ds owner-id body))

        (and (= method :get) (re-matches #"^/api/canvas/([^/]+)$" uri))
        (let [[_ cid] (re-matches #"^/api/canvas/([^/]+)$" uri)]
          (if-let [c (canvas/get-canvas ds owner-id (clean-id cid))]
            (json-resp 200 {:ok true :canvas c :versions (:versions c) :message "Loaded canvas history."})
            (json-resp 404 {:ok false :code "UnknownCanvas" :error "UnknownCanvas"
                            :message (str "Canvas " (clean-id cid) " was not found for this owner.")})))

        (and (= method :post) (re-matches #"^/api/canvas/([^/]*)/edits$" uri))
        (let [[_ cid] (re-matches #"^/api/canvas/([^/]*)/edits$" uri)]
          (service-result->http (canvas/save-canvas-edit! ds owner-id (clean-id cid) body)))

        (and (= method :post) (re-matches #"^/api/canvas/([^/]*)/promote$" uri))
        (let [[_ cid] (re-matches #"^/api/canvas/([^/]*)/promote$" uri)]
          (service-result->http (canvas/promote-canvas-insight! ds owner-id (clean-id cid) body)))

        :else
        (json-resp 404 {:ok false :error "NotFound" :code "NotFound" :message "Endpoint not found."})))))

(defn- handle-page [ds req auth-res]
  (let [uri (:uri req)
        authenticated? (:authenticated? auth-res)
        owner-id (:owner-id auth-res)
        qparams (parse-query-params (:query-string req))]
    (case uri
      "/"
      (let [ws (when authenticated? (conv/read-workspace ds owner-id tasks/list-tasks))]
        (html-resp 200
                   (ui/render-workspace-page
                     {:authenticated? authenticated?
                      :owner-id owner-id
                      :conversations (or (:conversations ws) [])
                      :tasks (or (:tasks ws) [])})))

      "/voice"
      (let [convs (when authenticated? (conv/list-conversations ds owner-id))
            vss (when authenticated? (voice/list-voice-sessions ds owner-id))]
        (html-resp 200
                   (ui/render-voice-page
                     {:authenticated? authenticated?
                      :owner-id owner-id
                      :conversations (or convs [])
                      :voice-sessions (or vss [])})))

      "/knowledge"
      (let [kn (when authenticated? (twin/search-knowledge ds owner-id qparams))]
        (html-resp 200
                   (ui/render-knowledge-page
                     {:authenticated? authenticated?
                      :owner-id owner-id
                      :notes (or (:notes kn) [])
                      :topics (or (:topics kn) [])})))

      "/briefing"
      (let [br (when authenticated? (twin/read-catch-up-briefing ds owner-id qparams))]
        (html-resp 200
                   (ui/render-briefing-page
                     {:authenticated? authenticated?
                      :owner-id owner-id
                      :briefing (when (:ok br) br)})))

      "/canvas"
      (let [convs (when authenticated? (conv/list-conversations ds owner-id))
            cs (when authenticated? (canvas/list-canvases ds owner-id))]
        (html-resp 200
                   (ui/render-canvas-page
                     {:authenticated? authenticated?
                      :owner-id owner-id
                      :conversations (or convs [])
                      :canvases (or cs [])})))

      "/diagnostics"
      (let [d (when authenticated? (diag/list-diagnostics ds owner-id))]
        (html-resp 200
                   (ui/render-diagnostics-page
                     {:authenticated? authenticated?
                      :owner-id owner-id
                      :filter-mode (:filterMode d)
                      :diagnostics (:diagnostics d)})))

      (html-resp 404 "Not Found"))))

(defn handler [ds]
  (fn [req]
    (try
      (let [uri (:uri req)
            method (:request-method req)
            headers (:headers req)
            x-owner (get headers "x-owner")
            accept (str/lower-case (str (get headers "accept" "")))]
        (cond
          (and (= method :get) (#{"/health" "/healthz"} uri))
          (json-resp 200 {:ok true :service "kipina"})

          (str/starts-with? uri "/api/")
          (let [auth-res (auth/authenticate req)]
            (if-not (:authenticated? auth-res)
              (unauth-resp method uri (when (:spoofed? auth-res) (:message auth-res)))
              (handle-api ds req (:owner-id auth-res))))

          ;; UI routes: always reject spoofed X-Owner or explicit JSON request without auth with 401
          :else
          (let [auth-res (auth/authenticate req)]
            (cond
              (and (not (str/blank? x-owner)) (not (:authenticated? auth-res)))
              (unauth-resp method uri "Spoofed X-Owner header is not accepted.")

              (and (str/includes? accept "application/json")
                   (not (str/includes? accept "text/html"))
                   (not (:authenticated? auth-res)))
              (unauth-resp method uri)

              :else
              (handle-page ds req auth-res)))))
      (catch clojure.lang.ExceptionInfo ex
        (let [d (ex-data ex)]
          (json-resp (or (:status d) 400)
                     {:ok false
                      :code (name (or (:code d) :BadRequest))
                      :error (name (or (:code d) :BadRequest))
                      :message (.getMessage ex)
                      :errors (:errors d)})))
      (catch Throwable t
        (json-resp 500 {:ok false
                        :code "InternalError"
                        :error "InternalError"
                        :message "Unexpected internal error."})))))
