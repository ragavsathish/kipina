(ns kipina.bridge.mattermost
  "Decoupled Mattermost Team Edition chat bridge adapter (ADR-011).
   Keeps Kipinä Core chat-platform-agnostic while supporting:
   - Interactive Approve/Reject Digital Twin note proposals in Mattermost threads
   - In-place Mattermost post updates when a note is confirmed or rejected
   - Mirroring Kipinä Voice turns into the linked Mattermost channel/thread"
  (:require [kipina.service.digital-twin :as dt]))

(defn config-from-env []
  (let [url (.trim (str (or (.-KIPINA_MATTERMOST_URL js/process.env) "")))
        token (.trim (str (or (.-KIPINA_MATTERMOST_BOT_TOKEN js/process.env) "")))]
    {:configured (and (not= url "") (not= token ""))
     :url (if (= url "") nil (.replace url (js/RegExp. "/+$") ""))
     :token (if (= token "") nil token)}))

(defn bridge-status []
  (let [cfg (config-from-env)]
    {:ok true
     :bridge "mattermost"
     :configured (:configured cfg)
     :url (:url cfg)}))

(defn format-note-proposal-post [channel-id root-id kipina-base-url note]
  (let [nid (:noteId note)
        topics (.join (or (:topics note) #js []) ", ")
        callback-url (str (.replace (str kipina-base-url) (js/RegExp. "/+$") "") "/api/bridges/mattermost/action")]
    #js {:channel_id channel-id
         :root_id (or root-id "")
         :message (str "Captured proposed note `" nid "`" (when (not= topics "") (str " (`" topics "`)")) ".")
         :props #js {:attachments
                     #js [#js {:color "#2563EB"
                               :pretext (str "Proposed Digital Twin Note `" nid "`")
                               :title (:title note)
                               :text (:summary note)
                               :actions #js [#js {:id "approve_note"
                                                  :name "Approve Note"
                                                  :style "good"
                                                  :integration #js {:url callback-url
                                                                    :context #js {:noteId nid :action "approve"}}}
                                             #js {:id "reject_note"
                                                  :name "Reject Note"
                                                  :style "danger"
                                                  :integration #js {:url callback-url
                                                                    :context #js {:noteId nid :action "reject"}}}]}]}}))

(defn ^:async mm-request! [cfg method path body]
  (let [res (js-await (js/fetch (str (:url cfg) "/api/v4" path)
                                #js {:method method
                                     :headers #js {"Authorization" (str "Bearer " (:token cfg))
                                                   "Accept" "application/json"
                                                   "Content-Type" "application/json"}
                                     :body (when (some? body) (js/JSON.stringify body))}))
        text (js-await (.text res))
        parsed (try (if (not= text "") (js/JSON.parse text) nil) (catch :default _ nil))]
    {:ok (.-ok res) :status (.-status res) :data parsed :text text}))

(defn ^:async post-note-proposal! [channel-id root-id kipina-base-url note]
  (let [cfg (config-from-env)]
    (if-not (:configured cfg)
      {:ok false :status 503 :error "MattermostNotConfigured" :message "Set KIPINA_MATTERMOST_URL and KIPINA_MATTERMOST_BOT_TOKEN."}
      (js-await (mm-request! cfg "POST" "/posts" (format-note-proposal-post channel-id root-id kipina-base-url note))))))

(defn ^:async mirror-voice-turn! [channel-id root-id topic transcript]
  (let [cfg (config-from-env)]
    (if-not (:configured cfg)
      {:ok false :status 503 :error "MattermostNotConfigured" :message "Set KIPINA_MATTERMOST_URL and KIPINA_MATTERMOST_BOT_TOKEN."}
      (js-await (mm-request! cfg "POST" "/posts"
                             #js {:channel_id channel-id
                                  :root_id (or root-id "")
                                  :message (str "🎙️ **Voice turn mirrored"
                                                (when (and topic (not= topic "")) (str " (`#" topic "`)"))
                                                ":** " transcript)})))))

(defn ^:async handle-button-action [store oxigraph-url owner-id body]
  (let [ctx (or (.-context body) #js {})
        note-id (.trim (str (or (.-noteId ctx) (.-noteId body) "")))
        action (.trim (.toLowerCase (str (or (.-action ctx) (.-action body) ""))))
        post-id (.trim (str (or (.-post_id body) (.-postId body) "")))]
    (cond
      (= note-id "")
      {:ok false :status 400 :error "MissingNoteId" :message "Interactive action requires context.noteId."}

      (and (not= action "approve") (not= action "reject"))
      {:ok false :status 400 :error "UnsupportedAction" :message "Supported Mattermost note actions are 'approve' and 'reject'."}

      :else
      (let [r (if (= action "approve")
                (dt/approve-note store oxigraph-url owner-id note-id)
                (dt/reject-note store oxigraph-url owner-id note-id))]
        (if-not (:ok r)
          r
          (let [badge (if (= action "approve") "✅" "❌")
                label (if (= action "approve") "confirmed" "rejected")
                update-msg (str badge " Digital Twin note `" note-id "` **" label "**.")
                cfg (config-from-env)]
            (when (and (:configured cfg) (not= post-id ""))
              (js-await (mm-request! cfg "PUT" (str "/posts/" post-id)
                                     #js {:id post-id :message update-msg})))
            {:ok true
             :status 200
             :noteId note-id
             :action action
             :note (:note r)
             :update #js {:message update-msg}
             :ephemeral_text update-msg}))))))
