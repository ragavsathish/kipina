(ns kipina.canvas
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.db :as db]
            [kipina.events :as events]
            [kipina.http :as http])
  (:import [java.time Instant]
           [java.util UUID]))

(def modality-uris
  {"diagram"         "ui://diagram/main"
   "slides"          "ui://slides/main"
   "canvas"          "ui://canvas/main"
   "audio_transform" "ui://audio-transform/main"})

(defn- now-iso []
  (str (Instant/now)))

(defn- trim-text [value]
  (str/trim (str (or value ""))))

(defn- format-version [row]
  {:version (:version row)
   :content (:content row)
   :summary (:summary row)
   :createdAt (:created_at row)})

(defn- format-event [row]
  {:id (:id row)
   :eventType (:event_type row)
   :createdAt (:created_at row)
   :payload (or (http/parse-json-map (:payload row)) {})})

(defn- owned-canvas [owner id]
  (first (db/query "SELECT * FROM canvases WHERE id=? AND owner_id=?" id owner)))

(defn- owned-conversation [owner conv-id]
  (first (db/query "SELECT id FROM conversations WHERE id=? AND owner=?" conv-id owner)))

(defn- canvas-versions [canvas-id]
  (mapv format-version
        (db/query "SELECT version,content,summary,created_at FROM canvas_versions WHERE canvas_id=? ORDER BY version ASC"
                  canvas-id)))

(defn- canvas-events [owner canvas-id]
  (mapv format-event
        (db/query "SELECT id,event_type,payload,created_at FROM domain_events WHERE owner_id=? AND aggregate_id=? ORDER BY id ASC"
                  owner canvas-id)))

(defn- owner-event-count [owner]
  (let [row (first (db/query "SELECT COUNT(*) AS cnt FROM domain_events WHERE owner_id=?" owner))]
    (long (or (:cnt row) 0))))

(defn- append-event! [{:keys [owner aggregate-id event-type payload created-at]}]
  (db/exec! "INSERT INTO domain_events(owner_id,aggregate_id,event_type,payload,created_at) VALUES(?,?,?,?,?)"
            owner aggregate-id event-type (json/generate-string payload) created-at))

(defn- canvas-summary [row]
  {:id (:id row)
   :canvasId (:id row)
   :owner (:owner_id row)
   :conversationId (:conversation_id row)
   :modality (:modality row)
   :resourceUri (:resource_uri row)
   :title (:title row)
   :version (:current_version row)
   :currentVersion (:current_version row)
   :createdAt (:created_at row)
   :updatedAt (:updated_at row)})

(defn- canvas-detail [owner row]
  (let [id (:id row)
        versions (canvas-versions id)
        evts (canvas-events owner id)
        latest (:content (last versions))]
    (assoc (canvas-summary row)
           :content latest
           :versions versions
           :events evts)))

(defn- not-found-error [id]
  {:status 404
   :body {:error (str "Canvas " id " was not found for this owner.")}})

(defn- validate-create [owner payload]
  (let [modality (trim-text (:modality payload))
        title (trim-text (:title payload))
        content (trim-text (:content payload))
        conv-id (or (http/blank->nil (:conversationId payload))
                    (http/blank->nil (:sourceConversationId payload)))
        summary (or (http/blank->nil (:summary payload)) "Initial transform")]
    (cond
      (not (contains? modality-uris modality))
      {:status 400
       :body {:error (str "Unsupported modality " modality
                          ". Supported modalities are diagram, slides, canvas, and audio_transform.")}}
      (or (str/blank? title) (str/blank? content))
      {:status 400
       :body {:error "Provide a nonempty title and content to create a canvas."}}
      (and conv-id (nil? (owned-conversation owner conv-id)))
      {:status 404
       :body {:error (str "Conversation " conv-id " was not found for this owner.")}}
      :else
      {:ok {:modality modality
            :resource-uri (get modality-uris modality)
            :title title
            :content content
            :conv-id conv-id
            :summary summary}})))

(defn- insert-canvas-created! [{:keys [owner id spec now]}]
  (db/exec! (str "INSERT INTO canvases(id,owner_id,conversation_id,modality,resource_uri,title,"
                 "current_version,created_at,updated_at) VALUES(?,?,?,?,?,?,1,?,?)")
            id owner (:conv-id spec) (:modality spec) (:resource-uri spec) (:title spec) now now)
  (db/exec! "INSERT INTO canvas_versions(canvas_id,version,content,summary,created_at) VALUES(?,1,?,?,?)"
            id (:content spec) (:summary spec) now)
  (append-event! {:owner owner
                  :aggregate-id id
                  :event-type "CanvasCreated"
                  :payload {:canvasId id
                            :conversationId (:conv-id spec)
                            :modality (:modality spec)
                            :resourceUri (:resource-uri spec)
                            :title (:title spec)
                            :version 1}
                  :created-at now}))

