(ns kipina.agent-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.agent :as agent]
            [kipina.db :as db]
            [kipina.server :as server]
            [kipina.voice :as voice])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.io ByteArrayInputStream File]
           [java.net InetSocketAddress]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.sql DriverManager]))

(def ^:private test-token "pi-agent-test-secret-token")

(defn- req
  ([method uri headers body-bytes]
   (req method uri headers body-bytes nil))
  ([method uri headers body-bytes query-string]
   {:request-method method
    :uri uri
    :query-string query-string
    :remote-addr "127.0.0.1"
    :headers headers
    :body (when body-bytes (ByteArrayInputStream. ^bytes body-bytes))}))

(defn- auth-headers [owner]
  {"tailscale-user-login" owner})

(defn- json-bytes [payload]
  (.getBytes (json/generate-string payload) "UTF-8"))

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- post-json [owner uri payload]
  (server/route (req :post uri
                     (assoc (auth-headers owner) "content-type" "application/json")
                     (json-bytes payload))))

(defn- get-authed
  ([owner uri] (get-authed owner uri nil))
  ([owner uri qs] (server/route (req :get uri (auth-headers owner) nil qs))))

(defn- send-exchange! [^HttpExchange exchange status payload]
  (let [bytes (json-bytes payload)]
    (.add (.getResponseHeaders exchange) "Content-Type" "application/json")
    (.sendResponseHeaders exchange status (alength bytes))
    (with-open [out (.getResponseBody exchange)]
      (.write out bytes))))

(defn- read-exchange-json [^HttpExchange exchange]
  (json/parse-string (slurp (.getRequestBody exchange)) true))

(defn- with-temp-db [f]
  (let [tmp (File/createTempFile "kipina-agent-test-" ".sqlite")
        prev-conn @db/conn]
    (try
      (let [c (DriverManager/getConnection (str "jdbc:sqlite:" (.getAbsolutePath tmp)))]
        (reset! db/conn c)
        (doseq [sql ["CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)"
                     "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')"
                     "CREATE TABLE IF NOT EXISTS voice_sessions(id TEXT PRIMARY KEY,owner TEXT,conversation_id TEXT,context_id TEXT,input_filter TEXT DEFAULT 'voxlock',started_at_ms INTEGER DEFAULT 0,state TEXT,stop_reason TEXT,offer_token TEXT)"
                     "CREATE TABLE IF NOT EXISTS audio_diagnostics(id TEXT PRIMARY KEY,owner TEXT NOT NULL,voice_session_id TEXT NOT NULL,input_filter TEXT NOT NULL,duration_ms INTEGER NOT NULL,dropped_chunks INTEGER NOT NULL,latency_ms REAL,suppression_db REAL,created_at INTEGER NOT NULL)"
                     "CREATE TABLE IF NOT EXISTS knowledge_notes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,title TEXT NOT NULL,summary TEXT NOT NULL,topics TEXT NOT NULL,person TEXT,source_conversation_id TEXT,source_canvas_id TEXT,status TEXT NOT NULL DEFAULT 'proposed',created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"]]
          (with-open [st (.createStatement c)] (.execute st sql)))
        (try
          (f)
          (finally
            (.close c)
            (reset! db/conn prev-conn))))
      (finally
        (.delete tmp)))))

