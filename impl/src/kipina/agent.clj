(ns kipina.agent
  (:require [clojure.string :as str]
            [kipina.http :as http]))

(def ^:dynamic *agent-url* nil)
(def ^:dynamic *agent-token* nil)

(def ^:private runtime-name "pi")
(def ^:private allowed-presentation-modalities #{"diagram" "slides" "canvas"})
(def ^:private max-model-chars 120)
(def ^:private health-timeout-secs 3)
(def ^:private turn-timeout-secs 60)
(def ^:private unavailable-message "Pi agent runtime is unavailable.")
(def ^:private unavailable-guidance
  "Check that the host Pi agent bridge is running and inspect GET /api/agent/status.")

(defn- env-agent-url []
  (or *agent-url* (System/getenv "KIPINA_PI_AGENT_URL")))

(defn- env-agent-token []
  (or *agent-token* (System/getenv "KIPINA_PI_AGENT_TOKEN")))

(defn configured? []
  (not (str/blank? (env-agent-url))))

(defn- endpoint-url [path]
  (str (str/replace (str/trim (env-agent-url)) #"/+$" "") path))

(defn- auth-headers []
  (when-let [token (http/blank->nil (env-agent-token))]
    {"X-Pi-Agent-Token" token}))

(defn- contains-token? [text]
  (let [token (env-agent-token)]
    (and (not (str/blank? token))
         (str/includes? text token))))

(defn- path-like-model? [text]
  (or (str/starts-with? text "/")
      (str/starts-with? text "~")
      (str/starts-with? text ".")
      (str/includes? text "\\")
      (str/includes? text "://")
      (str/includes? text "..")
      (boolean (re-find #"(?i)(^|/)(home|users|tmp|var|etc|opt|run|root|\.pi)(/|$)" text))))

(defn- secret-like-model? [text]
  (or (contains-token? text)
      (boolean (re-find #"(?i)(sk-[a-z0-9]{4,}|bearer\s|api[_-]?key|token|secret|password|auth\.json)" text))))

(defn- sanitize-model [value]
  (when (string? value)
    (let [trimmed (str/trim value)]
      (when (and (not (str/blank? trimmed))
                 (<= (count trimmed) max-model-chars)
                 (not (path-like-model? trimmed))
                 (not (secret-like-model? trimmed)))
        trimmed))))

(defn- safe-relative-path? [value]
  (when (string? value)
    (let [trimmed (str/trim value)]
      (and (not (str/blank? trimmed))
           (not (str/starts-with? trimmed "/"))
           (not (str/starts-with? trimmed "\\"))
           (not (str/starts-with? trimmed "~"))
           (not (re-find #"^[A-Za-z]:[\\/]" trimmed))
           (not (str/includes? trimmed ".."))))))

(defn- sanitize-files-used [files]
  (if (sequential? files)
    (->> files
         (filter safe-relative-path?)
         (map str/trim)
         distinct
         vec)
    []))

(defn- health-ready? [parsed]
  (boolean
   (cond
     (contains? parsed :ready) (:ready parsed)
     (contains? parsed :ok) (:ok parsed)
     :else false)))

(defn- fetch-health []
  (try
    (let [{:keys [status body]} (http/get-json! (endpoint-url "/health") (auth-headers) health-timeout-secs)]
      (if (and (<= 200 status 299) body)
        {:configured true
         :runtime runtime-name
         :ready (health-ready? body)
         :model (sanitize-model (:model body))}
        {:configured true :runtime runtime-name :ready false :model nil}))
    (catch Exception _
      {:configured true :runtime runtime-name :ready false :model nil})))

(defn status []
  (if (configured?)
    (fetch-health)
    {:configured false :runtime runtime-name :ready false :model nil}))

(defn- unavailable-result []
  {:ok false
   :status 503
   :error unavailable-message
   :runtime runtime-name
   :guidance unavailable-guidance})

(defn- turn-payload [{:keys [conversationId modality history message contextId]}]
  {:conversationId conversationId
   :modality modality
   :history (vec (or history []))
   :message message
   :contextId (http/blank->nil contextId)})

(defn- normalize-presentation-modality [value]
  (when (or (string? value) (keyword? value))
    (let [normalized (str/trim (str/lower-case (name value)))]
      (when (contains? allowed-presentation-modalities normalized)
        normalized))))

(defn- sanitize-presentation [raw]
  (when (map? raw)
    (let [modality (normalize-presentation-modality (:modality raw))
          title (when (string? (:title raw)) (http/blank->nil (:title raw)))
          content (when (string? (:content raw)) (http/blank->nil (:content raw)))]
      (when (and modality title content)
        {:modality modality :title title :content content}))))

(defn- parse-turn-success [parsed]
  (let [reply-text (:reply parsed)
        presentation (sanitize-presentation (:presentation parsed))]
    (when (and (string? reply-text) (not (str/blank? reply-text)))
      (cond-> {:ok true
               :reply (str/trim reply-text)
               :provider runtime-name
               :model (sanitize-model (:model parsed))
               :filesUsed (sanitize-files-used (:filesUsed parsed))
               :toolCalls (if (sequential? (:toolCalls parsed))
                            (vec (:toolCalls parsed))
                            [])}
        presentation (assoc :presentation presentation)))))

(defn reply! [turn]
  (if-not (configured?)
    (unavailable-result)
    (try
      (let [{:keys [status body]} (http/post-json! (endpoint-url "/api/turn")
                                                   (auth-headers)
                                                   (turn-payload turn)
                                                   turn-timeout-secs)]
        (or (when (and (<= 200 status 299) body)
              (parse-turn-success body))
            (unavailable-result)))
      (catch Exception _
        (unavailable-result)))))
