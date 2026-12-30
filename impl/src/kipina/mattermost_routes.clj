(ns kipina.mattermost-routes
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.http :as http]
            [kipina.knowledge :as knowledge]
            [kipina.mattermost :as mm]
            [kipina.turns :as turns]))

(def ^:private valid-actions {"approve" "confirmed" "reject" "rejected"})
(def ^:private action-guidance "Send action \"approve\" or \"reject\" with a valid noteId.")

(defn- form-encoded? [req raw]
  (let [ct (some-> (http/header-ci (:headers req) "content-type") str/lower-case (or ""))
        trimmed (str/triml raw)]
    (or (str/includes? ct "application/x-www-form-urlencoded")
        (and (not (str/includes? ct "json"))
             (not (str/starts-with? trimmed "{"))
             (not (str/starts-with? trimmed "["))
             (str/includes? trimmed "=")))))

(defn parse-payload [req]
  (if (map? (:parsed-payload req))
    (:parsed-payload req)
    (try
      (let [raw (http/read-body-string req)]
        (cond
          (str/blank? raw) {}
          (form-encoded? req raw) (http/parse-form-urlencoded raw)
          :else (or (http/parse-json-map raw) {})))
      (catch Exception _ {}))))

(defn- strip-trigger-word [text trigger-word]
  (let [trimmed (str/trim (or text ""))
        trigger (http/blank->nil trigger-word)]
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
      (http/blank->nil (:owner payload))
      (http/blank->nil (:user_name payload))
      "owner"))

(defn- parse-action-fields [payload]
  (let [ctx (if (map? (:context payload)) (:context payload) {})]
    {:action (some-> (or (:action payload) (:action ctx)) http/blank->nil str/lower-case)
     :note-id (http/blank->nil (or (:noteId payload) (:note_id payload) (:noteId ctx) (:note_id ctx)))
     :post-id (http/blank->nil (or (:postId payload) (:post_id payload)))}))

(defn- resolved-message [action note]
  (let [label (if (= action "approve") "Approved" "Rejected")]
    (str "**" label ":** " (:title note) " (" (:status note) ")")))

(defn- apply-bridge-action! [action note post-id]
  (let [status (get valid-actions action)
        updated (knowledge/transition! (:ownerId note) (:id note) status)
        message (resolved-message action updated)]
    (when post-id
      (mm/update-post! post-id message (str "Status: " status)))
    (http/json-response 200 {:ok true
                             :action action
                             :note updated
                             :update {:message message}})))

(defn handle-action [req]
  (let [payload (parse-payload req)
        {:keys [action note-id post-id]} (parse-action-fields payload)]
    (cond
      (not (contains? valid-actions action))
      (http/json-response 400 {:error "Invalid bridge action." :guidance action-guidance})

      (nil? note-id)
      (http/json-response 400 {:error "Missing noteId for bridge action." :guidance action-guidance})

      :else
      (if-let [note (knowledge/get-note-by-id note-id)]
        (apply-bridge-action! action note post-id)
        (http/json-response 404 {:error "Knowledge note was not found. Confirm the noteId is valid and try again."})))))

(defn- existing-conversation-id [owner title]
  (:id (first (db/query
               "SELECT id FROM conversations WHERE owner=? AND title=? ORDER BY rowid DESC LIMIT 1"
               owner title))))

(defn- reply-text-with-canvas [reply created-canvas]
  (if-let [title (some-> created-canvas :title http/blank->nil)]
    (str reply "\n\n_Visual updated on your Kipinä canvas: " title "_")
    reply))

(defn- message-response [res]
  (let [created-canvas (:canvas res)]
    (http/json-response
     200
     (cond-> {:ok true
              :text (reply-text-with-canvas (:reply res) created-canvas)
              :response_type "in_channel"
              :conversationId (:conversationId res)
              :provider (:provider res)
              :model (:model res)}
       created-canvas (assoc :canvas created-canvas
                             :presentation (:presentation res))))))

(defn handle-message [req]
  (let [payload (parse-payload req)
        text (message-text payload)]
    (if (str/blank? text)
      (http/json-response 400 {:error "Enter a nonempty message before sending."
                               :guidance "Provide a nonempty text field in the Mattermost bridge payload."})
      (let [owner (resolve-owner payload)
            channel (or (http/blank->nil (:channel_id payload)) (http/blank->nil (:channelId payload)) (mm/channel-id))
            title (str "Mattermost: " channel)
            existing-id (existing-conversation-id owner title)
            res (turns/run-turn! {:owner owner
                                  :conversation-id existing-id
                                  :ensure-title title
                                  :message text
                                  :modality "text"
                                  :presentation-summary "Generated by Pi during Mattermost chat turn"})]
        (if (:ok res)
          (message-response res)
          (http/json-response (:status res) (:body res)))))))

(defn status [_req]
  (http/json-response 200 (mm/status)))
