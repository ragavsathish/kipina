(ns kipina.mattermost-routes
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.agent :as agent]
            [kipina.db :as db]
            [kipina.knowledge :as knowledge]
            [kipina.mattermost :as mm])
  (:import [java.util UUID]))

(def ^:private max-history-turns 16)
(def ^:private valid-actions {"approve" "confirmed" "reject" "rejected"})
(def ^:private action-guidance "Send action \"approve\" or \"reject\" with a valid noteId.")

(defn- json-response [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string value)})

(defn- blank->nil [value]
  (some-> value str str/trim not-empty))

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

(defn- message-response [conv-id reply provider model]
  (json-response 200 {:ok true
                      :text reply
                      :response_type "in_channel"
                      :conversationId conv-id
                      :provider provider
                      :model model}))

(defn- handle-agent-message [{:keys [existing-id conv-id text] :as ctx}]
  (let [history (if existing-id (db/recent-turns existing-id max-history-turns) [])
        res (agent/reply! {:conversationId conv-id
                           :modality "text"
                           :history history
                           :message text
                           :contextId nil})]
    (if (:ok res)
      (do (persist-bridge-turns! ctx (:reply res))
          (message-response conv-id (:reply res) (:provider res) (:model res)))
      (json-response 503 (select-keys res [:error :runtime :guidance])))))

(defn- handle-offline-message [{:keys [conv-id text] :as ctx}]
  (let [reply (str "I recorded your message: " (subs text 0 (min 450 (count text))))]
    (persist-bridge-turns! ctx reply)
    (message-response conv-id reply nil nil)))

(defn- dispatch-message [payload]
  (let [text (str/trim (or (:text payload) ""))
        owner (or (blank->nil (:owner payload)) (blank->nil (:user_name payload)) "owner")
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
  (cond
    (not (mm/authorized? req payload))
    (json-response 401 {:error "Unauthorized Mattermost bridge request."})

    (str/blank? (str/trim (or (:text payload) "")))
    (json-response 400 {:error "Enter a nonempty message before sending."
                        :guidance "Provide a nonempty text field in the Mattermost bridge payload."})

    :else
    (dispatch-message payload)))

(defn status-route [req]
  (when (and (= (:request-method req) :get)
             (= (:uri req) "/api/bridge/mattermost/status"))
    (json-response 200 (mm/status))))

(defn- safe-payload [body-fn]
  (try
    (let [parsed (body-fn)]
      (if (map? parsed) parsed {}))
    (catch Exception _ {})))

(defn bridge-post-route [req body-fn]
  (when (= (:request-method req) :post)
    (case (:uri req)
      "/api/bridge/mattermost/action" (handle-action req (safe-payload body-fn))
      "/api/bridge/mattermost/message" (handle-message req (safe-payload body-fn))
      nil)))
