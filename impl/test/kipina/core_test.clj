(ns kipina.core-test
  (:require [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [kipina.auth :as auth]
            [kipina.db :as db]
            [kipina.server :as server]
            [kipina.voice-proxy :as voice-proxy]
            [kipina.voice-stream-test :as ws-test])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.io ByteArrayInputStream File]
           [java.net InetSocketAddress]))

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

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- json-bytes [payload]
  (.getBytes (json/generate-string payload) "UTF-8"))

(defn- send-exchange! [^HttpExchange exchange status payload]
  (let [bytes (json-bytes payload)
        headers (.getResponseHeaders exchange)]
    (.add headers "Content-Type" "application/json")
    (.sendResponseHeaders exchange status (alength bytes))
    (with-open [out (.getResponseBody exchange)]
      (.write out bytes))))

(defn- with-temp-db [f]
  (let [tmp (File/createTempFile "kipina-test-" ".sqlite")
        prev @db/conn
        _ (System/setProperty "test.db" (.getAbsolutePath tmp))]
    (try
      (let [conn (java.sql.DriverManager/getConnection (str "jdbc:sqlite:" (.getAbsolutePath tmp)))]
        (.close conn))
      (let [old-conn prev]
        (reset! db/conn (java.sql.DriverManager/getConnection (str "jdbc:sqlite:" (.getAbsolutePath tmp))))
        (doseq [s ["CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)"
                   "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')"
                   "CREATE TABLE IF NOT EXISTS voice_sessions(id TEXT PRIMARY KEY,owner TEXT,conversation_id TEXT,context_id TEXT,state TEXT,stop_reason TEXT,offer_token TEXT)"
                   "CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY,owner TEXT,request_id TEXT,workspace TEXT,instruction TEXT,status TEXT,UNIQUE(owner,request_id))"
                   "CREATE TABLE IF NOT EXISTS audit(id INTEGER PRIMARY KEY AUTOINCREMENT,task_id TEXT,phase TEXT,data TEXT)"
                   "CREATE TABLE IF NOT EXISTS knowledge_notes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,title TEXT NOT NULL,summary TEXT NOT NULL,topics TEXT NOT NULL,person TEXT,source_conversation_id TEXT,status TEXT NOT NULL DEFAULT 'proposed',created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"]]
          (with-open [st (.createStatement @db/conn)] (.execute st s)))
        (let [ensure-cols! (resolve 'kipina.db/ensure-voice-session-columns!)]
          (with-open [st (.createStatement @db/conn)]
            (.execute st "CREATE TABLE IF NOT EXISTS audio_diagnostics(id TEXT PRIMARY KEY,owner TEXT NOT NULL,voice_session_id TEXT NOT NULL,input_filter TEXT NOT NULL,duration_ms INTEGER NOT NULL,dropped_chunks INTEGER NOT NULL,latency_ms REAL,suppression_db REAL,created_at INTEGER NOT NULL)"))
          (ensure-cols! @db/conn))
        (try
          (f)
          (finally
            (.close @db/conn)
            (reset! db/conn old-conn))))
      (finally
        (System/clearProperty "test.db")
        (.delete tmp)))))

(defn- with-fake-sidecar [handler-fn f]
  (let [srv (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        port (.getPort (.getAddress srv))]
    (.createContext srv "/"
                    (reify HttpHandler
                      (handle [_ exchange]
                        (handler-fn exchange))))
    (.start srv)
    (try
      (binding [voice-proxy/*sidecar-url* (str "http://127.0.0.1:" port)
                voice-proxy/*sidecar-token* "sidecar-test-token"]
        (f))
      (finally
        (.stop srv 0)))))

(defn- filter-unready? [filter-hdr voxlock-ready?]
  (and (= "voxlock" (or filter-hdr "voxlock")) (not voxlock-ready?)))

(defn- handle-transcribe-exchange [^HttpExchange exchange filter-hdr voxlock-ready?]
  (if (filter-unready? filter-hdr voxlock-ready?)
    (send-exchange! exchange 503
                    {:error (str "Selected input filter voxlock is not ready (enrollment sample missing or invalid). "
                                 "Retry with ready filter rnnoise or configure a valid 3-second mono 16kHz voice sample/model "
                                 "and inspect GET /api/voice/features.")
                     :reason "enrollment sample missing or invalid"
                     :readyAlternatives ["rnnoise"]
                     :offers ["StartVoiceSession" "ReadVoiceDiagnostics"]
                     :provider "parakeet"})
    (send-exchange! exchange 200 {:text "filtered transcript"
                                  :provider "parakeet"
                                  :model "parakeet-tdt-0.6b-v3"
                                  :inputFilter (or filter-hdr "voxlock")
                                  :filterMetrics {:latencyMs 2.1 :suppressionDb 5.4 :droppedChunks 0}})))

(defn- handle-feature-exchange [^HttpExchange exchange voxlock-ready?]
  (let [path (.getPath (.getRequestURI exchange))
        tok (.getFirst (.getRequestHeaders exchange) "X-Voice-Sidecar-Token")
        filter-hdr (.getFirst (.getRequestHeaders exchange) "X-Voice-Input-Filter")]
    (cond
      (not= "sidecar-test-token" tok)
      (send-exchange! exchange 401 {:error "Unauthorized"})

      (= path "/api/features")
      (send-exchange! exchange 200
                      {:audioLocalOnly true
                       :sttProvider "parakeet"
                       :whisperFallbackEnabled false
                       :audioFilter {:name "voxlock"
                                     :ready voxlock-ready?
                                     :supported ["voxlock" "rnnoise"]
                                     :readiness {:voxlock voxlock-ready? :rnnoise true}
                                     :reasons (if voxlock-ready?
                                                {}
                                                {:voxlock "enrollment sample missing or invalid"
                                                 :rnnoise "/run/secrets/should-never-leak"})}
                       :secretPath "/run/secrets/should-never-leak"})

      (= path "/api/transcribe")
      (handle-transcribe-exchange exchange filter-hdr voxlock-ready?)

      :else
      (send-exchange! exchange 404 {:error "not found"}))))

(defn- create-conversation! [owner title]
  (let [resp (server/route (req :post "/api/conversations"
                                (assoc (auth-headers owner) "content-type" "application/json")
                                (json-bytes {:title title})))]
    (:id (parse-json resp))))

(defn- start-voice-session! [owner conv-id payload]
  (server/route (req :post (str "/api/conversations/" conv-id "/voice")
                     (assoc (auth-headers owner) "content-type" "application/json")
                     (json-bytes payload))))

(defn- stop-voice-session! [owner vs-id payload]
  (server/route (req :post (str "/api/voice/" vs-id "/stop")
                     (assoc (auth-headers owner) "content-type" "application/json")
                     (json-bytes payload))))

(deftest voice-transcribe-and-speech-auth-and-unavailable
  (testing "unauthenticated transcribe and speech calls are denied with 401"
    (let [r1 (server/route (req :post "/api/voice/transcribe" {"content-type" "audio/wav"} (.getBytes "RIFF" "UTF-8")))
          r2 (server/route (req :post "/api/voice/speech" {"content-type" "application/json"} (.getBytes "{\"input\":\"hi\"}" "UTF-8")))]
      (is (= 401 (:status r1)))
      (is (= 401 (:status r2)))))

  (testing "empty audio payload returns 400 and stopped sidecar returns explicit 503 with no Whisper fallback"
    (let [empty-res (voice-proxy/transcribe (req :post "/api/voice/transcribe" {"content-type" "audio/wav"} (byte-array 0)))
          down-res (voice-proxy/transcribe (req :post "/api/voice/transcribe" {"content-type" "audio/wav"} (.getBytes "RIFF0000WAVE" "UTF-8")))
          parsed (parse-json down-res)]
      (is (= 400 (:status empty-res)))
      (is (= 503 (:status down-res)))
      (is (= "parakeet" (:provider parsed)))
      (is (re-find #"(?i)unavailable" (:error parsed)))))

  (testing "blank speech input returns 400 and stopped sidecar returns 503"
    (let [blank-res (voice-proxy/speech {:input "   "})
          down-res (voice-proxy/speech {:input "Hello Kipina"})]
      (is (= 400 (:status blank-res)))
      (is (= 503 (:status down-res))))))

(defn- assert-unready-offers [payload check-err]
  (is (= ["rnnoise"] (:readyAlternatives payload)))
  (is (= ["StartVoiceSession" "ReadVoiceDiagnostics"] (:offers payload)))
  (is (= 503 (:status check-err)))
  (is (= ["rnnoise"] (:readyAlternatives check-err)))
  (is (not (re-find #"/" (:reason check-err)))))

(defn- assert-unready-filter [unready check-err]
  (let [unready-data (parse-json unready)]
    (is (= 503 (:status unready)))
    (is (re-find #"not ready" (:error unready-data)))
    (is (= "enrollment sample missing or invalid" (:reason unready-data)))
    (assert-unready-offers unready-data check-err)))

(defn- assert-feature-reasons [feat feat-data]
  (is (= "enrollment sample missing or invalid"
         (get-in feat-data [:audioFilter :reasons :voxlock])))
  (is (nil? (get-in feat-data [:audioFilter :reasons :rnnoise])))
  (is (not (.contains ^String (:body feat) "should-never-leak"))))

(defn- assert-features-sanitized [feat]
  (let [feat-data (parse-json feat)]
    (is (= 200 (:status feat)))
    (is (false? (get-in feat-data [:audioFilter :readiness :voxlock])))
    (is (true? (get-in feat-data [:audioFilter :readiness :rnnoise])))
    (assert-feature-reasons feat feat-data)))

(deftest voice-features-and-filter-validation
  (testing "unauthenticated features and diagnostics return 401"
    (is (= 401 (:status (server/route (req :get "/api/voice/features" {} nil)))))
    (is (= 401 (:status (server/route (req :get "/api/voice/diagnostics" {} nil))))))

  (testing "features returns sanitized readiness and rejects unsupported/unready filters without bypass"
    (with-fake-sidecar #(handle-feature-exchange % false)
      (fn []
        (let [feat (server/route (req :get "/api/voice/features" (auth-headers "alice") nil))
              bad-hdr (voice-proxy/transcribe (req :post "/api/voice/transcribe"
                                                   {"content-type" "audio/wav" "x-voice-input-filter" "bogus"}
                                                   (.getBytes "RIFF0000WAVE" "UTF-8")))
              bad-qs (voice-proxy/transcribe (req :post "/api/voice/transcribe"
                                                  {"content-type" "audio/wav"}
                                                  (.getBytes "RIFF0000WAVE" "UTF-8")
                                                  "inputFilter=invalid"))
              unready (voice-proxy/transcribe (req :post "/api/voice/transcribe"
                                                   {"content-type" "audio/wav" "x-voice-input-filter" "voxlock"}
                                                   (.getBytes "RIFF0000WAVE" "UTF-8")))
              ok-rnnoise (voice-proxy/transcribe (req :post "/api/voice/transcribe"
                                                      {"content-type" "audio/wav" "x-voice-input-filter" "rnnoise"}
                                                      (.getBytes "RIFF0000WAVE" "UTF-8")))]
          (assert-features-sanitized feat)
          (is (= 400 (:status bad-hdr)))
          (is (= 400 (:status bad-qs)))
          (assert-unready-filter unready (voice-proxy/validate-input-filter "voxlock"))
          (is (= 200 (:status ok-rnnoise)))
          (is (= "rnnoise" (:inputFilter (parse-json ok-rnnoise))))
          (is (= 400 (:status (voice-proxy/validate-input-filter "nope"))))
          (is (= "rnnoise" (:filter (voice-proxy/validate-input-filter "rnnoise")))))))))

(defn- assert-diag-entries [alice-diags bob-diags session-ids]
  (is (= (reverse (rest session-ids)) (map :voiceSessionId alice-diags)))
  (is (not-any? #(= (first session-ids) (:voiceSessionId %)) alice-diags))
  (is (every? #(and (integer? (:durationMs %)) (integer? (:droppedChunks %))) alice-diags))
  (is (empty? bob-diags)))

(defn- assert-bounded-diags [alice-resp bob-resp session-ids]
  (let [alice-diags (:diagnostics (parse-json alice-resp))
        bob-diags (:diagnostics (parse-json bob-resp))]
    (is (= 200 (:status alice-resp)))
    (is (= 5 (count alice-diags)))
    (assert-diag-entries alice-diags bob-diags session-ids)))

(deftest voice-session-filter-and-bounded-diagnostics
  (with-temp-db
    (fn []
      (let [conv-id (create-conversation! "alice" "Diagnostics check")
            bad-start (start-voice-session! "alice" conv-id {:inputFilter "unknown"})
            session-ids (doall
                         (for [i (range 6)]
                           (let [filter-name (if (even? i) "voxlock" "rnnoise")
                                 started (start-voice-session! "alice" conv-id {:inputFilter filter-name})
                                 vs-id (:voiceSessionId (parse-json started))
                                 readback (parse-json (server/route (req :get (str "/api/voice/" vs-id) (auth-headers "alice") nil)))
                                 stopped (stop-voice-session! "alice" vs-id {:reason "user-stop" :droppedChunks i :latencyMs 3.5 :suppressionDb 7.2})]
                             (is (= 201 (:status started)))
                             (is (= filter-name (:inputFilter readback)))
                             (is (nil? (:offerToken readback)))
                             (is (= 200 (:status stopped)))
                             vs-id)))
            alice-resp (server/route (req :get "/api/voice/diagnostics" (auth-headers "alice") nil))
            bob-resp (server/route (req :get "/api/voice/diagnostics" (auth-headers "bob") nil))]
        (is (= 400 (:status bad-start)))
        (assert-bounded-diags alice-resp bob-resp session-ids)))))

(defn- assert-persisted-metrics [vs-id latest]
  (is (= vs-id (:voiceSessionId latest)))
  (is (= 2.1 (:latencyMs latest)))
  (is (= 5.4 (:suppressionDb latest)))
  (is (= 0 (:droppedChunks latest))))

(defn- assert-stopped-turn-refused [rejected]
  (let [rej-body (parse-json rejected)]
    (is (= 409 (:status rejected)))
    (is (re-find #"barge-in" (:error rej-body)))
    (is (= ["StartVoiceSession"] (:offers rej-body)))))

(defn- transcribe-for-session [owner vs-id filter-name]
  (server/route (req :post "/api/voice/transcribe"
                     (assoc (auth-headers owner)
                            "content-type" "audio/wav"
                            "x-voice-input-filter" filter-name
                            "x-voice-session-id" vs-id)
                     (.getBytes "RIFF0000WAVE" "UTF-8"))))

(defn- latest-diagnostic [owner]
  (first (:diagnostics (parse-json (server/route (req :get "/api/voice/diagnostics" (auth-headers owner) nil))))))

(deftest transcribe-metrics-persist-on-stop-and-stop-reason-in-409
  (with-temp-db
    (fn []
      (with-fake-sidecar #(handle-feature-exchange % false)
        (fn []
          (let [conv-id (create-conversation! "alice" "Metrics propagation")
                unready-start (start-voice-session! "alice" conv-id {:inputFilter "voxlock"})
                unready-body (parse-json unready-start)
                started (start-voice-session! "alice" conv-id {:inputFilter "rnnoise"})
                vs-id (:voiceSessionId (parse-json started))
                trans (transcribe-for-session "alice" vs-id "rnnoise")
                _ (stop-voice-session! "alice" vs-id {:reason "barge-in"})
                rejected (server/route (req :post (str "/api/voice/" vs-id "/turns")
                                            (assoc (auth-headers "alice") "content-type" "application/json")
                                            (json-bytes {:transcript "after stop"})))]
            (is (= 503 (:status unready-start)))
            (is (= ["rnnoise"] (:readyAlternatives unready-body)))
            (is (= ["StartVoiceSession" "ReadVoiceDiagnostics"] (:offers unready-body)))
            (is (= 201 (:status started)))
            (is (= 200 (:status trans)))
            (assert-persisted-metrics vs-id (latest-diagnostic "alice"))
            (assert-stopped-turn-refused rejected)))))))

(deftest cross-owner-transcribe-does-not-attach-metrics
  (with-temp-db
    (fn []
      (with-fake-sidecar #(handle-feature-exchange % false)
        (fn []
          (let [conv-id (create-conversation! "alice" "Isolated metrics")
                vs-id (:voiceSessionId (parse-json (start-voice-session! "alice" conv-id {:inputFilter "rnnoise"})))
                _ (transcribe-for-session "bob" vs-id "rnnoise")
                _ (stop-voice-session! "alice" vs-id {:reason "user-stop"})
                latest (latest-diagnostic "alice")]
            (is (nil? (:latencyMs latest)))
            (is (nil? (:suppressionDb latest)))))))))

(deftest ui-and-tailscale-auth-checks
  (testing "ADR-011 root opens Voice directly with Voice/Canvas/Knowledge/Chat nav and retired workspace.js"
    (let [root (server/route (req :get "/" {} nil))
          voice-page (server/route (req :get "/voice" {} nil))
          body (:body root)]
      (is (= 200 (:status root)))
      (is (= 200 (:status voice-page)))
      (is (= (:body voice-page) body))
      (is (not (.contains ^String body "workspace.js")))
      (is (not (.contains ^String body "submitTurn")))
      (is (not (.contains ^String body ">Workspace<")))
      (is (.contains ^String body "<span>Voice</span>"))
      (is (.contains ^String body "<span>Canvas</span>"))
      (is (.contains ^String body "<span>Knowledge</span>"))
      (is (.contains ^String body "<span>Chat</span>"))
      (is (= 404 (:status (server/route (req :get "/assets/workspace.js" {} nil)))))
      (is (= 200 (:status (server/route (req :get "/knowledge" {} nil)))))
      (is (= 200 (:status (server/route (req :get "/assets/kipina.css" {} nil)))))
      (is (= 200 (:status (server/route (req :get "/assets/wav-recorder.js" {} nil)))))))

  (testing "loopback Tailscale header authenticates and spoofed/public requests are rejected"
    (is (= "alice@example.com"
           (auth/owner (req :get "/api/workspace" {"tailscale-user-login" "alice@example.com"} nil))))
    (is (nil? (auth/owner (assoc (req :get "/api/workspace" {"tailscale-user-login" "alice@example.com"} nil)
                                 :remote-addr "203.0.113.9"))))
    (is (nil? (auth/owner (req :get "/api/workspace"
                               {"tailscale-user-login" "alice@example.com" "x-forwarded-user" "spoof"} nil))))))

(deftest voice-stream-guards-and-ws-token-scope
  (with-temp-db
    (fn []
      (with-fake-sidecar #(handle-feature-exchange % false)
        (fn []
          (let [conv-id (create-conversation! "alice" "Stream guards")
                vs-id (:voiceSessionId (parse-json (start-voice-session! "alice" conv-id {:inputFilter "rnnoise"})))
                stopped-id (:voiceSessionId (parse-json (start-voice-session! "alice" conv-id {:inputFilter "rnnoise"})))]
            (stop-voice-session! "alice" stopped-id {:reason "barge-in"})
            (ws-test/verify-guards! vs-id stopped-id)))))))

(deftest voice-stream-live-bridge-records-metrics
  (with-temp-db
    (fn []
      (let [conv-id (create-conversation! "alice" "Live WS")]
        (ws-test/verify-live-bridge!
         #(:voiceSessionId (parse-json (start-voice-session! "alice" conv-id {:inputFilter %})))
         #(stop-voice-session! "alice" % {:reason "user-stop"})
         #(latest-diagnostic "alice"))))))
