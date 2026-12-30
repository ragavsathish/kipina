(ns kipina.server
  (:require [clojure.string :as str]
            [kipina.agent :as agent]
            [kipina.auth :as auth]
            [kipina.canvas :as canvas]
            [kipina.db :as db]
            [kipina.events :as events]
            [kipina.http :as http]
            [kipina.knowledge :as knowledge]
            [kipina.mattermost :as mm]
            [kipina.mattermost-routes :as mm-routes]
            [kipina.mcp-apps :as mcp-apps]
            [kipina.oauth :as oauth]
            [kipina.tasks :as tasks]
            [kipina.turns :as turns]
            [kipina.ui :as ui]
            [kipina.voice-routes :as voice-routes]
            [kipina.voice-stream :as voice-stream]
            [kipina.whatsapp :as wa]
            [kipina.whatsapp-routes :as wa-routes]
            [org.httpkit.server :as http-kit]
            [reitit.ring :as ring])
  (:import [java.util UUID]))

(defn- body [r]
  (or (http/parse-json-map (http/read-body-string r)) {}))

(defn- owned [owner table id]
  (first (db/query (str "SELECT * FROM " table " WHERE id=? AND owner=?") id owner)))

(defn- turns-for [id]
  (db/query "SELECT role,content FROM turns WHERE conversation_id=? ORDER BY id" id))

(defn- html-response [resource-path]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body (ui/render-html resource-path)})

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
        (= uri "/oauth/authorize")
        "Sign in through Tailscale to authorize access to chat."
        (and (re-matches #"/api/conversations/[^/]+/voice" uri) (= method :post))
        "Sign in as the workspace owner to start a voice session."
        :else "Authentication required. Sign in through Tailscale or provide a valid Bearer token.")))

(defn- wrap-auth-policy [handler auth-mode]
  (case auth-mode
    :owner
    (fn [req]
      (if-let [owner (auth/owner req)]
        (handler (assoc req :owner owner))
        (http/json-response 401 {:error (unauthenticated-message (:uri req) (:request-method req))})))

    :mattermost
    (fn [req]
      (let [payload (mm-routes/parse-payload req)]
        (if (mm/authorized? req payload)
          (handler (assoc req :parsed-payload payload))
          (http/json-response 401 {:error "Mattermost bridge authentication failed. Supply a valid Mattermost bot or webhook token."}))))

    :whatsapp-hmac
    (fn [req]
      (let [raw-bytes (http/read-body-bytes req)]
        (if (and (bytes? raw-bytes) (wa/valid-hmac? req raw-bytes))
          (handler (assoc req :raw-body raw-bytes))
          (http/json-response 401 {:error "WhatsApp webhook authentication failed. Supply a valid X-Kipina-WhatsApp-Signature HMAC-SHA256 header."}))))

    handler))

(def ^:private auth-middleware
  {:name ::auth-policy
   :compile (fn [route-data _opts]
              (when-let [mode (:auth route-data)]
                (fn [handler]
                  (wrap-auth-policy handler mode))))})

(defn- handle-conversation-create [req]
  (let [owner (:owner req)
        p (body req)
        id (str (UUID/randomUUID))]
    (db/exec! "INSERT INTO conversations(id,owner,title) VALUES(?,?,?)" id owner (or (:title p) "Conversation"))
    (http/json-response 201 {:id id :title (:title p) :turns []})))

(defn- handle-workspace [req]
  (let [owner (:owner req)]
    (http/json-response 200
                        {:conversations (mapv #(assoc % :turns (turns-for (:id %)))
                                              (db/query "SELECT * FROM conversations WHERE owner=? ORDER BY rowid" owner))
                         :tasks (db/query "SELECT * FROM tasks WHERE owner=? ORDER BY rowid" owner)})))

(defn- handle-conversation-get [req]
  (let [owner (:owner req)
        id (get-in req [:path-params :id])]
    (if-let [c (owned owner "conversations" id)]
      (http/json-response 200 (assoc c :turns (turns-for id)))
      (http/json-response 404 {:error "Conversation was not found for this owner."}))))

(defn- handle-conversation-turn [req]
  (let [owner (:owner req)
        id (get-in req [:path-params :id])
        p (body req)
        msg (or (:message p) (:content p) "")]
    (if (nil? (owned owner "conversations" id))
      (http/json-response 404 {:error "Conversation was not found for this owner." :offers ["StartConversation"]})
      (let [res (turns/run-turn! {:owner owner
                                  :conversation-id id
                                  :message msg
                                  :modality "text"
                                  :presentation-summary "Generated by Pi during text turn"})]
        (if (:ok res)
          (http/json-response 200
                              (cond-> {:id id
                                       :turns (turns-for id)
                                       :reply (:reply res)
                                       :message (str "Recorded turn in conversation " id ".")}
                                (:provider res) (assoc :provider (:provider res))
                                (:model res) (assoc :model (:model res))
                                (:canvas res) (assoc :canvas (:canvas res)
                                                     :presentation (:presentation res))))
          (http/json-response (:status res) (:body res)))))))

