(ns kipina.service.canvas
  "C3 Bounded Context extension (Slice 05 — UR-03 Multi-Modality Understanding & Collaborative Canvas).
   Implements modality transforms (diagram, slides, canvas, audio_transform),
   append-only version lineage, strict owner isolation, and insight promotion to Digital Twin."
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.service.digital-twin :as twin]
            [next.jdbc :as jdbc]))

(def supported-modalities #{"diagram" "slides" "canvas" "audio_transform"})

(defn- new-canvas-id []
  (str "canvas-" (subs (str (random-uuid)) 0 8)))

(defn- format-version [v]
  {:version (:version v)
   :content (:content v)
   :summary (:summary v)
   :createdAt (:created_at v)})

(defn- format-canvas [c versions]
  (let [vs (mapv format-version versions)
        latest (last vs)]
    {:id (:id c)
     :canvasId (:id c)
     :ownerId (:owner_id c)
     :conversationId (:conversation_id c)
     :modality (:modality c)
     :title (:title c)
     :version (:current_version c)
     :content (:content latest)
     :versions vs
     :createdAt (:created_at c)
     :updatedAt (:updated_at c)}))

(defn get-canvas [ds owner-id canvas-id]
  (when-let [c (db/query-one ds ["SELECT * FROM canvases WHERE id = ? AND owner_id = ?"
                                 canvas-id owner-id])]
    (let [vs (db/query ds ["SELECT * FROM canvas_versions WHERE canvas_id = ? AND owner_id = ? ORDER BY version ASC"
                           canvas-id owner-id])]
      (format-canvas c vs))))

(defn list-canvases [ds owner-id]
  (let [rows (db/query ds ["SELECT * FROM canvases WHERE owner_id = ? ORDER BY updated_at DESC, seq DESC"
                           owner-id])]
    (mapv (fn [c]
            (let [vs (db/query ds ["SELECT * FROM canvas_versions WHERE canvas_id = ? AND owner_id = ? ORDER BY version ASC"
                                   (:id c) owner-id])]
              (format-canvas c vs)))
          rows)))

(defn transform-reply!
  "Creates an owner-scoped multimodal canvas artifact at version 1 (@item-05-001, @item-05-005)."
  [ds owner-id {:keys [conversationId modality title content]}]
  (let [cid (str/trim (str (or conversationId "")))
        mod (str/lower-case (str/trim (str (or modality ""))))
        ttl (str/trim (str (or title "")))
        cnt (str/trim (str (or content "")))]
    (cond
      (not (contains? supported-modalities mod))
      {:ok false :status 400 :code "UnsupportedModality"
       :message "Supported modalities are diagram, slides, canvas, and audio_transform."}

      (or (str/blank? ttl) (str/blank? cnt))
      {:ok false :status 400 :code "EmptyCanvas"
       :message "Provide a nonempty title and content to create a canvas."}

      :else
      (let [canvas-id (new-canvas-id)
            now (db/now-iso)
            src-cid (if (str/blank? cid) "standalone" cid)]
        (db/with-write-tx ds
          (fn [tx]
            (jdbc/execute! tx ["INSERT INTO canvases (id, owner_id, conversation_id, modality, title, current_version, created_at, updated_at)
                                VALUES (?, ?, ?, ?, ?, 1, ?, ?)"
                               canvas-id owner-id src-cid mod ttl now now])
            (jdbc/execute! tx ["INSERT INTO canvas_versions (canvas_id, owner_id, version, content, summary, created_at)
                                VALUES (?, ?, 1, ?, ?, ?)"
                               canvas-id owner-id cnt "Initial transform" now])
            (db/append-event-in-tx! tx {:type :ModalityTransformed
                                        :conversation_id src-cid
                                        :owner_id owner-id
                                        :modality mod
                                        :source_ref canvas-id}
                                    {:aggregate-type "canvas" :aggregate-id canvas-id})))
        (let [canvas (get-canvas ds owner-id canvas-id)]
          {:ok true :status 201
           :canvasId canvas-id
           :canvas canvas
           :canvases (list-canvases ds owner-id)
           :message (str "Created " mod " canvas " canvas-id " at version 1.")})))))

(defn save-canvas-edit!
  "Appends a new collaborative canvas version without overwriting prior versions (@item-05-002, @item-05-003)."
  [ds owner-id canvas-id {:keys [content summary]}]
  (let [cnt (str/trim (str (or content "")))
        sum (let [s (str/trim (str (or summary "")))] (when-not (str/blank? s) s))]
    (cond
      (str/blank? cnt)
      {:ok false :status 400 :code "EmptyCanvas"
       :message "Provide nonempty canvas content to save a new version."}

      :else
      (let [res
            (db/with-write-tx ds
              (fn [tx]
                (if-let [c (db/query-one-tx tx ["SELECT * FROM canvases WHERE id = ? AND owner_id = ?"
                                                canvas-id owner-id])]
                  (let [next-ver (inc (long (:current_version c)))
                        now (db/now-iso)]
                    (jdbc/execute! tx ["INSERT INTO canvas_versions (canvas_id, owner_id, version, content, summary, created_at)
                                        VALUES (?, ?, ?, ?, ?, ?)"
                                       canvas-id owner-id next-ver cnt (or sum "Collaborative edit") now])
                    (jdbc/execute! tx ["UPDATE canvases SET current_version = ?, updated_at = ? WHERE id = ? AND owner_id = ?"
                                       next-ver now canvas-id owner-id])
                    (db/append-event-in-tx! tx {:type :CanvasEditRecorded
                                                :conversation_id (:conversation_id c)
                                                :owner_id owner-id
                                                :summary (str "v" next-ver ": " (or sum "Collaborative edit"))}
                                            {:aggregate-type "canvas" :aggregate-id canvas-id})
                    {:found true :version next-ver})
                  {:found false})))]
        (if-not (:found res)
          {:ok false :status 404 :code "UnknownCanvas"
           :message (str "Canvas " canvas-id " was not found for this owner.")}
          (let [canvas (get-canvas ds owner-id canvas-id)
                v (:version res)]
            {:ok true :status 201
             :canvasId canvas-id
             :version v
             :canvas canvas
             :canvases (list-canvases ds owner-id)
             :message (str "Saved canvas " canvas-id " version " v ".")}))))))

(defn promote-canvas-insight!
  "Promotes a summary insight from an owned canvas into a proposed Digital Twin note (@item-05-004)."
  [ds owner-id canvas-id {:keys [title summary]}]
  (if-let [c (get-canvas ds owner-id canvas-id)]
    (let [res (twin/capture-note! ds owner-id
                                  {:title title
                                   :summary summary
                                   :topics (str "canvas, " (:modality c))
                                   :conversationId (:conversationId c)})]
      (if-not (:ok res)
        res
        (do
          (db/with-write-tx ds
            (fn [tx]
              (db/append-event-in-tx! tx {:type :CanvasEditRecorded
                                          :conversation_id (:conversationId c)
                                          :owner_id owner-id
                                          :summary (str "Promoted insight -> " (:noteId res))}
                                      {:aggregate-type "canvas" :aggregate-id canvas-id})))
          (assoc res
                 :canvasId canvas-id
                 :message (str "Captured proposed note " (:noteId res) " from canvas " canvas-id ".")))))
    {:ok false :status 404 :code "UnknownCanvas"
     :message (str "Canvas " canvas-id " was not found for this owner.")}))