(defn- with-fake-agent [handler-fn f]
  (let [srv (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        port (.getPort (.getAddress srv))]
    (.createContext srv "/"
                    (reify HttpHandler
                      (handle [_ exchange]
                        (handler-fn exchange))))
    (.start srv)
    (try
      (binding [agent/*agent-url* (str "http://127.0.0.1:" port)
                agent/*agent-token* test-token]
        (f))
      (finally
        (.stop srv 0)))))

(defn- with-context-dir [f]
  (let [dir (.toFile (Files/createTempDirectory "kipina-ctx-" (make-array FileAttribute 0)))
        readme (File. dir "README.md")]
    (try
      (spit readme "Kipina local voice architecture documentation.")
      (with-redefs [voice/contexts (constantly {"loyly" (.getAbsolutePath dir)})]
        (f))
      (finally
        (.delete readme)
        (.delete dir)))))

(defn- assert-status-fields [resp expected-configured expected-ready expected-model]
  (let [body (parse-json resp)]
    (is (= 200 (:status resp)))
    (is (= expected-configured (:configured body)))
    (is (= "pi" (:runtime body)))
    (is (= expected-ready (:ready body)))
    (is (= expected-model (:model body)))))

(defn- make-health-handler [model-ref status-ref]
  (fn [^HttpExchange exchange]
    (let [tok (.getFirst (.getRequestHeaders exchange) "X-Pi-Agent-Token")]
      (if (not= test-token tok)
        (send-exchange! exchange 401 {:error "Unauthorized"})
        (send-exchange! exchange @status-ref {:ready true :model @model-ref})))))

(deftest agent-status-auth-and-sanitization
  (testing "unauthenticated callers are refused with 401"
    (is (= 401 (:status (server/route (req :get "/api/agent/status" {} nil))))))

  (testing "unconfigured status reports configured false without error"
    (binding [agent/*agent-url* "" agent/*agent-token* nil]
      (assert-status-fields (get-authed "alice" "/api/agent/status") false false nil)))

  (testing "configured status sanitizes model metadata and fails closed on upstream error"
    (let [model-ref (atom "anthropic/claude-sonnet-4")
          status-ref (atom 200)]
      (with-fake-agent (make-health-handler model-ref status-ref)
        (fn []
          (assert-status-fields (get-authed "alice" "/api/agent/status")
                                true true "anthropic/claude-sonnet-4")
          (doseq [unsafe ["/Users/alice/.pi/agent/auth.json"
                          "http://127.0.0.1:8788/v1"
                          "sk-ant-secret12345"
                          (str "model-" test-token)]]
            (reset! model-ref unsafe)
            (let [resp (get-authed "alice" "/api/agent/status")]
              (assert-status-fields resp true true nil)
              (is (not (str/includes? (:body resp) unsafe)))))
          (reset! status-ref 500)
          (assert-status-fields (get-authed "alice" "/api/agent/status") true false nil))))))

(defn- create-conv! [owner title]
  (:id (parse-json (post-json owner "/api/conversations" {:title title}))))

(defn- start-voice! [owner conv-id payload]
  (:voiceSessionId (parse-json (post-json owner (str "/api/conversations/" conv-id "/voice") payload))))

(defn- make-turn-handler [captured reply-files-ref]
  (fn [^HttpExchange exchange]
    (let [tok (.getFirst (.getRequestHeaders exchange) "X-Pi-Agent-Token")
          body (read-exchange-json exchange)]
      (swap! captured conj {:token tok :body body})
      (send-exchange! exchange 200
                      {:reply (str "Pi answered: " (:modality body))
                       :model "claude-sonnet-4"
                       :filesUsed @reply-files-ref
                       :toolCalls ["read"]}))))

(defn- assert-typed-agent-turn [conv-id captured]
  (let [resp (post-json "alice" (str "/api/conversations/" conv-id "/turns")
                        {:message "What is Kipina?"})
        body (parse-json resp)
        sent (first @captured)]
    (is (= 200 (:status resp)))
    (is (= "Pi answered: text" (:reply body)))
    (is (= "pi" (:provider body)))
    (is (= "claude-sonnet-4" (:model body)))
    (is (= 2 (count (:turns body))))
    (is (= test-token (:token sent)))
    (is (= "text" (get-in sent [:body :modality])))
    (is (= [] (get-in sent [:body :history])))))

(defn- assert-voice-agent-turn [vs-id conv-id captured]
  (let [resp (post-json "alice" (str "/api/voice/" vs-id "/turns")
                        {:transcript "Summarize README"
                         :repoRoot "/etc"
                         :tools ["bash"]})
        body (parse-json resp)
        sent (second @captured)
        sent-body (:body sent)]
    (is (= 201 (:status resp)))
    (is (= "Pi answered: voice" (:reply body)))
    (is (= "pi" (:provider body)))
    (is (= "claude-sonnet-4" (:model body)))
    (is (= ["README.md"] (:filesUsed body)))
    (is (= voice/allowed (:allowedTools body)))
    (is (= test-token (:token sent)))
    (is (= "voice" (:modality sent-body)))
    (is (= conv-id (:conversationId sent-body)))
    (is (= "loyly" (:contextId sent-body)))
    (is (not (contains? sent-body :repoRoot)))
    (is (not (contains? sent-body :tools)))
    (is (= 2 (count (:history sent-body))))
    (is (= ["owner" "assistant"] (map :role (:history sent-body))))))

(deftest agent-multiturn-text-and-voice-forwarding
  (with-temp-db
    (fn []
      (with-context-dir
        (fn []
          (let [captured (atom [])
                reply-files-ref (atom ["README.md" "/etc/passwd" "  " "../secret"])]
            (with-fake-agent (make-turn-handler captured reply-files-ref)
              (fn []
                (let [conv-id (create-conv! "alice" "Pi bridge")
                      vs-id (start-voice! "alice" conv-id {:contextId "loyly"})]
                  (assert-typed-agent-turn conv-id captured)
                  (assert-voice-agent-turn vs-id conv-id captured)
                  (reset! reply-files-ref ["/etc/passwd" " "])
                  (let [fallback-resp (post-json "alice" (str "/api/voice/" vs-id "/turns")
                                                 {:transcript "architecture readme"})]
                    (is (= 201 (:status fallback-resp)))
                    (is (= ["README.md"] (:filesUsed (parse-json fallback-resp))))))))))))))

(defn- assert-bounded-history [captured conv-id]
  (doseq [i (range 20)]
    (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)"
              conv-id (if (even? i) "owner" "assistant") (str "msg-" i)))
  (let [resp (post-json "alice" (str "/api/conversations/" conv-id "/turns") {:message "latest"})
        history (get-in (last @captured) [:body :history])]
    (is (= 200 (:status resp)))
    (is (= 16 (count history)))
    (is (= "msg-4" (:content (first history))))
    (is (= "msg-19" (:content (last history))))))

(deftest agent-history-is-bounded-and-chronological
  (with-temp-db
    (fn []
      (let [captured (atom [])]
        (with-fake-agent (make-turn-handler captured (atom []))
          (fn []
            (assert-bounded-history captured (create-conv! "alice" "Bounded"))))))))

(defn- assert-503-no-persist [resp conv-id expected-count]
  (let [body (parse-json resp)
        stored (db/query "SELECT role,content FROM turns WHERE conversation_id=?" conv-id)]
    (is (= 503 (:status resp)))
    (is (= "pi" (:runtime body)))
    (is (str/includes? (:guidance body) "/api/agent/status"))
    (is (= expected-count (count stored)))))

(deftest agent-outage-fails-closed-without-persisting
  (with-temp-db
    (fn []
      (let [conv-id (create-conv! "alice" "Outage")
            vs-id (start-voice! "alice" conv-id {})
            bad-handler (fn [^HttpExchange exchange]
                          (send-exchange! exchange 500 {:error "upstream boom"}))
            blank-handler (fn [^HttpExchange exchange]
                            (send-exchange! exchange 200 {:reply "   "}))]
        (with-fake-agent bad-handler
          (fn []
            (assert-503-no-persist
             (post-json "alice" (str "/api/conversations/" conv-id "/turns") {:message "hi"})
             conv-id 0)
            (assert-503-no-persist
             (post-json "alice" (str "/api/voice/" vs-id "/turns") {:transcript "hello"})
             conv-id 0)))
        (with-fake-agent blank-handler
          (fn []
            (assert-503-no-persist
             (post-json "alice" (str "/api/conversations/" conv-id "/turns") {:message "hi"})
             conv-id 0)))))))

(deftest offline-fallback-when-agent-unconfigured
  (with-temp-db
    (fn []
      (binding [agent/*agent-url* "" agent/*agent-token* nil]
        (let [conv-id (create-conv! "alice" "Offline")
              vs-id (start-voice! "alice" conv-id {})
              typed (parse-json (post-json "alice" (str "/api/conversations/" conv-id "/turns")
                                           {:message "offline text"}))
              spoken (parse-json (post-json "alice" (str "/api/voice/" vs-id "/turns")
                                            {:transcript "offline voice"}))]
          (is (nil? (:provider typed)))
          (is (str/includes? (get-in typed [:turns 1 :content]) "offline text"))
          (is (nil? (:provider spoken)))
          (is (str/includes? (:reply spoken) "offline voice")))))))

(defn- seed-knowledge-notes! []
  (let [ux-note (parse-json (post-json "alice" "/api/knowledge"
                                       {:title "Voice UX polish"
                                        :summary "Keep alerts concise."
                                        :topics ["UX" "User experience"]
                                        :person "Maya Lin"}))]
    (post-json "alice" (str "/api/knowledge/" (:id ux-note) "/approve") {})
    (post-json "alice" "/api/knowledge"
               {:title "Storage layout"
                :summary "SQLite WAL mode."
                :topics ["Architecture"]
                :person "Otto"})
    (post-json "bob" "/api/knowledge"
               {:title "Bob private UX"
                :summary "Must stay isolated."
                :topics ["UX"]
                :person "Bob"})
    (:id ux-note)))

(deftest knowledge-blank-query-params-ignored
  (with-temp-db
    (fn []
      (let [ux-id (seed-knowledge-notes!)
            by-topic (parse-json (get-authed "alice" "/api/knowledge" "q=&topic=UX&person=&status="))
            all-blank (parse-json (get-authed "alice" "/api/knowledge" "q=%20%20&topic=&person=%20&status="))
            by-person (parse-json (get-authed "alice" "/api/knowledge" "q=maya&topic=&person=&status=confirmed"))]
        (is (= [ux-id] (map :id (:notes by-topic))))
        (is (= 2 (count (:notes all-blank))))
        (is (= [ux-id] (map :id (:notes by-person))))))))