(defn- handle-task-admit [req]
  (let [x (tasks/admit! (:owner req) (body req))]
    (http/json-response (:status x) (:body x))))

(defn- handle-task-get [req]
  (let [id (get-in req [:path-params :id])]
    (if-let [t (owned (:owner req) "tasks" id)]
      (http/json-response 200 t)
      (http/json-response 404 {:error "Task was not found for this owner."}))))

(defn- handle-task-audit [req]
  (let [id (get-in req [:path-params :id])]
    (if (owned (:owner req) "tasks" id)
      (http/json-response 200 {:audit (db/query "SELECT phase,data FROM audit WHERE task_id=? ORDER BY id" id)})
      (http/json-response 404 {:error "Task was not found for this owner."}))))

(defn- handle-task-cancel [req]
  (let [id (get-in req [:path-params :id])]
    (if-let [t (owned (:owner req) "tasks" id)]
      (let [x (tasks/cancel! t)]
        (http/json-response (:status x) (:body x)))
      (http/json-response 404 {:error "Task was not found for this owner."}))))

(defn- handle-knowledge-create [req]
  (let [x (knowledge/create! (:owner req) (body req))]
    (http/json-response (:status x) (:body x))))

(defn- handle-knowledge-list [req]
  (http/json-response 200 {:notes (knowledge/list-notes (:owner req) (http/parse-query-map req))}))

(defn- handle-knowledge-get [req]
  (if-let [n (knowledge/get-note (:owner req) (get-in req [:path-params :id]))]
    (http/json-response 200 n)
    (http/json-response 404 {:error "Knowledge note was not found for this owner."})))

(defn- handle-knowledge-transition [status]
  (fn [req]
    (if-let [n (knowledge/transition! (:owner req) (get-in req [:path-params :id]) status)]
      (http/json-response 200 n)
      (http/json-response 404 {:error "Knowledge note was not found for this owner."}))))

(defn- handle-canvas-list [req]
  (let [res (canvas/list-canvases (:owner req))]
    (http/json-response (:status res) (:body res))))

(defn- handle-canvas-create [req]
  (let [res (canvas/create! (:owner req) (body req))]
    (http/json-response (:status res) (:body res))))

(defn- handle-canvas-get [req]
  (let [res (canvas/get-canvas (:owner req) (get-in req [:path-params :id]))]
    (http/json-response (:status res) (:body res))))

(defn- handle-canvas-edit [req]
  (let [res (canvas/save-edit! (:owner req) (get-in req [:path-params :id]) (body req))]
    (http/json-response (:status res) (:body res))))

(defn- handle-canvas-promote [req]
  (let [res (canvas/promote! (:owner req) (get-in req [:path-params :id]) (body req))]
    (http/json-response (:status res) (:body res))))

(defn- handle-mcp-resource [req]
  (let [res (mcp-apps/resource req)]
    (if (string? (:body res))
      res
      (http/json-response (:status res) (:body res)))))

(defn- handle-asset [req]
  (or (ui/asset (:uri req))
      (http/json-response 404 {:error "Requested asset was not found."})))

(defn- not-found-handler [_req]
  (http/json-response 404 {:error "Requested route or method was not found. Check the API endpoint path and HTTP method."}))

