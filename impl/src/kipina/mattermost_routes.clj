(ns kipina.mattermost-routes
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.agent :as agent]
            [kipina.canvas :as canvas]
            [kipina.db :as db]
            [kipina.knowledge :as knowledge]
            [kipina.mattermost :as mm])
  (:import [java.net URLDecoder]
           [java.util UUID]))

(def ^:private max-history-turns 16)
(def ^:private valid-actions {"approve" "confirmed" "reject" "rejected"})
(def ^:private action-guidance "Send action \"approve\" or \"reject\" with a valid noteId.")

(defn- json-response [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string value)})

(defn- blank->nil [value]
  (some-> value str str/trim not-empty))

(defn- header-ci [headers target-lower]
  (some (fn [[k v]]
          (when (= target-lower (str/lower-case (name k)))
            (some-> v str str/trim str/lower-case)))
        headers))

(defn- read-body-string [req]
  (when-let [body (:body req)]
    (if (string? body) body (slurp body))))

(defn- decode-form-part [text]
  (URLDecoder/decode (or text "") "UTF-8"))

(defn- parse-form-pair [acc part]
  (if (str/blank? part)
    acc
    (let [[k v] (str/split part #"=" 2)
          decoded-key (some-> k decode-form-part str/trim not-empty)]
      (if decoded-key
        (assoc acc (keyword decoded-key) (decode-form-part v))
        acc))))

(defn- parse-form-urlencoded [raw]
  (reduce parse-form-pair {} (str/split (or raw "") #"&")))

(defn- form-encoded? [req raw]
  (let [ct (or (header-ci (:headers req) "content-type") "")
        trimmed (str/triml raw)]
    (or (str/includes? ct "application/x-www-form-urlencoded")
        (and (not (str/includes? ct "json"))
             (not (str/starts-with? trimmed "{"))
             (not (str/starts-with? trimmed "["))
             (str/includes? trimmed "=")))))

(defn- parse-payload [req]
  (try
    (let [raw (or (read-body-string req) "")]
      (cond
        (str/blank? raw) {}
        (form-encoded? req raw) (parse-form-urlencoded raw)
        :else (let [parsed (json/parse-string raw true)]
                (if (map? parsed) parsed {}))))
    (catch Exception _ {})))

(defn- strip-trigger-word [text trigger-word]
  (let [trimmed (str/trim (or text ""))
        trigger (blank->nil trigger-word)]
    (if (and trigger
             (str/starts-with? (str/lower-case trimmed) (str/lower-case trigger)))
      (let [rest-text (subs trimmed (count trigger))]
        (if (or (empty? rest-text) (re-find #"^[\s:,]" rest-text))
          (str/trim (str/replace rest-text #"^[:,\s]+" ""))
          trimmed))
      trimmed)))

(defn- message-text [payload]
  (strip-trigger-word (:text payload) (:trigger_word payload)))

(defn- resolve-owner [payload]
  (or (mm/default-owner)
      (blank->nil (:owner payload))
      (blank->nil (:user_name payload))
      "owner"))

(defn- parse-action-fields [payload]
  (let [ctx (if (map? (:context payload)) (:context payload) {})]
    {:action (some-> (or (:action payload) (:action ctx)) blank->nil str/lower-case)
     :note-id (blank->nil (or (:noteId payload) (:note_id payload) (:noteId ctx) (:note_id ctx)))
     :post-id (blank->nil (or (:postId payload) (:post_id payload)))}))

(defn- resolved-message [action note]
  (let [label (if (= action "approve") "Approved" "Rejected")]
    (str "**" label ":** " (:title note) " (" (:status note) ")")))

(defn- apply-bridge-action! [action note post-id]
  (let [status (get valid-actions action)
        updated (knowledge/transition! (:ownerId note) (:id note) status)
        message (resolved-message action updated)]
    (when post-id
      (mm/update-post! post-id message (str "Status: " status)))
    (json-response 200 {:ok true
                        :action action
                        :note updated
                        :update {:message message}})))

(defn- handle-action [req payload]
  (let [{:keys [action note-id post-id]} (parse-action-fields payload)]
    (cond
      (not (mm/authorized? req payload))
      (json-response 401 {:error "Unauthorized Mattermost bridge request."})

      (not (contains? valid-actions action))
      (json-response 400 {:error "Invalid bridge action." :guidance action-guidance})

      (nil? note-id)
      (json-response 400 {:error "Missing noteId for bridge action." :guidance action-guidance})

      :else
      (if-let [note (knowledge/get-note-by-id note-id)]
        (apply-bridge-action! action note post-id)
        (json-response 404 {:error "Knowledge note was not found."})))))

(defn- existing-conversation-id [owner title]
  (:id (first (db/query
               "SELECT id FROM conversations WHERE owner=? AND title=? ORDER BY rowid DESC LIMIT 1"
               owner title))))

(defn- persist-bridge-turns! [{:keys [conv-id existing-id owner title text]} reply]
  (when (nil? existing-id)
    (db/exec! "INSERT INTO conversations(id,owner,title) VALUES(?,?,?)" conv-id owner title))
  (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)" conv-id "owner" text)
  (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)" conv-id "assistant" reply))

(defn- valid-presentation? [presentation]
  (and (map? presentation)
       (contains? canvas/modality-uris (:modality presentation))
       (not (str/blank? (str (or (:title presentation) ""))))
       (not (str/blank? (str (or (:content presentation) ""))))))

(defn- maybe-create-presentation-canvas! [{:keys [owner conv-id]} presentation]
  (when (valid-presentation? presentation)
    (let [created (canvas/create! owner
                                  {:title (:title presentation)
                                   :modality (:modality presentation)
                                   :content (:content presentation)
                                   :sourceConversationId conv-id
                                   :summary "Generated by Pi during Mattermost chat turn"})]
      (when (= 201 (:status created))
        (:body created)))))

(defn- reply-text-with-canvas [reply created-canvas]
  (if-let [title (some-> created-canvas :title blank->nil)]
    (str reply "\n\n_Visual updated on your Kipinä canvas: " title "_")
    reply))

(defn- message-response
  ([conv-id reply provider model]
   (message-response conv-id reply provider model nil nil))
  ([conv-id reply provider model created-canvas presentation]
   (json-response
    200
    (cond-> {:ok true
             :text (reply-text-with-canvas reply created-canvas)
             :response_type "in_channel"
             :conversationId conv-id
             :provider provider
             :model model}
      created-canvas (assoc :canvas created-canvas
                            :presentation presentation)))))

(defn- handle-agent-message [{:keys [existing-id conv-id text] :as ctx}]
  (let [history (if existing-id (db/recent-turns existing-id max-history-turns) [])
        res (agent/reply! {:conversationId conv-id
                           :modality "text"
                           :history history
                           :message text
                           :contextId nil})]
    (if (:ok res)
      (do (persist-bridge-turns! ctx (:reply res))
          (let [presentation (:presentation res)
                created-canvas (maybe-create-presentation-canvas! ctx presentation)]
            (message-response conv-id (:reply res) (:provider res) (:model res) created-canvas presentation)))
      (json-response 503 (select-keys res [:error :runtime :guidance])))))

(defn- handle-offline-message [{:keys [conv-id text] :as ctx}]
  (let [reply (str "I recorded your message: " (subs text 0 (min 450 (count text))))]
    (persist-bridge-turns! ctx reply)
    (message-response conv-id reply nil nil)))

(defn- dispatch-message [payload text]
  (let [owner (resolve-owner payload)
        channel (or (blank->nil (:channel_id payload)) (blank->nil (:channelId payload)) (mm/channel-id))
        title (str "Mattermost: " channel)
        existing-id (existing-conversation-id owner title)
        ctx {:conv-id (or existing-id (str (UUID/randomUUID)))
             :existing-id existing-id
             :owner owner
             :title title
             :text text}]
    (if (agent/configured?)
      (handle-agent-message ctx)
      (handle-offline-message ctx))))

(defn- handle-message [req payload]
  (let [text (message-text payload)]
    (cond
      (not (mm/authorized? req payload))
      (json-response 401 {:error "Unauthorized Mattermost bridge request."})

      (str/blank? text)
      (json-response 400 {:error "Enter a nonempty message before sending."
                          :guidance "Provide a nonempty text field in the Mattermost bridge payload."})

      :else
      (dispatch-message payload text))))

(defn status-route [req]
  (when (and (= (:request-method req) :get)
             (= (:uri req) "/api/bridge/mattermost/status"))
    (json-response 200 (mm/status))))

(defn bridge-post-route [req]
  (when (= (:request-method req) :post)
    (case (:uri req)
      "/api/bridge/mattermost/action" (handle-action req (parse-payload req))
      "/api/bridge/mattermost/message" (handle-message req (parse-payload req))
      nil)))
