(ns kipina.mattermost-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.agent :as agent]
            [kipina.canvas :as canvas]
            [kipina.db :as db]
            [kipina.mattermost :as mm]
            [kipina.server :as server])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.io ByteArrayInputStream File]
           [java.net InetSocketAddress URLEncoder]
           [java.sql DriverManager]))

(def ^:private mm-secret "mm-bridge-test-secret")
(def ^:private pi-secret "pi-agent-test-secret")

(defn- req [method uri headers body-bytes]
  {:request-method method
   :uri uri
   :remote-addr "127.0.0.1"
   :headers headers
   :body (when body-bytes (ByteArrayInputStream. ^bytes body-bytes))})

(defn- json-bytes [payload]
  (.getBytes (json/generate-string payload) "UTF-8"))

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- owner-headers [owner]
  {"tailscale-user-login" owner "content-type" "application/json"})

(defn- post-owner [owner uri payload]
  (server/route (req :post uri (owner-headers owner) (json-bytes payload))))

(defn- post-raw [uri headers payload]
  (server/route (req :post uri (assoc headers "content-type" "application/json") (json-bytes payload))))

(defn- send-exchange! [^HttpExchange exchange status payload]
  (let [bytes (json-bytes payload)]
    (.add (.getResponseHeaders exchange) "Content-Type" "application/json")
    (.sendResponseHeaders exchange status (alength bytes))
    (with-open [out (.getResponseBody exchange)]
      (.write out bytes))))

(defn- read-exchange-json [^HttpExchange exchange]
  (let [raw (slurp (.getRequestBody exchange))]
    (if (str/blank? raw) {} (json/parse-string raw true))))

(defn- init-test-schema! [conn]
  (doseq [sql ["CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)"
               "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')"
               "CREATE TABLE IF NOT EXISTS voice_sessions(id TEXT PRIMARY KEY,owner TEXT,conversation_id TEXT,context_id TEXT,input_filter TEXT DEFAULT 'voxlock',started_at_ms INTEGER DEFAULT 0,state TEXT,stop_reason TEXT,offer_token TEXT)"
               "CREATE TABLE IF NOT EXISTS audio_diagnostics(id TEXT PRIMARY KEY,owner TEXT NOT NULL,voice_session_id TEXT NOT NULL,input_filter TEXT NOT NULL,duration_ms INTEGER NOT NULL,dropped_chunks INTEGER NOT NULL,latency_ms REAL,suppression_db REAL,created_at INTEGER NOT NULL)"
               "CREATE TABLE IF NOT EXISTS knowledge_notes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,title TEXT NOT NULL,summary TEXT NOT NULL,topics TEXT NOT NULL,person TEXT,source_conversation_id TEXT,source_canvas_id TEXT,status TEXT NOT NULL DEFAULT 'proposed',created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
               "CREATE TABLE IF NOT EXISTS canvases(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,conversation_id TEXT,modality TEXT NOT NULL,resource_uri TEXT NOT NULL,title TEXT NOT NULL,current_version INTEGER NOT NULL,created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
               "CREATE TABLE IF NOT EXISTS canvas_versions(id INTEGER PRIMARY KEY AUTOINCREMENT,canvas_id TEXT NOT NULL,version INTEGER NOT NULL,content TEXT NOT NULL,summary TEXT,created_at TEXT NOT NULL,UNIQUE(canvas_id,version))"
               "CREATE TABLE IF NOT EXISTS domain_events(id INTEGER PRIMARY KEY AUTOINCREMENT,owner_id TEXT NOT NULL,aggregate_id TEXT NOT NULL,event_type TEXT NOT NULL,payload TEXT NOT NULL,created_at TEXT NOT NULL)"]]
    (with-open [st (.createStatement conn)]
      (.execute st sql))))

(defn- with-temp-db [f]
  (let [tmp (File/createTempFile "kipina-mm-test-" ".sqlite")
        prev @db/conn]
    (try
      (let [conn (DriverManager/getConnection (str "jdbc:sqlite:" (.getAbsolutePath tmp)))]
        (reset! db/conn conn)
        (init-test-schema! conn)
        (try
          (f)
          (finally
            (.close conn)
            (reset! db/conn prev))))
      (finally
        (.delete tmp)))))

