(ns kipina.voice-routes
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.auth :as auth]
            [kipina.db :as db]
            [kipina.voice :as voice]
            [kipina.voice-proxy :as voice-proxy]))

(defn response [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string value)})

(defn body [r]
  (if (:body r)
    (json/parse-string (slurp (:body r)) true)
    {}))

(defn- owned [owner table id]
  (first (db/query (str "SELECT * FROM " table " WHERE id=? AND owner=?") id owner)))

(defn- blank->nil [v]
  (some-> v str str/trim not-empty))

(defn- filter-error-body [checked]
  (cond-> {:error (:error checked)}
    (:reason checked) (assoc :reason (:reason checked))
    (contains? checked :readyAlternatives) (assoc :readyAlternatives (:readyAlternatives checked))
    (:offers checked) (assoc :offers (:offers checked))))

(defn- start-session [owner id p]
  (let [context (blank->nil (:contextId p))
        requested-filter (blank->nil (:inputFilter p))]
    (cond
      (voice/private-overrides? p)
      (response 400 {:error "Caller filesystem and tool overrides are not allowed"})
      (nil? (owned owner "conversations" id))
      (response 404 {:error "Conversation not found"})
      (and context (nil? (get (voice/contexts) context)))
      (response 400 {:error "Voice context is not registered."
                     :guidance "Omit contextId for general voice chat or use a server-registered context."})
      :else
      (let [checked (voice-proxy/validate-input-filter requested-filter)]
        (if (:ok checked)
          (response 201 (voice/start! owner id context (:filter checked)))
          (response (:status checked) (filter-error-body checked)))))))

(defn- read-session [owner id]
  (if-let [s (voice/session id owner)]
    (response 200 (assoc s
                         :conversationId (:conversation_id s)
                         :contextId (:context_id s)
                         :inputFilter (or (not-empty (:input_filter s)) voice/default-filter)
                         :allowedTools voice/allowed))
    (response 404 {:error "Voice session not found"})))

(defn- stopped-turn-message [s]
  (if-let [reason (blank->nil (:stop_reason s))]
    (str "Voice session is stopped (" reason "). Start a new voice session to continue.")
    "Voice session is stopped. Start a new voice session to continue."))

(defn- spoken [s p]
  (cond
    (= "stopped" (:state s))
    (response 409 {:error (stopped-turn-message s)
                   :offers ["StartVoiceSession"]})
    (str/blank? (:transcript p))
    (response 400 {:error "Speak or enter a nonempty transcript before sending."})
    :else
    (let [result (voice/spoken! s (:transcript p))]
      (if (= 503 (:status result))
        (response 503 (select-keys result [:error :runtime :guidance]))
        (response 201 result)))))

(defn- barge [s]
  (if (= "stopped" (:state s))
    (response 409 {:error "Voice session is stopped"})
    (do
      (try (voice/proxy! "/api/barge-in" {:voiceSessionId (:id s)}) (catch Exception _ nil))
      (db/exec! "UPDATE voice_sessions SET state='listening' WHERE id=?" (:id s))
      (response 200 {:ok true :state "listening" :ttsCancelled true}))))

(defn- update-session [owner id action p]
  (if-let [s (voice/session id owner)]
    (case action
      "turns" (spoken s p)
      "stop" (response 200 (voice/stop! s (:reason p) (select-keys p [:droppedChunks :latencyMs :suppressionDb])))
      "barge-in" (barge s)
      (response 404 {:error "Not found"}))
    (response 404 {:error "Voice session not found"})))

(defn features []
  (voice-proxy/features))

(defn diagnostics [owner]
  (response 200 {:diagnostics (voice/list-diagnostics owner)}))

(defn handle [r owner p]
  (let [uri (:uri r)
        method (:request-method r)
        start (re-matches #"/api/conversations/([^/]+)/voice" uri)
        session (re-matches #"/api/voice/([^/]+)(?:/(turns|stop|barge-in))?" uri)]
    (cond
      (and (= uri "/api/voice/features") (= method :get)) (features)
      (and (= uri "/api/voice/diagnostics") (= method :get)) (diagnostics owner)
      (and start (= method :post)) (start-session owner (second start) p)
      (and session (= method :get) (nil? (nth session 2))) (read-session owner (second session))
      (and session (= method :post)) (update-session owner (second session) (nth session 2) p)
      :else nil)))

(defn offer [r p]
  (let [token (get-in r [:headers "x-voice-token"])
        owner (auth/owner r)
        authorized (or (and owner (voice/session (:voiceSessionId p) owner))
                       (voice/consume-token! token))]
    (if-not authorized
      (response 401 {:error "Unauthenticated"})
      (try
        (let [chosen (voice/session-input-filter (:voiceSessionId p) token)
              payload (assoc (select-keys p [:type :sdp :voiceSessionId]) :inputFilter chosen)
              res (voice/proxy-response! "/api/offer" payload)]
          (response (:status res) (:body res)))
        (catch Exception _
          (response 502 {:error "Voice sidecar unavailable"}))))))

(defn- maybe-record-transcribe-metrics! [r owner res]
  (when (and (= 200 (:status res)) owner)
    (try
      (when-let [sid (voice/resolve-metrics-session-id
                      owner (voice-proxy/requested-voice-session-id r))]
        (let [parsed (json/parse-string (:body res) true)]
          (voice/record-session-metrics! sid (:filterMetrics parsed))))
      (catch Exception _ nil))))

(defn transcribe
  ([r] (transcribe r nil))
  ([r owner]
   (let [res (voice-proxy/transcribe r)]
     (maybe-record-transcribe-metrics! r owner res)
     res)))

(defn speech [p]
  (voice-proxy/speech p))

(defn unauthenticated? [uri]
  (or (re-matches #"/api/(?:conversations/.*/voice|voice/.*)" uri)
      (str/starts-with? uri "/api/voice/")))