(def ^:private routes
  [["/health" {:auth :public :get (fn [_] (http/json-response 200 {:ok true}))}]
   ["/" {:auth :public :get (fn [_] (html-response "public/voice.html"))}]
   ["/voice" {:auth :public :get (fn [_] (html-response "public/voice.html"))}]
   ["/canvas" {:auth :public :get (fn [_] (html-response "public/canvas.html"))}]
   ["/knowledge" {:auth :public :get (fn [_] (html-response "public/knowledge.html"))}]
   ["/assets/:file" {:auth :public :get handle-asset}]

   ["/oauth"
    ["/authorize" {:auth :owner :get oauth/authorize}]
    ["/token" {:auth :public :post oauth/token}]]

   ["/api"
    ["/v4/user" {:auth :public :get oauth/user-info}]
    ["/events" {:auth :owner :get events/sse-handler}]
    ["/agent/status" {:auth :owner :get (fn [_] (http/json-response 200 (agent/status)))}]
    ["/workspace" {:auth :owner :get handle-workspace}]

    ["/mcp-apps" {:auth :owner :get (fn [_] (let [res (mcp-apps/list-apps)]
                                              (http/json-response (:status res) (:body res))))}]
    ["/mcp-apps/resource" {:auth :owner :get handle-mcp-resource}]

    ["/conversations" {:auth :owner :post handle-conversation-create}]
    ["/conversations/:id" {:auth :owner :get handle-conversation-get}]
    ["/conversations/:id/turns" {:auth :owner :post handle-conversation-turn}]
    ["/conversations/:id/voice" {:auth :owner :post #(voice-routes/start-session (:owner %) (get-in % [:path-params :id]) (body %))}]

    ["/voice/features" {:auth :owner :get (fn [_] (voice-routes/features))}]
    ["/voice/diagnostics" {:auth :owner :get #(voice-routes/diagnostics (:owner %))}]
    ["/voice/stream" {:auth :owner :get #(voice-stream/handle % (:owner %))}]
    ["/voice/transcribe" {:auth :owner :post #(voice-routes/transcribe % (:owner %))}]
    ["/voice/speech" {:auth :owner :post #(voice-routes/speech (body %))}]
    ["/voice/:id" {:auth :owner :get #(voice-routes/read-session (:owner %) (get-in % [:path-params :id]))}]
    ["/voice/:id/turns" {:auth :owner :post #(voice-routes/spoken (:owner %) (get-in % [:path-params :id]) (body %))}]
    ["/voice/:id/stop" {:auth :owner :post #(voice-routes/stop-session (:owner %) (get-in % [:path-params :id]) (body %))}]
    ["/voice/:id/barge-in" {:auth :owner :post #(voice-routes/barge-in (:owner %) (get-in % [:path-params :id]))}]

    ["/canvas" {:auth :owner :get handle-canvas-list :post handle-canvas-create}]
    ["/canvas/:id" {:auth :owner :get handle-canvas-get}]
    ["/canvas/:id/edits" {:auth :owner :post handle-canvas-edit}]
    ["/canvas/:id/promote" {:auth :owner :post handle-canvas-promote}]

    ["/knowledge" {:auth :owner :get handle-knowledge-list :post handle-knowledge-create}]
    ["/knowledge/:id" {:auth :owner :get handle-knowledge-get}]
    ["/knowledge/:id/approve" {:auth :owner :post (handle-knowledge-transition "confirmed")}]
    ["/knowledge/:id/reject" {:auth :owner :post (handle-knowledge-transition "rejected")}]

    ["/tasks" {:auth :owner :post handle-task-admit}]
    ["/tasks/:id" {:auth :owner :get handle-task-get}]
    ["/tasks/:id/audit" {:auth :owner :get handle-task-audit}]
    ["/tasks/:id/cancel" {:auth :owner :post handle-task-cancel}]

    ["/bridge/mattermost/status" {:auth :owner :get mm-routes/status}]
    ["/bridge/mattermost/action" {:auth :mattermost :post mm-routes/handle-action}]
    ["/bridge/mattermost/message" {:auth :mattermost :post mm-routes/handle-message}]

    ["/bridge/whatsapp/status" {:auth :owner :get wa-routes/status}]
    ["/bridge/whatsapp/qr" {:auth :owner :get wa-routes/qr}]
    ["/bridge/whatsapp/routes" {:auth :owner :get wa-routes/list-routes :post wa-routes/create-route}]
    ["/bridge/whatsapp/routes/:id" {:auth :owner :delete wa-routes/delete-route}]
    ["/bridge/whatsapp/drafts" {:auth :owner :get wa-routes/list-drafts}]
    ["/bridge/whatsapp/send" {:auth :owner :post wa-routes/send-message}]
    ["/bridge/whatsapp/inbound" {:auth :whatsapp-hmac :post wa-routes/inbound}]
    ["/bridge/whatsapp/action" {:auth :mattermost :post wa-routes/action}]]])

(defn init-subscribers! []
  (events/register-sse-subscribers!)
  (mm/register-subscribers!))

(def handler
  (ring/ring-handler
   (ring/router routes {:conflicts nil
                        :data {:middleware [auth-middleware]}})
   (ring/create-default-handler
    {:not-found not-found-handler
     :method-not-allowed not-found-handler
     :not-acceptable not-found-handler})))

(defn route [r]
  (handler r))

(init-subscribers!)

(defn start! [port]
  (init-subscribers!)
  (http-kit/run-server handler {:port port}))