(defn- with-http-server [handler-fn f]
  (let [srv (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        port (.getPort (.getAddress srv))]
    (.createContext srv "/"
                    (reify HttpHandler
                      (handle [_ exchange]
                        (handler-fn exchange))))
    (.start srv)
    (try
      (f (str "http://127.0.0.1:" port))
      (finally
        (.stop srv 0)))))

(defn- record-mm-handler [calls]
  (fn [^HttpExchange exchange]
    (let [method (.getRequestMethod exchange)
          path (.getPath (.getRequestURI exchange))
          auth (.getFirst (.getRequestHeaders exchange) "Authorization")
          body (when (not= "GET" method) (read-exchange-json exchange))]
      (swap! calls conj {:method method :path path :auth auth :body body})
      (cond
        (= path "/api/v4/system/ping") (send-exchange! exchange 200 {:status "OK"})
        (= method "POST") (send-exchange! exchange 201 {:id "post-created"})
        (= method "PUT") (send-exchange! exchange 200 {:id (last (str/split path #"/"))})
        :else (send-exchange! exchange 404 {:error "not found"})))))

(defn- with-mm-mock [calls f]
  (with-http-server (record-mm-handler calls)
    (fn [url]
      (binding [mm/*mm-url* url
                mm/*mm-public-url* "https://chat.example.test/kipina"
                mm/*mm-token* mm-secret
                mm/*mm-channel-id* "chan-kipina"]
        (f url)))))

(defn- assert-no-workspace-ui [body]
  (is (not (str/includes? body "workspace.js")))
  (is (not (str/includes? body "submitTurn")))
  (is (not (str/includes? body ">Workspace<"))))

(defn- assert-four-nav-labels [body]
  (is (every? #(str/includes? body %)
              ["<span>Voice</span>" "<span>Canvas</span>" "<span>Knowledge</span>" "<span>Chat</span>"])))

(defn- assert-page-nav [path]
  (let [resp (server/route (req :get path {} nil))
        body (:body resp)]
    (is (= 200 (:status resp)))
    (assert-no-workspace-ui body)
    (assert-four-nav-labels body)
    body))

(deftest root-and-nav-follow-adr-011
  (testing "unconfigured Chat nav renders disabled span across all pages"
    (binding [mm/*mm-url* nil mm/*mm-public-url* nil mm/*mm-token* nil]
      (let [root (assert-page-nav "/")
            voice (assert-page-nav "/voice")]
        (is (= voice root))
        (doseq [path ["/" "/voice" "/canvas" "/knowledge"]]
          (is (str/includes? (:body (server/route (req :get path {} nil))) "aria-disabled=\"true\""))))))

  (testing "configured public URL renders external Chat link and rejects javascript URL"
    (binding [mm/*mm-url* "http://127.0.0.1:8065"
              mm/*mm-public-url* "https://chat.example.test/team?a=1&b=2"]
      (doseq [path ["/" "/voice" "/canvas" "/knowledge"]]
        (let [body (assert-page-nav path)]
          (is (str/includes? body "href=\"https://chat.example.test/team?a=1&amp;b=2\""))
          (is (str/includes? body "target=\"_blank\" rel=\"noopener noreferrer\"")))))
    (binding [mm/*mm-url* nil mm/*mm-public-url* "javascript:alert(1)"]
      (is (nil? (mm/chat-url))))))

(deftest mattermost-status-auth-and-no-secret-leak
  (testing "unauthenticated status request returns 401"
    (is (= 401 (:status (server/route (req :get "/api/bridge/mattermost/status" {} nil))))))

  (testing "unconfigured status returns false flags and nil chatUrl"
    (binding [mm/*mm-url* nil mm/*mm-public-url* nil mm/*mm-token* nil]
      (let [resp (server/route (req :get "/api/bridge/mattermost/status" (owner-headers "alice") nil))]
        (is (= 200 (:status resp)))
        (is (= {:configured false :connected false :chatUrl nil} (parse-json resp))))))

  (testing "configured status reports connected and never leaks bot token"
    (let [calls (atom [])]
      (with-mm-mock calls
        (fn [_]
          (let [resp (server/route (req :get "/api/bridge/mattermost/status" (owner-headers "alice") nil))
                body (parse-json resp)]
            (is (= 200 (:status resp)))
            (is (= {:configured true :connected true :chatUrl "https://chat.example.test/kipina"} body))
            (is (not (str/includes? (:body resp) mm-secret))))))))

  (testing "configured unreachable server reports connected false"
    (binding [mm/*mm-url* "http://127.0.0.1:1" mm/*mm-public-url* nil mm/*mm-token* mm-secret]
      (let [body (parse-json (server/route (req :get "/api/bridge/mattermost/status" (owner-headers "alice") nil)))]
        (is (true? (:configured body)))
        (is (false? (:connected body)))))))

(defn- assert-proposal-actions [actions note-id]
  (is (= ["approve" "reject"] (map #(get-in % [:context :action]) actions)))
  (is (every? #(= note-id (get-in % [:context :noteId])) actions)))

(defn- assert-proposal-post [post note-id]
  (is (= "POST" (:method post)))
  (is (= "/api/v4/posts" (:path post)))
  (is (= (str "Bearer " mm-secret) (:auth post)))
  (is (= "chan-kipina" (get-in post [:body :channel_id])))
  (assert-proposal-actions (get-in post [:body :props :attachments 0 :actions]) note-id))

(defn- assert-unauth-actions [note-id]
  (is (= 401 (:status (post-raw "/api/bridge/mattermost/action" {} {:action "approve" :noteId note-id}))))
  (is (= 401 (:status (post-raw "/api/bridge/mattermost/action"
                                {"authorization" "Bearer wrong"}
                                {:action "approve" :noteId note-id :token mm-secret})))))

(defn- assert-invalid-actions [note-id]
  (let [hdr {"x-mattermost-token" mm-secret}]
    (is (= 400 (:status (post-raw "/api/bridge/mattermost/action" hdr {:action "delete" :noteId note-id}))))
    (is (= 400 (:status (post-raw "/api/bridge/mattermost/action" hdr {:action "approve" :noteId "  "}))))
    (is (= 404 (:status (post-raw "/api/bridge/mattermost/action" hdr {:action "approve" :noteId "missing-note"}))))))

(defn- assert-action-refusals [note-id]
  (assert-unauth-actions note-id)
  (assert-invalid-actions note-id)
  (is (= "proposed" (:status (parse-json (server/route (req :get (str "/api/knowledge/" note-id)
                                                            (owner-headers "alice") nil)))))))

(defn- assert-put-updates [calls]
  (let [put-calls (filter #(= "PUT" (:method %)) @calls)]
    (is (= ["/api/v4/posts/post-1" "/api/v4/posts/post-2"] (map :path put-calls)))
    (is (every? #(empty? (get-in % [:body :props :attachments 0 :actions])) put-calls))))

(defn- assert-approve-and-reject-updates [calls note-id]
  (let [approve (post-raw "/api/bridge/mattermost/action"
                          {"authorization" (str "Bearer " mm-secret)}
                          {:action "approve" :noteId note-id :postId "post-1"})
        reject (post-raw "/api/bridge/mattermost/action"
                         {}
                         {:token mm-secret :post_id "post-2" :context {:action "reject" :noteId note-id}})]
    (is (= 200 (:status approve)))
    (is (= "confirmed" (get-in (parse-json approve) [:note :status])))
    (is (= 200 (:status reject)))
    (is (= "rejected" (get-in (parse-json reject) [:note :status])))
    (assert-put-updates calls)))

(deftest note-proposal-and-bridge-actions
  (with-temp-db
    (fn []
      (let [calls (atom [])]
        (with-mm-mock calls
          (fn [_]
            (let [created (post-owner "alice" "/api/knowledge"
                                      {:title "Mattermost bridge"
                                       :summary "Approve notes from chat."})
                  note-id (:id (parse-json created))]
              (is (= 201 (:status created)))
              (assert-proposal-post (first @calls) note-id)
              (assert-action-refusals note-id)
              (assert-approve-and-reject-updates calls note-id))))
        (binding [mm/*mm-url* "http://127.0.0.1:1" mm/*mm-token* mm-secret]
          (is (= 201 (:status (post-owner "alice" "/api/knowledge"
                                          {:title "Offline safe"
                                           :summary "Still saves when Mattermost is down."})))))))))

(defn- create-conv-and-voice! []
  (let [conv-id (:id (parse-json (post-owner "alice" "/api/conversations" {:title "Voice mirror"})))
        bad-ctx (post-owner "alice" (str "/api/conversations/" conv-id "/voice") {:contextId "unknown-ctx"})
        vs-id (:voiceSessionId (parse-json (post-owner "alice" (str "/api/conversations/" conv-id "/voice")
                                                       {:inputFilter "rnnoise"})))]
    (is (= 400 (:status bad-ctx)))
    (is (str/includes? (:guidance (parse-json bad-ctx)) "Omit contextId"))
    {:conv-id conv-id :vs-id vs-id}))

(deftest voice-turn-mirroring-and-pi-outage-skip
  (with-temp-db
    (fn []
      (let [calls (atom [])]
        (with-mm-mock calls
          (fn [_]
            (let [{:keys [vs-id]} (create-conv-and-voice!)
                  turn-resp (binding [agent/*agent-url* "" agent/*agent-token* nil]
                              (post-owner "alice" (str "/api/voice/" vs-id "/turns")
                                          {:transcript "Hello bridge"}))]
              (is (= 201 (:status turn-resp)))
              (is (= 1 (count @calls)))
              (is (str/includes? (get-in (first @calls) [:body :message]) "Hello bridge")))
            (reset! calls [])
            (with-http-server (fn [^HttpExchange ex] (send-exchange! ex 500 {:error "down"}))
              (fn [pi-url]
                (binding [agent/*agent-url* pi-url agent/*agent-token* pi-secret]
                  (let [{:keys [vs-id]} (create-conv-and-voice!)]
                    (is (= 503 (:status (post-owner "alice" (str "/api/voice/" vs-id "/turns")
                                                    {:transcript "Should not mirror"}))))
                    (is (empty? @calls))))))))))))

(defn- pi-handler [captured fail-ref]
  (fn [^HttpExchange exchange]
    (let [body (read-exchange-json exchange)]
      (swap! captured conj body)
      (if @fail-ref
        (send-exchange! exchange 503 {:error "pi down"})
        (send-exchange! exchange 200 {:reply (str "Pi heard: " (:message body))
                                      :model "mock-pi-model"})))))

(defn- assert-first-bridge-reply [first-resp]
  (let [body (parse-json first-resp)]
    (is (= 200 (:status first-resp)))
    (is (= "in_channel" (:response_type body)))
    (is (= "pi" (:provider body)))
    (is (= "mock-pi-model" (:model body)))
    (:conversationId body)))

(defn- assert-bridge-followup-and-outage [conv-id captured fail-ref]
  (let [second-resp (post-raw "/api/bridge/mattermost/message"
                              {"x-mattermost-token" mm-secret}
                              {:text "Follow up" :owner "alice" :channel_id "chan-42"})]
    (is (= 200 (:status second-resp)))
    (is (= conv-id (:conversationId (parse-json second-resp))))
    (is (= 2 (count (:history (second @captured)))))
    (reset! fail-ref true)
    (let [outage (post-raw "/api/bridge/mattermost/message"
                           {"x-mattermost-token" mm-secret}
                           {:text "Should fail closed" :owner "alice" :channel_id "chan-42"})
          stored (db/query "SELECT role,content FROM turns WHERE conversation_id=?" conv-id)]
      (is (= 503 (:status outage)))
      (is (= 4 (count stored))))))

(defn- assert-bridge-message-flow [captured fail-ref]
  (let [first-resp (post-raw "/api/bridge/mattermost/message"
                             {"authorization" (str "Bearer " mm-secret)}
                             {:text "First ping" :user_name "alice" :channel_id "chan-42"})
        conv-id (assert-first-bridge-reply first-resp)]
    (assert-bridge-followup-and-outage conv-id captured fail-ref)))

(deftest mattermost-message-bridge-and-fail-closed
  (with-temp-db
    (fn []
      (let [captured (atom [])
            fail-ref (atom false)]
        (binding [mm/*mm-token* mm-secret]
          (is (= 401 (:status (post-raw "/api/bridge/mattermost/message" {} {:text "nope"}))))
          (is (= 400 (:status (post-raw "/api/bridge/mattermost/message"
                                        {"x-mattermost-token" mm-secret}
                                        {:text "   "}))))
          (with-http-server (pi-handler captured fail-ref)
            (fn [pi-url]
              (binding [agent/*agent-url* pi-url agent/*agent-token* pi-secret]
                (assert-bridge-message-flow captured fail-ref))))
          (binding [agent/*agent-url* "" agent/*agent-token* nil]
            (let [offline (parse-json (post-raw "/api/bridge/mattermost/message"
                                                {"x-mattermost-token" mm-secret}
                                                {:text "Offline hello" :owner "bob" :channel_id "chan-off"}))]
              (is (true? (:ok offline)))
              (is (nil? (:provider offline)))
              (is (str/includes? (:text offline) "Offline hello")))))))))

(defn- form-bytes [params]
  (let [encoded (->> params
                     (map (fn [[k v]]
                            (str (URLEncoder/encode (name k) "UTF-8")
                                 "="
                                 (URLEncoder/encode (str v) "UTF-8"))))
                     (str/join "&"))]
    (.getBytes encoded "UTF-8")))

(defn- post-form [uri headers params]
  (server/route (req :post uri
                     (assoc headers "content-type" "application/x-www-form-urlencoded; charset=utf-8")
                     (form-bytes params))))

(defn- pi-visual-handler [captured]
  (fn [^HttpExchange exchange]
    (let [body (read-exchange-json exchange)]
      (swap! captured conj body)
      (send-exchange! exchange 200
                      {:reply "Here is the requested flow."
                       :model "mock-pi-visual"
                       :presentation {:modality "diagram"
                                      :title "Chat Flow Diagram"
                                      :content "flowchart TD\n  Chat[Chat] --> Canvas[MCP App]"}}))))

(deftest mattermost-webhook-token-and-form-encoded-auth
  (with-temp-db
    (fn []
      (binding [mm/*mm-token* mm-secret
                mm/*mm-webhook-token* "hook-one, hook-two"
                mm/*mm-default-owner* nil
                agent/*agent-url* ""
                agent/*agent-token* nil]
        (let [bad (post-form "/api/bridge/mattermost/message" {}
                             {:token "wrong-hook" :user_name "alice" :text "Hello"})
              ok-hook (post-form "/api/bridge/mattermost/message" {}
                                 {:token "hook-two"
                                  :user_name "alice"
                                  :channel_id "chan-hook"
                                  :trigger_word "kipina"
                                  :text "kipina: hello from webhook"})
              only-trigger (post-form "/api/bridge/mattermost/message" {}
                                      {:token "hook-one"
                                       :user_name "alice"
                                       :trigger_word "kipina"
                                       :text "kipina"})]
          (is (= 401 (:status bad)))
          (is (= 200 (:status ok-hook)))
          (is (= 400 (:status only-trigger)))
          (is (str/includes? (:text (parse-json ok-hook)) "hello from webhook"))
          (is (not (str/includes? (:text (parse-json ok-hook)) "kipina:")))
          (let [conv (first (db/query "SELECT owner FROM conversations WHERE id=?"
                                      (:conversationId (parse-json ok-hook))))]
            (is (= "alice" (:owner conv)))))))))

(defn- assert-persisted-chat-visual [resp owner-login]
  (let [body (parse-json resp)
        canvas-id (get-in body [:canvas :id])
        stored (canvas/get-canvas owner-login canvas-id)
        conv (first (db/query "SELECT owner FROM conversations WHERE id=?" (:conversationId body)))]
    (is (= 200 (:status resp)))
    (is (true? (:ok body)))
    (is (= "diagram" (get-in body [:canvas :modality])))
    (is (= "Chat Flow Diagram" (get-in body [:presentation :title])))
    (is (str/includes? (:text body) "_Visual updated on your Kipinä canvas: Chat Flow Diagram_"))
    (is (= 200 (:status stored)))
    (is (= owner-login (get-in stored [:body :owner])))
    (is (= (:conversationId body) (get-in stored [:body :conversationId])))
    (is (= owner-login (:owner conv)))))

(deftest mattermost-default-owner-and-chat-visual-persistence
  (with-temp-db
    (fn []
      (let [captured (atom [])]
        (with-http-server (pi-visual-handler captured)
          (fn [pi-url]
            (binding [mm/*mm-token* mm-secret
                      mm/*mm-webhook-token* "hook-visual"
                      mm/*mm-default-owner* "owner@example.ts.net"
                      agent/*agent-url* pi-url
                      agent/*agent-token* pi-secret]
              (is (= "owner@example.ts.net" (mm/default-owner)))
              (let [resp (post-form "/api/bridge/mattermost/message" {}
                                    {:token "hook-visual"
                                     :user_name "ragav"
                                     :channel_id "chan-vis"
                                     :trigger_word "kipina"
                                     :text "kipina Draw a diagram of chat flow"})]
                (assert-persisted-chat-visual resp "owner@example.ts.net")
                (is (= "text" (:modality (first @captured))))
                (is (= "Draw a diagram of chat flow" (:message (first @captured))))))))))))
