(ns kipina.mattermost
  (:require [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.time Duration]))

(def ^:dynamic *mm-url* ::unset)
(def ^:dynamic *mm-public-url* ::unset)
(def ^:dynamic *mm-token* ::unset)
(def ^:dynamic *mm-webhook-token* ::unset)
(def ^:dynamic *mm-default-owner* ::unset)
(def ^:dynamic *mm-channel-id* ::unset)

(def ^:private default-channel-id "chan-default")
(def ^:private timeout-secs 2)

(defn- config-val [dyn-val env-name]
  (let [raw (if (= dyn-val ::unset) (System/getenv env-name) dyn-val)]
    (some-> raw str str/trim not-empty)))

(defn- safe-url-chars? [text]
  (not (re-find #"[\s\"'<>]" text)))

(defn- sanitize-http-url [value]
  (when-let [trimmed (some-> value str str/trim not-empty)]
    (when (safe-url-chars? trimmed)
      (try
        (let [uri (URI/create trimmed)
              scheme (some-> (.getScheme uri) str/lower-case)]
          (when (and (#{"http" "https"} scheme)
                     (not (str/blank? (.getHost uri))))
            trimmed))
        (catch Exception _ nil)))))

(defn- mm-url []
  (some-> (config-val *mm-url* "KIPINA_MATTERMOST_URL")
          (str/replace #"/+$" "")))

(defn- mm-token []
  (config-val *mm-token* "KIPINA_MATTERMOST_BOT_TOKEN"))

(defn- mm-webhook-tokens []
  (if-let [raw (config-val *mm-webhook-token* "KIPINA_MATTERMOST_WEBHOOK_TOKEN")]
    (->> (str/split raw #",")
         (keep #(some-> % str/trim not-empty))
         vec)
    []))

(defn- allowed-tokens []
  (->> (cons (mm-token) (mm-webhook-tokens))
       (remove str/blank?)
       distinct
       vec))

(defn default-owner []
  (config-val *mm-default-owner* "KIPINA_MATTERMOST_DEFAULT_OWNER"))

(defn channel-id []
  (or (config-val *mm-channel-id* "KIPINA_MATTERMOST_CHANNEL_ID")
      default-channel-id))

(defn configured? []
  (boolean (mm-url)))

(defn chat-url []
  (or (sanitize-http-url (config-val *mm-public-url* "KIPINA_MATTERMOST_PUBLIC_URL"))
      (sanitize-http-url (config-val *mm-url* "KIPINA_MATTERMOST_URL"))))

(defn- endpoint-url [path]
  (when-let [base (sanitize-http-url (mm-url))]
    (str (str/replace base #"/+$" "") path)))

(defn- http-client []
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.connectTimeout (Duration/ofSeconds timeout-secs))
      (.build)))

(defn- apply-bot-auth [builder]
  (when-let [token (mm-token)]
    (.header builder "Authorization" (str "Bearer " token)))
  builder)

(defn- send-request [req]
  (.send (http-client) req (HttpResponse$BodyHandlers/ofString)))

(defn- ok-status? [code]
  (<= 200 code 299))

(defn- parse-json-map [body]
  (try
    (let [parsed (json/parse-string (or body "") true)]
      (when (map? parsed) parsed))
    (catch Exception _ nil)))

(defn- get-request [url]
  (-> (HttpRequest/newBuilder (URI/create url))
      (.timeout (Duration/ofSeconds timeout-secs))
      (.GET)
      (apply-bot-auth)
      (.build)))

(defn- json-request [method url payload]
  (let [body (json/generate-string payload)]
    (-> (HttpRequest/newBuilder (URI/create url))
        (.timeout (Duration/ofSeconds timeout-secs))
        (.header "Content-Type" "application/json")
        (.method method (HttpRequest$BodyPublishers/ofString body))
        (apply-bot-auth)
        (.build))))

(defn- ping-connected? []
  (if-let [url (endpoint-url "/api/v4/system/ping")]
    (try
      (ok-status? (.statusCode (send-request (get-request url))))
      (catch Exception _ false))
    false))

(defn status []
  (if (configured?)
    {:configured true
     :connected (ping-connected?)
     :chatUrl (chat-url)}
    {:configured false
     :connected false
     :chatUrl nil}))

(defn- header-ci [headers target-lower]
  (some (fn [[k v]]
          (when (= target-lower (str/lower-case (name k)))
            (some-> v str str/trim not-empty)))
        headers))

(defn- bearer-token [headers]
  (when-let [auth (header-ci headers "authorization")]
    (when-let [[_ token] (re-matches #"(?i)Bearer\s+(.+)" auth)]
      (not-empty (str/trim token)))))

(defn- candidate-token [req payload]
  (let [headers (:headers req)]
    (or (bearer-token headers)
        (header-ci headers "x-mattermost-token")
        (some-> (:token payload) str str/trim not-empty))))

(defn- constant-time-eq? [expected actual]
  (and (string? expected)
       (string? actual)
       (MessageDigest/isEqual (.getBytes ^String expected StandardCharsets/UTF_8)
                              (.getBytes ^String actual StandardCharsets/UTF_8))))

(defn- matches-any-token? [expected-tokens actual]
  (reduce (fn [matched expected]
            (let [hit (constant-time-eq? expected actual)]
              (or matched hit)))
          false
          expected-tokens))

(defn authorized?
  ([req] (authorized? req nil))
  ([req payload]
   (let [expected-tokens (allowed-tokens)
         actual (candidate-token req payload)]
     (if (and (seq expected-tokens) actual)
       (matches-any-token? expected-tokens actual)
       false))))

(defn- send-json-best-effort! [method path payload]
  (when (configured?)
    (when-let [url (endpoint-url path)]
      (try
        (let [res (send-request (json-request method url payload))]
          (when (ok-status? (.statusCode res))
            (parse-json-map (.body res))))
        (catch Exception _ nil)))))

(defn- note-action [action-id label style note-id]
  {:id action-id
   :name label
   :type "button"
   :style style
   :context {:action action-id :noteId note-id}
   :integration {:url "/api/bridge/mattermost/action"
                 :context {:action action-id :noteId note-id}}})

(defn- note-proposal-payload [note]
  (let [id (:id note)
        title (or (:title note) "Untitled note")
        summary (or (:summary note) "")]
    {:channel_id (channel-id)
     :message (str "**Proposed knowledge note:** " title "\n" summary)
     :props {:attachments
             [{:title title
               :text summary
               :actions [(note-action "approve" "Approve" "primary" id)
                         (note-action "reject" "Reject" "danger" id)]}]}}))

(defn post-note-proposal! [note]
  (when (and (map? note) (:id note))
    (send-json-best-effort! "POST" "/api/v4/posts" (note-proposal-payload note))))

(defn- voice-mirror-payload [{:keys [voiceSessionId transcript reply]}]
  (let [heading (if (not (str/blank? voiceSessionId))
                  (str "Voice turn (" voiceSessionId ")")
                  "Voice turn")]
    {:channel_id (channel-id)
     :message (str "**" heading "**\nOwner: " transcript "\nKipinä: " reply)}))

(defn mirror-voice-turn! [turn]
  (when (and (map? turn)
             (not (str/blank? (:transcript turn)))
             (not (str/blank? (:reply turn))))
    (send-json-best-effort! "POST" "/api/v4/posts" (voice-mirror-payload turn))))

(defn- safe-post-id [post-id]
  (when-let [trimmed (some-> post-id str str/trim not-empty)]
    (when (and (re-matches #"[A-Za-z0-9._:-]+" trimmed)
               (not (str/includes? trimmed "..")))
      trimmed)))

(defn update-post!
  ([post-id message] (update-post! post-id message message))
  ([post-id message status-text]
   (when-let [safe-id (safe-post-id post-id)]
     (send-json-best-effort!
      "PUT"
      (str "/api/v4/posts/" safe-id)
      {:id safe-id
       :message message
       :props {:attachments [{:text status-text :actions []}]}}))))
