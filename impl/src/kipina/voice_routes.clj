(ns kipina.voice-routes
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.http :as http]
            [kipina.voice :as voice]
            [kipina.voice-proxy :as voice-proxy]))

(def ^:private session-not-found-message
  "Voice session was not found for this owner.")

(defn- owned [owner table id]
  (first (db/query (str "SELECT * FROM " table " WHERE id=? AND owner=?") id owner)))

(defn- filter-error-body [checked]
  (cond-> {:error (:error checked)}
    (:reason checked) (assoc :reason (:reason checked))
    (contains? checked :readyAlternatives) (assoc :readyAlternatives (:readyAlternatives checked))
    (:offers checked) (assoc :offers (:offers checked))))

(defn start-session [owner id p]
  (let [context (http/blank->nil (:contextId p))
        requested-filter (http/blank->nil (:inputFilter p))]
    (cond
      (voice/private-overrides? p)
      (http/json-response 400 {:error "Caller filesystem and tool overrides are not allowed. Omit workspace or tool override fields when starting a voice session."})
      (nil? (owned owner "conversations" id))
      (http/json-response 404 {:error "Conversation was not found for this owner."})
      (and context (nil? (get (voice/contexts) context)))
      (http/json-response 400 {:error "Voice context is not registered."
                               :guidance "Omit contextId for general voice chat or use a server-registered context."})
      :else
      (let [checked (voice-proxy/validate-input-filter requested-filter)]
        (if (:ok checked)
          (http/json-response 201 (voice/start! owner id context (:filter checked)))
          (http/json-response (:status checked) (filter-error-body checked)))))))

(defn read-session [owner id]
  (if-let [s (voice/session id owner)]
    (http/json-response 200 (assoc s
                                   :conversationId (:conversation_id s)
                                   :contextId (:context_id s)
                                   :inputFilter (or (not-empty (:input_filter s)) voice/default-filter)
                                   :allowedTools voice/allowed))
    (http/json-response 404 {:error session-not-found-message})))

(defn- stopped-turn-message [s]
  (if-let [reason (http/blank->nil (:stop_reason s))]
    (str "Voice session is stopped (" reason "). Start a new voice session to continue.")
    "Voice session is stopped. Start a new voice session to continue."))

(defn spoken [owner id p]
  (if-let [s (voice/session id owner)]
    (cond
      (= "stopped" (:state s))
      (http/json-response 409 {:error (stopped-turn-message s)
                               :offers ["StartVoiceSession"]})
      (str/blank? (:transcript p))
      (http/json-response 400 {:error "Speak or enter a nonempty transcript before sending."})
      :else
      (let [result (voice/spoken! s (:transcript p))]
        (if (= 503 (:status result))
          (http/json-response 503 (select-keys result [:error :runtime :guidance]))
          (http/json-response 201 result))))
    (http/json-response 404 {:error session-not-found-message})))

(defn stop-session [owner id p]
  (if-let [s (voice/session id owner)]
    (http/json-response 200 (voice/stop! s (:reason p) (select-keys p [:droppedChunks :latencyMs :suppressionDb])))
    (http/json-response 404 {:error session-not-found-message})))

(defn barge-in [owner id]
  (if-let [s (voice/session id owner)]
    (if (= "stopped" (:state s))
      (http/json-response 409 {:error (stopped-turn-message s)})
      (do
        (try (voice/proxy! "/api/barge-in" {:voiceSessionId (:id s)}) (catch Exception _ nil))
        (db/exec! "UPDATE voice_sessions SET state='listening' WHERE id=?" (:id s))
        (http/json-response 200 {:ok true :state "listening" :ttsCancelled true})))
    (http/json-response 404 {:error session-not-found-message})))

(defn features []
  (voice-proxy/features))

(defn diagnostics [owner]
  (http/json-response 200 {:diagnostics (voice/list-diagnostics owner)}))

(defn- maybe-record-transcribe-metrics! [r owner res]
  (when (and (= 200 (:status res)) owner)
    (try
      (when-let [sid (voice/resolve-metrics-session-id
                      owner (voice-proxy/requested-voice-session-id r))]
        (when-let [parsed (http/parse-json-map (:body res))]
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
