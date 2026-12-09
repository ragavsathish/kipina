(ns kipina.bridge.mattermost
  (:require [kipina.service.digital-twin :as twin]))

(defn- config []
  (let [env (.-env js/process)]
    {:url (some-> (.-KIPINA_MATTERMOST_URL env) (.replace #"/$" ""))
     :token (.-KIPINA_MATTERMOST_BOT_TOKEN env)}))

(defn bridge-status []
  (let [{:keys [url token]} (config)]
    #js {:ok true :bridge "mattermost" :configured (boolean (and url token))}))

(defn- request! [method path body]
  (let [{:keys [url token]} (config)]
    (if-not (and url token)
      (js/Promise.resolve #js {:ok false :status 503 :error "MattermostNotConfigured" :message "Mattermost bridge is not configured."})
      (-> (js/fetch (str url path)
                    #js {:method method
                         :headers #js {:Authorization (str "Bearer " token)
                                       :Content-Type "application/json"}
                         :body (when body (js/JSON.stringify body))})
          (.then (fn [response]
                   (-> (.text response)
                       (.then (fn [text]
                                (let [data (try (js/JSON.parse text) (catch :default _e #js {}))]
                                  #js {:ok (.-ok response) :status (.-status response) :data data}))))))
          (.catch (fn [err]
                    #js {:ok false :status 502 :error "MattermostUnavailable"
                         :message (or (.-message err) "Mattermost request failed.")}))))))

(defn post-note-proposal! [channel-id root-id kipina-url note]
  (let [note-id (or (.-noteId note) (.-id note) "")
        title (or (.-title note) "Knowledge note")
        summary (or (.-summary note) "")
        callback (str kipina-url "/api/bridges/mattermost/action")
        payload #js {:channel_id channel-id
                     :root_id (or root-id "")
                     :message (str "**Proposed knowledge note:** " title "\n\n" summary)
                     :props #js {:attachments
                                 #js [#js {:text "Review this proposed note."
                                           :actions
                                           #js [#js {:id "approve-note" :name "Approve" :type "button"
                                                     :integration #js {:url callback :context #js {:noteId note-id :action "approve"}}}
                                                #js {:id "reject-note" :name "Reject" :type "button"
                                                     :integration #js {:url callback :context #js {:noteId note-id :action "reject"}}}]}]}}]
    (request! "POST" "/api/v4/posts" payload)))

(defn mirror-voice-turn! [channel-id root-id source text]
  (request! "POST" "/api/v4/posts"
            #js {:channel_id channel-id
                 :root_id (or root-id "")
                 :message (str "**Voice turn mirrored** (" (or source "voice") "): " text)}))

(defn- review-note [store oxigraph-url owner-id context] 
  (let [note-id (.-noteId context)
        action (.-action context)]
    (case action
    "approve" (twin/approve-note store oxigraph-url owner-id note-id)
    "reject" (twin/reject-note store oxigraph-url owner-id note-id)
      {:ok false :status 400 :error "InvalidMattermostAction"
       :message "Mattermost action must be approve or reject."})))

(defn- ^:async update-review-post! [body note-id action]
  (let [label (if (= action "approve") "confirmed" "rejected")]
    (js-await (request! "PUT" (str "/api/v4/posts/" (.-post_id body))
                        #js {:message (str "Knowledge note " note-id " " label ".")}))))

(defn- update-failure [response]
  {:ok false :status (or (.-status response) 502)
   :error (or (.-error response) "MattermostUpdateFailed")
   :message (or (.-message response) "Could not update Mattermost post.")})

(defn ^:async handle-button-action [store oxigraph-url owner-id body]
  (let [context (.-context body)
        note-id (.-noteId context)
        action (.-action context)
        result (review-note store oxigraph-url owner-id context)]
    (if-not (:ok result)
      result
      (let [response (js-await (update-review-post! body note-id action))]
        (if (.-ok response) result (update-failure response))))))
