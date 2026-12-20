(ns kipina.server (:require [org.httpkit.server :as http] [cheshire.core :as j] [clojure.string :as str] [kipina.agent :as agent] [kipina.auth :as auth] [kipina.db :as db] [kipina.tasks :as tasks] [kipina.ui :as ui] [kipina.voice-ui :as voice-ui] [kipina.voice-routes :as voice-routes] [kipina.voice-stream :as voice-stream] [kipina.knowledge :as knowledge] [kipina.knowledge-ui :as knowledge-ui] [kipina.canvas :as canvas] [kipina.canvas-ui :as canvas-ui] [kipina.mcp-apps :as mcp-apps] [kipina.mattermost-routes :as mm-routes]) (:import [java.util UUID]))
(defn response [status value] {:status status :headers {"Content-Type" "application/json"} :body (j/generate-string value)})
(defn body [r] (if (:body r) (j/parse-string (slurp (:body r)) true) {}))
(defn owned [owner table id] (first (db/query (str "SELECT * FROM " table " WHERE id=? AND owner=?") id owner)))
(defn turns [id] (db/query "SELECT role,content FROM turns WHERE conversation_id=? ORDER BY id" id))

(defn- persist-conversation-turns! [id msg reply]
  (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)" id "owner" msg)
  (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)" id "assistant" reply))

(defn- handle-agent-turn [id msg]
  (let [history (db/recent-turns id 16)
        res (agent/reply! {:conversationId id
                           :modality "text"
                           :history history
                           :message msg
                           :contextId nil})]
    (if (:ok res)
      (do (persist-conversation-turns! id msg (:reply res))
          (response 200 {:id id
                         :turns (turns id)
                         :reply (:reply res)
                         :provider (:provider res)
                         :model (:model res)
                         :message (str "Recorded turn in conversation " id ".")}))
      (response 503 (select-keys res [:error :runtime :guidance])))))

(defn- handle-offline-turn [id msg]
  (persist-conversation-turns! id msg (str "I recorded your message: " (subs msg 0 (min 450 (count msg)))))
  (response 200 {:id id :turns (turns id) :message (str "Recorded turn in conversation " id ".")}))

(defn- handle-conversation-turn [owner id p]
  (let [msg (str/trim (or (:message p) (:content p) ""))]
    (cond
      (nil? (owned owner "conversations" id))
      (response 404 {:error "Conversation not found" :offers ["StartConversation"]})
      (empty? msg)
      (response 400 {:error "Enter a nonempty message before sending."})
      (agent/configured?)
      (handle-agent-turn id msg)
      :else
      (handle-offline-turn id msg))))

(defn conversation [r owner p]
  (let [uri (:uri r) method (:request-method r)
        turn-match (re-matches #"/api/conversations/([^/]+)/turns" uri)]
    (cond
      (and (= method :post) (= uri "/api/conversations"))
      (let [id (str (UUID/randomUUID))]
        (db/exec! "INSERT INTO conversations(id,owner,title) VALUES(?,?,?)" id owner (or (:title p) "Conversation"))
        (response 201 {:id id :title (:title p) :turns []}))
      (= uri "/api/workspace")
      (response 200 {:conversations (mapv #(assoc % :turns (turns (:id %))) (db/query "SELECT * FROM conversations WHERE owner=? ORDER BY rowid" owner))
                     :tasks (db/query "SELECT * FROM tasks WHERE owner=? ORDER BY rowid" owner)})
      turn-match
      (handle-conversation-turn owner (second turn-match) p)
      (re-matches #"/api/conversations/[^/]+" uri)
      (let [id (last (str/split uri #"/")) c (owned owner "conversations" id)]
        (if c (response 200 (assoc c :turns (turns id))) (response 404 {:error "Not found"})))
      :else nil)))
(defn task-route [r owner p]
  (let [uri (:uri r)]
    (cond (= uri "/api/tasks") (let [x (tasks/admit! owner p)] (response (:status x) (:body x)))
          (re-matches #"/api/tasks/[^/]+/audit" uri) (let [id (nth (str/split uri #"/") 3) t (owned owner "tasks" id)] (if t (response 200 {:audit (db/query "SELECT phase,data FROM audit WHERE task_id=? ORDER BY id" id)}) (response 404 {:error "Not found"})))
          (re-matches #"/api/tasks/[^/]+/cancel" uri) (let [id (nth (str/split uri #"/") 3) t (owned owner "tasks" id)] (if t (let [x (tasks/cancel! t)] (response (:status x) (:body x))) (response 404 {:error "Not found"})))
          (re-matches #"/api/tasks/[^/]+" uri) (let [id (last (str/split uri #"/")) t (owned owner "tasks" id)] (if t (response 200 t) (response 404 {:error "Not found"})))
          :else nil)))
(defn- query-filters [r]
  (if (seq (:query-params r))
    (into {} (map (fn [[k v]] [(keyword (name k)) v]) (:query-params r)))
    (reduce (fn [result part]
              (let [[key value] (str/split part #"=" 2)]
                (if key
                  (assoc result (keyword (java.net.URLDecoder/decode key "UTF-8"))
                         (java.net.URLDecoder/decode (or value "") "UTF-8"))
                  result)))
            {} (str/split (or (:query-string r) "") #"&"))))
(defn- knowledge-list-route [r owner]
  (response 200 {:notes (knowledge/list-notes owner (query-filters r))}))

(defn- knowledge-item-route [owner method match]
  (let [id (second match) action (nth match 2)]
    (cond
      (and (= method :get) (nil? action))
      (if-let [n (knowledge/get-note owner id)] (response 200 n)
              (response 404 {:error "Knowledge note was not found for this owner."}))
      (and (= method :post) action)
      (let [status (if (= action "approve") "confirmed" "rejected")]
        (if-let [n (knowledge/transition! owner id status)] (response 200 n)
                (response 404 {:error "Knowledge note was not found for this owner."})))
      :else nil)))

(defn- knowledge-route [r owner p]
  (let [uri (:uri r) method (:request-method r)
        match (re-matches #"/api/knowledge/([^/]+)(?:/(approve|reject))?" uri)]
    (cond
      (= uri "/api/knowledge")
      (case method
        :post (let [x (knowledge/create! owner p)] (response (:status x) (:body x)))
        :get (knowledge-list-route r owner)
        nil)
      match (knowledge-item-route owner method match)
      :else nil)))
(defn- canvas-item-route [owner method match p]
  (let [[_ id action] match
        res (cond
              (and (= method :get) (nil? action)) (canvas/get-canvas owner id)
              (and (= method :post) (= action "edits")) (canvas/save-edit! owner id p)
              (and (= method :post) (= action "promote")) (canvas/promote! owner id p)
              :else nil)]
    (when res (response (:status res) (:body res)))))

(defn- canvas-route [r owner p]
  (let [uri (:uri r) method (:request-method r)
        match (re-matches #"/api/canvas/([^/]+)(?:/(edits|promote))?" uri)]
    (cond
      (= uri "/api/canvas")
      (case method
        :get (let [res (canvas/list-canvases owner)] (response (:status res) (:body res)))
        :post (let [res (canvas/create! owner p)] (response (:status res) (:body res)))
        nil)
      match (canvas-item-route owner method match p)
      :else nil)))

(defn- mcp-apps-route [r]
  (when (= :get (:request-method r))
    (case (:uri r)
      "/api/mcp-apps"
      (let [res (mcp-apps/list-apps)] (response (:status res) (:body res)))
      "/api/mcp-apps/resource"
      (let [res (mcp-apps/resource r)]
        (if (string? (:body res)) res (response (:status res) (:body res))))
      nil)))

(defn- static-route [uri]
  (or (ui/asset uri)
      (case uri
        "/health" (response 200 {:ok true})
        "/" {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body (ui/page)}
        "/voice" {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body (voice-ui/page)}
        "/voice/deck-widget.js" {:status 200 :headers {"Content-Type" "application/javascript"} :body (voice-ui/widget)}
        "/knowledge" {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body (knowledge-ui/page)}
        "/canvas" {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body (canvas-ui/page)}
        nil)))
(defn- voice-json-route [r p]
  (when (= :post (:request-method r))
    (case (:uri r)
      "/api/voice/offer" (voice-routes/offer r p)
      "/api/voice/speech" (voice-routes/speech p)
      nil)))

(defn- voice-direct-route [r owner]
  (let [uri (:uri r)
        method (:request-method r)]
    (cond
      (and (= uri "/api/voice/transcribe") (= method :post)) (voice-routes/transcribe r owner)
      (and (= uri "/api/voice/features") (= method :get)) (voice-routes/features)
      (and (= uri "/api/voice/diagnostics") (= method :get)) (voice-routes/diagnostics owner)
      (and (= uri "/api/voice/stream") (= method :get)) (voice-stream/handle r owner)
      :else nil)))

(defn- agent-route [r]
  (when (and (= (:uri r) "/api/agent/status") (= (:request-method r) :get))
    (response 200 (agent/status))))

(defn- api-route [r owner]
  (or (agent-route r)
      (mm-routes/status-route r)
      (voice-direct-route r owner)
      (mcp-apps-route r)
      (let [p (body r)]
        (or (canvas-route r owner p)
            (knowledge-route r owner p)
            (voice-json-route r p)
            (conversation r owner p)
            (voice-routes/handle r owner p)
            (task-route r owner p)
            (response 404 {:error "Not found"})))))

(defn- canvas-unauth-message [uri method]
  (cond
    (and (= uri "/api/canvas") (= method :post))
    "Sign in as the workspace owner to transform replies."
    (and (re-matches #"/api/canvas/[^/]+/edits" uri) (= method :post))
    "Sign in as the workspace owner to edit canvases."
    (and (re-matches #"/api/canvas/[^/]+/promote" uri) (= method :post))
    "Sign in as the workspace owner to capture insights."
    (str/starts-with? uri "/api/canvas")
    "Sign in as the workspace owner to view canvases."
    (str/starts-with? uri "/api/mcp-apps")
    "Sign in as the workspace owner to access MCP Apps."
    :else nil))

(defn- unauthenticated-message [uri method]
  (or (canvas-unauth-message uri method)
      (cond
        (and (str/starts-with? uri "/api/knowledge") (= method :post))
        "Sign in as the workspace owner to capture knowledge notes."
        (str/starts-with? uri "/api/knowledge")
        "Sign in as the workspace owner to search knowledge notes."
        (= uri "/api/bridge/mattermost/status")
        "Sign in as the workspace owner to view Mattermost bridge status."
        (= uri "/api/voice/diagnostics")
        "Sign in as the workspace owner to view audio diagnostics."
        (and (re-matches #"/api/conversations/[^/]+/voice" uri) (= method :post))
        "Sign in as the workspace owner to start a voice session."
        :else "Unauthenticated")))

(defn- unauthenticated [request]
  (response 401 {:error (unauthenticated-message (:uri request) (:request-method request))}))

(defn route [r]
  (let [uri (:uri r)]
    (or (static-route uri)
        (when (and (= uri "/api/voice/offer") (= :post (:request-method r)))
          (voice-routes/offer r (body r)))
        (mm-routes/bridge-post-route r #(body r))
        (if-let [owner (auth/owner r)]
          (api-route r owner)
          (if (str/starts-with? uri "/api/")
            (unauthenticated r)
            (response 404 {:error "Not found"}))))))
(defn start! [port] (http/run-server route {:port port}))
