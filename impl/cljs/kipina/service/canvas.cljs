(ns kipina.service.canvas
  (:require [kipina.store :as store]
            [kipina.service.conversation :as conv]))

(def SUPPORTED_MODALITIES #{"diagram" "slides" "canvas" "audio_transform"})

(defn row->version [r]
  {:versionId (.-id r)
   :canvasId (.-canvas_id r)
   :version (.-version r)
   :content (.-content r)
   :summary (.-summary r)
   :createdAt (.-created_at r)})

(defn row->canvas [r versions]
  {:canvasId (.-id r)
   :id (.-id r)
   :ownerId (.-owner_id r)
   :conversationId (.-conversation_id r)
   :modality (.-modality r)
   :title (.-title r)
   :currentVersion (.-current_version r)
   :versions (or versions [])
   :createdAt (.-created_at r)
   :updatedAt (.-updated_at r)})

(defn get-canvas [store owner-id canvas-id]
  (let [cid (.trim (str (or canvas-id "")))
        row (when (not= cid "")
              (.get (.prepare (.-db store) "SELECT * FROM canvas_artifacts WHERE id = ? AND owner_id = ?") cid owner-id))]
    (when row
      (let [vrows (.all (.prepare (.-db store) "SELECT * FROM canvas_versions WHERE canvas_id = ? AND owner_id = ? ORDER BY version ASC") cid owner-id)]
        (row->canvas row (.map vrows row->version))))))

(defn list-canvases [store owner-id canvas-id]
  (let [cid (.trim (str (or canvas-id "")))]
    (if (not= cid "")
      (let [c (get-canvas store owner-id cid)]
        (if c
          {:ok true :status 200 :canvases [c] :canvas c :versions (:versions c) :message "Loaded canvas history."}
          {:ok false :status 404 :error "UnknownCanvas" :message (str "Canvas " cid " was not found for this owner.")}))
      (let [rows (.all (.prepare (.-db store) "SELECT * FROM canvas_artifacts WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC") owner-id)
            canvases (.map rows (fn [r]
                                  (let [vrows (.all (.prepare (.-db store) "SELECT * FROM canvas_versions WHERE canvas_id = ? AND owner_id = ? ORDER BY version ASC") (.-id r) owner-id)]
                                    (row->canvas r (.map vrows row->version)))))]
        {:ok true :status 200 :canvases canvases :canvas (aget canvases 0) :versions (when (aget canvases 0) (:versions (aget canvases 0))) :message "Loaded canvas history."}))))

(defn transform-reply [store owner-id conversation-id modality title content]
  (let [cid (.trim (str (or conversation-id "")))
        mod (.trim (.toLowerCase (str (or modality ""))))
        ttl (.trim (str (or title "")))
        cnt (.trim (str (or content "")))]
    (cond
      (not (contains? SUPPORTED_MODALITIES mod))
      {:ok false
       :status 400
       :error "UnsupportedModality"
       :message "Supported modalities are diagram, slides, canvas, and audio_transform."}

      (or (= ttl "") (= cnt ""))
      {:ok false
       :status 400
       :error "EmptyCanvas"
       :message "Provide a nonempty title and content to create a canvas."}

      (and (not= cid "") (not (conv/get-conversation store owner-id cid)))
      {:ok false
       :status 404
       :error "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}

      :else
      (let [canvas-id (store/new-id "canvas")
            version-id (store/new-id "cver")
            conv-link (when (not= cid "") cid)
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT INTO canvas_artifacts (id, owner_id, conversation_id, modality, title, current_version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, ?, ?)")
                 canvas-id owner-id conv-link mod ttl ts ts)
           (.run (.prepare tx-db "INSERT INTO canvas_versions (id, canvas_id, owner_id, version, content, summary, created_at) VALUES (?, ?, ?, 1, ?, ?, ?)")
                 version-id canvas-id owner-id cnt "Initial transform" ts)
           ((.-appendEvent store) owner-id "canvas" canvas-id "ModalityTransformed"
                                  #js {:canvasId canvas-id
                                       :versionId version-id
                                       :conversationId conv-link
                                       :modality mod
                                       :title ttl
                                       :content cnt
                                       :summary "Initial transform"})))
        (let [created (get-canvas store owner-id canvas-id)]
          {:ok true
           :status 201
           :canvasId canvas-id
           :modality mod
           :version 1
           :canvas created
           :message (str "Created " mod " canvas " canvas-id " at version 1.")})))))

