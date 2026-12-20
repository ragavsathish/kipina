(ns kipina.agent
  (:require [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.time Duration]))

(def ^:dynamic *agent-url* nil)
(def ^:dynamic *agent-token* nil)

(def ^:private runtime-name "pi")
(def ^:private allowed-presentation-modalities #{"diagram" "slides" "canvas"})
(def ^:private max-model-chars 120)
(def ^:private connect-timeout-secs 3)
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

(defn- base-url []
  (str/replace (str/trim (env-agent-url)) #"/+$" ""))

(defn- endpoint-url [path]
  (str (base-url) path))

(defn- apply-auth-header [builder]
  (let [token (env-agent-token)]
    (when (and token (not (str/blank? token)))
      (.header builder "X-Pi-Agent-Token" token))
    builder))

(defn- http-client [connect-secs]
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.connectTimeout (Duration/ofSeconds connect-secs))
      (.build)))

(defn- send-request [req connect-secs]
  (.send (http-client connect-secs) req (HttpResponse$BodyHandlers/ofString)))

(defn- parse-json-map [body]
  (try
    (let [parsed (json/parse-string (or body "") true)]
      (when (map? parsed) parsed))
    (catch Exception _ nil)))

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

(defn- get-request [path timeout-secs]
  (-> (HttpRequest/newBuilder (URI/create (endpoint-url path)))
      (.timeout (Duration/ofSeconds timeout-secs))
      (.GET)
      (apply-auth-header)
      (.build)))

(defn- post-json-request [path payload timeout-secs]
  (let [body (json/generate-string payload)]
    (-> (HttpRequest/newBuilder (URI/create (endpoint-url path)))
        (.timeout (Duration/ofSeconds timeout-secs))
        (.header "Content-Type" "application/json")
        (.POST (HttpRequest$BodyPublishers/ofString body))
        (apply-auth-header)
        (.build))))

(defn- fetch-health []
  (try
    (let [res (send-request (get-request "/health" health-timeout-secs) health-timeout-secs)
          status-code (.statusCode res)
          parsed (when (<= 200 status-code 299) (parse-json-map (.body res)))]
      (if parsed
        {:configured true
         :runtime runtime-name
         :ready (health-ready? parsed)
         :model (sanitize-model (:model parsed))}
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
   :contextId (when (and (string? contextId) (not (str/blank? contextId)))
                contextId)})

(defn- trimmed-nonblank [value]
  (when (string? value)
    (let [trimmed (str/trim value)]
      (when-not (str/blank? trimmed) trimmed))))

(defn- normalize-presentation-modality [value]
  (when (or (string? value) (keyword? value))
    (let [normalized (str/trim (str/lower-case (name value)))]
      (when (contains? allowed-presentation-modalities normalized)
        normalized))))

(defn- sanitize-presentation [raw]
  (when (map? raw)
    (let [modality (normalize-presentation-modality (:modality raw))
          title (trimmed-nonblank (:title raw))
          content (trimmed-nonblank (:content raw))]
      (when (and modality title content)
        {:modality modality
         :title title
         :content content}))))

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
      (let [req (post-json-request "/api/turn" (turn-payload turn) turn-timeout-secs)
            res (send-request req connect-timeout-secs)
            status-code (.statusCode res)
            parsed (when (<= 200 status-code 299) (parse-json-map (.body res)))]
        (or (when parsed (parse-turn-success parsed))
            (unavailable-result)))
      (catch Exception _
        (unavailable-result)))))
