(ns kipina.whatsapp
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.http :as http]
            [kipina.mattermost :as mm])
  (:import [java.time Instant]
           [java.util UUID]))

(def ^:dynamic *wa-url* ::unset)
(def ^:dynamic *wa-secret* ::unset)

(def ^:private timeout-secs 3)
(def ^:private valid-modes #{"approval_required" "direct"})
(def ^:private jid-pattern #"^[0-9A-Za-z._:-]+@(s\.whatsapp\.net|g\.us)$")
(def ^:private bridge-not-configured-message
  "WhatsApp bridge is not configured. Configure the WhatsApp bridge connection and check GET /api/bridge/whatsapp/status.")
(def ^:private bridge-not-connected-message
  "WhatsApp bridge is not connected. Link your device via GET /api/bridge/whatsapp/qr and check GET /api/bridge/whatsapp/status.")

(defn- config-val [dyn-val env-name]
  (let [raw (if (= dyn-val ::unset) (System/getenv env-name) dyn-val)]
    (http/blank->nil raw)))

(defn- wa-url []
  (some-> (config-val *wa-url* "KIPINA_WHATSAPP_URL")
          (str/replace #"/+$" "")))

(defn- wa-secret []
  (config-val *wa-secret* "KIPINA_WHATSAPP_BRIDGE_SECRET"))

(defn configured? []
  (boolean (wa-url)))

(defn- endpoint-url [path]
  (when-let [base (http/sanitize-http-url (wa-url))]
    (str (str/replace base #"/+$" "") path)))

(defn- sidecar-headers []
  (when-let [secret (wa-secret)]
    {"X-WhatsApp-Token" secret}))

(defn valid-jid? [jid]
  (and (string? jid) (boolean (re-matches jid-pattern jid))))

(defn valid-hmac? [req ^bytes raw-bytes]
  (let [secret (wa-secret)
        sig (http/header-ci (:headers req) "x-kipina-whatsapp-signature")]
    (if (and secret sig)
      (let [expected (str "sha256=" (http/hmac-sha256-hex secret raw-bytes))]
        (http/constant-time-eq? expected (str/lower-case sig)))
      false)))

(defn- ok-status? [code]
  (<= 200 code 299))

(defn- fetch-sidecar-get [path]
  (when-let [url (endpoint-url path)]
    (try
      (http/get-json! url (sidecar-headers) timeout-secs)
      (catch Exception _ nil))))

(defn status []
  (if-not (configured?)
    {:configured false :connected false :deviceJid nil :qrPending false}
    (let [{:keys [status body]} (fetch-sidecar-get "/v1/status")
          connected (and status (ok-status? status) (boolean (:connected body)))]
      {:configured true
       :connected connected
       :deviceJid (when connected (:deviceJid body))
       :qrPending (if (and body (contains? body :qrPending))
                    (boolean (:qrPending body))
                    (not connected))})))

(defn qr []
  (if-not (configured?)
    {:status 503 :body {:error bridge-not-configured-message}}
    (let [{:keys [status body]} (fetch-sidecar-get "/v1/qr")]
      (if (and status (ok-status? status) body)
        {:status 200
         :body {:qrPending (boolean (:qrPending body))
                :qr (or (:qr body) "")
                :connected (boolean (:connected body))}}
        {:status 503 :body {:error bridge-not-connected-message}}))))

(defn- format-route [row]
  (when row
    {:id (:id row)
     :ownerId (:owner_id row)
     :jid (:jid row)
     :mattermostChannelId (:mattermost_channel_id row)
     :channelSlug (:channel_slug row)
     :inbound (not (zero? (long (or (:inbound row) 0))))
     :outboundMode (:outbound_mode row)
     :createdAt (:created_at row)
     :updatedAt (:updated_at row)}))

(defn- format-draft [row]
  (when row
    {:id (:id row)
     :draftId (:id row)
     :ownerId (:owner_id row)
     :routeId (:route_id row)
     :jid (:jid row)
     :mattermostChannelId (:mattermost_channel_id row)
     :mattermostPostId (:mattermost_post_id row)
     :text (:text row)
     :status (:status row)
     :messageId (:external_message_id row)
     :createdAt (:created_at row)
     :updatedAt (:updated_at row)}))

(defn- parse-route-input [payload]
  (let [jid (http/blank->nil (:jid payload))
        channel-id (http/blank->nil (or (:mattermostChannelId payload) (:mattermost_channel_id payload)))
        slug (http/blank->nil (or (:channelSlug payload) (:channel_slug payload)))
        inbound? (if (contains? payload :inbound) (boolean (:inbound payload)) true)
        mode (or (http/blank->nil (or (:outboundMode payload) (:outbound_mode payload)))
                 "approval_required")]
    {:jid jid
     :channel-id channel-id
     :slug slug
     :inbound (if inbound? 1 0)
     :mode mode}))

(defn- route-validation-error [{:keys [jid channel-id mode]}]
  (cond
    (not (valid-jid? jid))
    "Provide a valid WhatsApp JID ending in @s.whatsapp.net or @g.us."
    (nil? channel-id)
    "Provide a nonempty mattermostChannelId for the route."
    (not (contains? valid-modes mode))
    "Unsupported outboundMode. Choose approval_required or direct."
    :else nil))

(defn upsert-route! [owner payload]
  (let [parsed (parse-route-input payload)]
    (if-let [err (route-validation-error parsed)]
      {:status 400 :body {:error err}}
      (let [now (str (Instant/now))
            existing (first (db/query "SELECT id FROM whatsapp_routes WHERE owner_id=? AND jid=?"
                                      owner (:jid parsed)))
            id (or (:id existing) (str (UUID/randomUUID)))]
        (if existing
          (db/exec! (str "UPDATE whatsapp_routes SET mattermost_channel_id=?,channel_slug=?,"
                         "inbound=?,outbound_mode=?,updated_at=? WHERE id=? AND owner_id=?")
                    (:channel-id parsed) (:slug parsed) (:inbound parsed) (:mode parsed) now id owner)
          (db/exec! (str "INSERT INTO whatsapp_routes(id,owner_id,jid,mattermost_channel_id,"
                         "channel_slug,inbound,outbound_mode,created_at,updated_at) "
                         "VALUES(?,?,?,?,?,?,?,?,?)")
                    id owner (:jid parsed) (:channel-id parsed) (:slug parsed)
                    (:inbound parsed) (:mode parsed) now now))
        (let [row (first (db/query "SELECT * FROM whatsapp_routes WHERE id=? AND owner_id=?" id owner))]
          {:status 201 :body (format-route row)})))))

(defn list-routes [owner]
  (mapv format-route
        (db/query "SELECT * FROM whatsapp_routes WHERE owner_id=? ORDER BY created_at, id" owner)))

(defn delete-route! [owner id]
  (let [updated (db/exec! "DELETE FROM whatsapp_routes WHERE id=? AND owner_id=?" id owner)]
    (if (pos? updated)
      {:status 200 :body {:ok true :id id}}
      {:status 404 :body {:error "WhatsApp route was not found for this owner."}})))

(defn list-drafts [owner]
  (mapv format-draft
        (db/query "SELECT * FROM whatsapp_drafts WHERE owner_id=? ORDER BY created_at DESC, rowid DESC" owner)))

(defn- inbound-fields [payload]
  {:jid (http/blank->nil (or (:chat_jid payload) (:chatJid payload) (:jid payload)))
   :sender (or (http/blank->nil (or (:sender_name payload) (:senderName payload)))
               (http/blank->nil (or (:sender_jid payload) (:senderJid payload)))
               "WhatsApp")
   :text (http/blank->nil (:text payload))})

(defn handle-inbound! [payload]
  (let [{:keys [jid sender text]} (inbound-fields payload)
        routes (if (and jid text)
                 (db/query "SELECT * FROM whatsapp_routes WHERE jid=? AND inbound=1" jid)
                 [])]
    (if (empty? routes)
      {:status 200 :body {:ok true :action "dropped"}}
      (let [msg (str "**WhatsApp · " sender ":**\n" text)]
        (doseq [route routes]
          (mm/post-message! (:mattermost_channel_id route) msg))
        {:status 200 :body {:ok true :action "forwarded" :forwarded (count routes)}}))))

(defn- send-via-sidecar! [jid text reply-to-id]
  (if-not (configured?)
    {:ok false}
    (if-let [url (endpoint-url "/v1/messages/send")]
      (try
        (let [payload (cond-> {:to jid :text text}
                        reply-to-id (assoc :reply_to_id reply-to-id))
              {:keys [status body]} (http/post-json! url (sidecar-headers) payload timeout-secs)]
          (if (ok-status? status)
            {:ok true :message-id (:messageId body)}
            {:ok false}))
        (catch Exception _ {:ok false}))
      {:ok false})))

(defn- draft-action [action-id label style draft-id]
  {:id action-id
   :name label
   :type "button"
   :style style
   :context {:action action-id :draftId draft-id}
   :integration {:url "/api/bridge/whatsapp/action"
                 :context {:action action-id :draftId draft-id}}})

(defn- post-approval-card! [channel-id draft-id jid text]
  (let [message (str "**Pending WhatsApp share to `" jid "`:**\n" text)
        props {:attachments
               [{:title (str "Send to " jid "?")
                 :text text
                 :actions [(draft-action "send" "Send to WhatsApp" "primary" draft-id)
                           (draft-action "cancel" "Cancel" "danger" draft-id)]}]}]
    (mm/post-message! channel-id message props)))

(defn- create-approval-draft! [owner route text]
  (let [draft-id (str (UUID/randomUUID))
        now (str (Instant/now))
        channel-id (:mattermost_channel_id route)
        jid (:jid route)]
    (db/exec! (str "INSERT INTO whatsapp_drafts(id,owner_id,route_id,jid,mattermost_channel_id,"
                   "text,status,created_at,updated_at) VALUES(?,?,?,?,?,?,'pending_approval',?,?)")
              draft-id owner (:id route) jid channel-id text now now)
    (let [post (post-approval-card! channel-id draft-id jid text)
          post-id (http/blank->nil (:id post))]
      (when post-id
        (db/exec! "UPDATE whatsapp_drafts SET mattermost_post_id=?,updated_at=? WHERE id=?"
                  post-id now draft-id))
      {:status 202
       :body {:ok true
              :status "pending_approval"
              :draftId draft-id
              :jid jid
              :mattermostChannelId channel-id
              :mattermostPostId post-id}})))

(defn- dispatch-route-send! [owner route text reply-to-id]
  (if (not= "direct" (:outbound_mode route))
    (create-approval-draft! owner route text)
    (let [res (send-via-sidecar! (:jid route) text reply-to-id)]
      (if (:ok res)
        {:status 200 :body {:ok true :status "sent" :messageId (:message-id res) :jid (:jid route)}}
        {:status 503 :body {:error bridge-not-connected-message}}))))

(defn send! [owner payload]
  (let [jid (http/blank->nil (:jid payload))
        text (http/blank->nil (:text payload))
        reply-to-id (http/blank->nil (or (:replyToId payload) (:reply_to_id payload)))]
    (if (or (nil? jid) (nil? text))
      {:status 400 :body {:error "Both jid and text are required to send a WhatsApp message."}}
      (if-let [route (first (db/query "SELECT * FROM whatsapp_routes WHERE owner_id=? AND jid=?" owner jid))]
        (dispatch-route-send! owner route text reply-to-id)
        {:status 403 :body {:error "WhatsApp destination is not allowlisted. Add an allowlisted route via POST /api/bridge/whatsapp/routes."}}))))

(defn- parse-action-fields [payload]
  (let [ctx (if (map? (:context payload)) (:context payload) {})]
    {:action (some-> (or (:action payload) (:action ctx)) http/blank->nil str/lower-case)
     :draft-id (http/blank->nil (or (:draftId payload) (:draft_id payload) (:draftId ctx) (:draft_id ctx)))
     :post-id (http/blank->nil (or (:postId payload) (:post_id payload)))}))

(defn- duplicate-conflict [status]
  {:status 409
   :body {:error (str "WhatsApp draft was already processed (" status ").")
          :status status}})

(defn- cancel-draft! [draft post-id]
  (let [draft-id (:id draft)
        now (str (Instant/now))
        changed (db/exec! "UPDATE whatsapp_drafts SET status='cancelled',updated_at=? WHERE id=? AND status='pending_approval'"
                          now draft-id)]
    (if (zero? changed)
      (duplicate-conflict (:status (first (db/query "SELECT status FROM whatsapp_drafts WHERE id=?" draft-id))))
      (do
        (when-let [pid (or post-id (:mattermost_post_id draft))]
          (mm/update-post! pid (str "**Cancelled WhatsApp share to `" (:jid draft) "`**") "Status: cancelled"))
        {:status 200 :body {:ok true :status "cancelled" :draftId draft-id}}))))

(defn- approve-send-draft! [draft post-id]
  (let [draft-id (:id draft)
        now (str (Instant/now))
        claimed (db/exec! "UPDATE whatsapp_drafts SET status='sending',updated_at=? WHERE id=? AND status='pending_approval'"
                          now draft-id)]
    (if (zero? claimed)
      (duplicate-conflict (:status (first (db/query "SELECT status FROM whatsapp_drafts WHERE id=?" draft-id))))
      (let [res (send-via-sidecar! (:jid draft) (:text draft) nil)]
        (if-not (:ok res)
          (do
            (db/exec! "UPDATE whatsapp_drafts SET status='pending_approval',updated_at=? WHERE id=?" now draft-id)
            {:status 503 :body {:error bridge-not-connected-message}})
          (do
            (db/exec! "UPDATE whatsapp_drafts SET status='sent',external_message_id=?,updated_at=? WHERE id=?"
                      (:message-id res) now draft-id)
            (when-let [pid (or post-id (:mattermost_post_id draft))]
              (mm/update-post! pid (str "**Sent to WhatsApp (`" (:jid draft) "`):**\n" (:text draft)) "Status: sent"))
            {:status 200 :body {:ok true :status "sent" :draftId draft-id :messageId (:message-id res)}}))))))

(defn- dispatch-draft-action! [action draft post-id]
  (cond
    (nil? draft) {:status 404 :body {:error "WhatsApp draft was not found."}}
    (not= "pending_approval" (:status draft)) (duplicate-conflict (:status draft))
    (= "send" action) (approve-send-draft! draft post-id)
    :else (cancel-draft! draft post-id)))

(defn handle-action! [payload]
  (let [{:keys [action draft-id post-id]} (parse-action-fields payload)]
    (cond
      (not (#{"send" "cancel"} action))
      {:status 400 :body {:error "Invalid WhatsApp bridge action. Choose send or cancel."}}
      (nil? draft-id)
      {:status 400 :body {:error "Missing draftId for WhatsApp bridge action."}}
      :else
      (dispatch-draft-action!
       action
       (first (db/query "SELECT * FROM whatsapp_drafts WHERE id=?" draft-id))
       post-id))))