(defn save-canvas-edit [store owner-id canvas-id content summary]
  (let [cid (.trim (str (or canvas-id "")))
        cnt (.trim (str (or content "")))
        sum (let [s (.trim (str (or summary "")))]
              (if (= s "") "Canvas edit" s))
        existing (.get (.prepare (.-db store) "SELECT * FROM canvas_artifacts WHERE id = ? AND owner_id = ?") cid owner-id)]
    (cond
      (not existing)
      {:ok false
       :status 404
       :error "UnknownCanvas"
       :message (str "Canvas " cid " was not found for this owner.")}

      (= cnt "")
      {:ok false
       :status 400
       :error "EmptyCanvas"
       :message "Provide nonempty canvas content to save a new version."}

      :else
      (let [next-ver (inc (.-current_version existing))
            ver-id (store/new-id "cver")
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT INTO canvas_versions (id, canvas_id, owner_id, version, content, summary, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                 ver-id cid owner-id next-ver cnt sum ts)
           (.run (.prepare tx-db "UPDATE canvas_artifacts SET current_version = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 next-ver ts cid owner-id)
           ((.-appendEvent store) owner-id "canvas" cid "CanvasEditRecorded"
                                  #js {:canvasId cid
                                       :versionId ver-id
                                       :version next-ver
                                       :content cnt
                                       :summary sum})))
        (let [updated (get-canvas store owner-id cid)]
          {:ok true
           :status 201
           :canvasId cid
           :version next-ver
           :canvas updated
           :versions (:versions updated)
           :message (str "Saved canvas " cid " version " next-ver ".")})))))

(defn promote-canvas-insight [store owner-id canvas-id title summary]
  (let [cid (.trim (str (or canvas-id "")))
        ttl (.trim (str (or title "")))
        sum (.trim (str (or summary "")))
        canvas (.get (.prepare (.-db store) "SELECT * FROM canvas_artifacts WHERE id = ? AND owner_id = ?") cid owner-id)]
    (cond
      (not canvas)
      {:ok false
       :status 404
       :error "UnknownCanvas"
       :message (str "Canvas " cid " was not found for this owner.")}

      (or (= ttl "") (= sum ""))
      {:ok false
       :status 400
       :error "EmptyNote"
       :message "Provide a nonempty title and summary to capture a knowledge note."}

      :else
      (let [note-id (store/new-id "note")
            ts (store/now-iso)
            topics [(.-modality canvas)]
            conv-id (.-conversation_id canvas)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT INTO knowledge_notes (id, owner_id, title, summary, topics_json, status, source_conversation_id, source_canvas_id, evidence_quote, confidence, system_from, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'proposed', ?, ?, ?, 0.9, ?, ?, ?)")
                 note-id owner-id ttl sum (js/JSON.stringify topics) conv-id cid sum ts ts ts)
           ((.-syncKnowledgeFts store) note-id owner-id)
           ((.-appendEvent store) owner-id "knowledge" note-id "KnowledgeNoteCaptured"
                                  #js {:noteId note-id
                                       :title ttl
                                       :summary sum
                                       :topics topics
                                       :status "proposed"
                                       :sourceConversationId conv-id
                                       :sourceCanvasId cid
                                       :evidenceQuote sum
                                       :confidence 0.9})))
        {:ok true
         :status 201
         :canvasId cid
         :noteId note-id
         :sourceConversationId conv-id
         :message (str "Captured proposed note " note-id " from canvas " cid ".")}))))