(defn create! [owner payload]
  (let [checked (validate-create owner payload)]
    (if (:status checked)
      checked
      (let [spec (:ok checked)
            id (str (UUID/randomUUID))
            now (now-iso)]
        (db/with-transaction
          (fn [] (insert-canvas-created! {:owner owner :id id :spec spec :now now})))
        (let [detail (canvas-detail owner (owned-canvas owner id))
              msg (str "Created " (:modality spec) " canvas " id " at version 1.")]
          (events/publish! :canvas/created detail)
          {:status 201
           :body (assoc detail :message msg)})))))

(defn list-canvases [owner]
  (let [rows (db/query "SELECT * FROM canvases WHERE owner_id=? ORDER BY created_at DESC, rowid DESC" owner)]
    {:status 200
     :body {:canvases (mapv canvas-summary rows)
            :eventCount (owner-event-count owner)
            :message "Loaded canvas history."}}))

(defn get-canvas [owner id]
  (if-let [row (owned-canvas owner id)]
    {:status 200 :body (canvas-detail owner row)}
    (not-found-error id)))

(defn- insert-version! [{:keys [owner id content summary now]}]
  (let [max-row (first (db/query "SELECT MAX(version) AS max_ver FROM canvas_versions WHERE canvas_id=?" id))
        next-ver (inc (long (or (:max_ver max-row) 0)))]
    (db/exec! "INSERT INTO canvas_versions(canvas_id,version,content,summary,created_at) VALUES(?,?,?,?,?)"
              id next-ver content summary now)
    (db/exec! "UPDATE canvases SET current_version=?,updated_at=? WHERE id=? AND owner_id=?"
              next-ver now id owner)
    (append-event! {:owner owner
                    :aggregate-id id
                    :event-type "CanvasVersionSaved"
                    :payload {:canvasId id :version next-ver :summary summary}
                    :created-at now})
    next-ver))

(defn save-edit! [owner id payload]
  (let [content (trim-text (:content payload))
        summary (http/blank->nil (:summary payload))]
    (cond
      (nil? (owned-canvas owner id))
      (not-found-error id)
      (str/blank? content)
      {:status 400
       :body {:error "Provide nonempty canvas content to save a new version."}}
      :else
      (let [now (now-iso)
            next-ver (db/with-transaction
                       (fn [] (insert-version! {:owner owner :id id :content content :summary summary :now now})))
            body (assoc (canvas-detail owner (owned-canvas owner id))
                        :version next-ver
                        :content content
                        :summary summary
                        :message (str "Saved canvas " id " version " next-ver "."))]
        (events/publish! :canvas/updated body)
        {:status 201
         :body (select-keys body [:id :canvasId :version :content :summary :versions :events :message])}))))

(defn- insert-promotion! [{:keys [owner canvas note-id title summary now]}]
  (let [canvas-id (:id canvas)
        conv-id (:conversation_id canvas)
        topics (json/generate-string [(:modality canvas) "canvas"])]
    (db/exec! (str "INSERT INTO knowledge_notes(id,owner_id,title,summary,topics,person,"
                   "source_conversation_id,source_canvas_id,status,created_at,updated_at) "
                   "VALUES(?,?,?,?,?,?,?,?,'proposed',?,?)")
              note-id owner title summary topics nil conv-id canvas-id now now)
    (append-event! {:owner owner
                    :aggregate-id canvas-id
                    :event-type "CanvasInsightPromoted"
                    :payload {:canvasId canvas-id
                              :noteId note-id
                              :sourceConversationId conv-id
                              :title title}
                    :created-at now})))

(defn promote! [owner id payload]
  (let [title (trim-text (:title payload))
        summary (trim-text (:summary payload))
        canvas (owned-canvas owner id)]
    (cond
      (nil? canvas)
      (not-found-error id)
      (or (str/blank? title) (str/blank? summary))
      {:status 400
       :body {:error "Provide a nonempty title and summary to capture an insight."}}
      :else
      (let [note-id (str (UUID/randomUUID))
            now (now-iso)
            conv-id (:conversation_id canvas)]
        (db/with-transaction
          (fn [] (insert-promotion! {:owner owner :canvas canvas :note-id note-id :title title :summary summary :now now})))
        {:status 201
         :body {:id note-id
                :noteId note-id
                :status "proposed"
                :title title
                :summary summary
                :sourceCanvasId id
                :sourceConversationId conv-id
                :message (str "Captured proposed note " note-id " from canvas " id ".")}}))))
