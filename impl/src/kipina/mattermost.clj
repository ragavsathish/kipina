(ns kipina.mattermost
  (:require [clojure.string :as str]
            [kipina.events :as events]
            [kipina.http :as http]))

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
    (http/blank->nil raw)))

(defn- mm-url []
  (some-> (config-val *mm-url* "KIPINA_MATTERMOST_URL")
          (str/replace #"/+$" "")))

(defn- mm-token []
  (config-val *mm-token* "KIPINA_MATTERMOST_BOT_TOKEN"))

(defn- mm-webhook-tokens []
  (if-let [raw (config-val *mm-webhook-token* "KIPINA_MATTERMOST_WEBHOOK_TOKEN")]
    (->> (str/split raw #",")
         (keep http/blank->nil)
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
  (or (http/sanitize-http-url (config-val *mm-public-url* "KIPINA_MATTERMOST_PUBLIC_URL"))
      (http/sanitize-http-url (config-val *mm-url* "KIPINA_MATTERMOST_URL"))))

(defn- endpoint-url [path]
  (when-let [base (http/sanitize-http-url (mm-url))]
    (str (str/replace base #"/+$" "") path)))

(defn- bot-headers []
  (when-let [token (mm-token)]
    {"Authorization" (str "Bearer " token)}))

(defn- ok-status? [code]
  (<= 200 code 299))

(defn- ping-connected? []
  (if-let [url (endpoint-url "/api/v4/system/ping")]
    (try
      (ok-status? (:status (http/get-json! url (bot-headers) timeout-secs)))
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

(defn- bearer-token [headers]
  (when-let [auth (http/header-ci headers "authorization")]
    (when-let [[_ token] (re-matches #"(?i)Bearer\s+(.+)" auth)]
      (http/blank->nil token))))

(defn- candidate-token [req payload]
  (let [headers (:headers req)]
    (or (bearer-token headers)
        (http/header-ci headers "x-mattermost-token")
        (http/blank->nil (:token payload)))))

(defn- matches-any-token? [expected-tokens actual]
  (reduce (fn [matched expected]
            (let [hit (http/constant-time-eq? expected actual)]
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
        (let [{:keys [status body]} (http/send-json! {:method method
                                                      :url url
                                                      :headers (bot-headers)
                                                      :payload payload
                                                      :timeout-secs timeout-secs})]
          (when (ok-status? status)
            body))
        (catch Exception _ nil)))))

(defn- valid-post-args? [target-channel message]
  (and (some? (http/blank->nil target-channel))
       (some? (http/blank->nil message))))

(defn post-message!
  ([target-channel message]
   (post-message! target-channel message nil))
  ([target-channel message props]
   (when (valid-post-args? target-channel message)
     (let [payload (cond-> {:channel_id target-channel
                            :message message}
                     (map? props) (assoc :props props))]
       (send-json-best-effort! "POST" "/api/v4/posts" payload)))))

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
  (when-let [trimmed (http/blank->nil post-id)]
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

(defn register-subscribers! []
  (events/subscribe! :knowledge/note-proposed ::mm-note-proposal post-note-proposal!)
  (events/subscribe! :voice/turn-completed ::mm-voice-mirror mirror-voice-turn!))
