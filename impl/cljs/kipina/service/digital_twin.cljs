(ns kipina.service.digital-twin
  "Bounded Context #5: Personal Knowledge, Bi-Temporal Digital Twin,
   Human Attribution Lineage, Catch-up Briefings, W3C Export & Raw Bundles."
  (:require ["node:crypto" :refer [createHash]]
            [kipina.oxigraph :as oxigraph]
            [kipina.store :as store]
            [kipina.vocab :as vocab]))

(defn- clean-str [v]
  (if (nil? v)
    ""
    (-> (str v)
        (.replace (js/RegExp. "\\u0000" "g") "")
        (.trim))))

(defn- opt-str [v]
  (let [s (clean-str v)]
    (when (not= s "") s)))

(defn- valid-owner? [owner-id]
  (not= (clean-str owner-id) ""))

(defn- sha256-hex [text]
  (-> (createHash "sha256")
      (.update (str (or text "")) "utf8")
      (.digest "hex")))

(defn- normalize-topics [raw]
  (let [parts (cond
                (js/Array.isArray raw)
                (.map raw (fn [x] (clean-str x)))

                (= (js/typeof raw) "string")
                (.map (.split (clean-str raw) ",") (fn [x] (clean-str x)))

                :else
                #js [])
        seen (js/Set.)
        out #js []]
    (doseq [p parts]
      (when (and (not= p "") (not (.has seen p)))
        (.add seen p)
        (.push out p)))
    out))

(defn- parse-int-opt [v]
  (when (and (not (nil? v)) (not= (clean-str v) ""))
    (let [n (js/Number v)]
      (when (js/Number.isFinite n)
        (js/Math.trunc n)))))

(defn- parse-conf-opt [v default-val]
  (if (or (nil? v) (= (clean-str v) ""))
    default-val
    (let [n (js/Number v)]
      (if (js/Number.isFinite n)
        (js/Math.max 0 (js/Math.min 1 n))
        default-val))))

(defn- row->attribution [r]
  {:attributionId (.-id r)
   :id (.-id r)
   :noteId (.-note_id r)
   :ownerId (.-owner_id r)
   :person (.-person r)
   :avatarUrl (.-avatar_url r)
   :source (.-source r)
   :conference (.-conference r)
   :url (.-url r)
   :createdAt (.-created_at r)})

(defn- row->note [r attrs]
  {:noteId (.-id r)
   :id (.-id r)
   :ownerId (.-owner_id r)
   :title (.-title r)
   :summary (.-summary r)
   :topics (store/parse-json-safe (.-topics_json r) #js [])
   :status (.-status r)
   :sourceConversationId (.-source_conversation_id r)
   :sourceCanvasId (.-source_canvas_id r)
   :evidenceQuote (.-evidence_quote r)
   :evidenceStart (.-evidence_start r)
   :evidenceEnd (.-evidence_end r)
   :confidence (.-confidence r)
   :supersedesNoteId (.-supersedes_note_id r)
   :supersededBy (.-superseded_by_note_id r)
   :validFrom (.-valid_from r)
   :validThrough (.-valid_through r)
   :validTo (.-valid_through r)
   :systemFrom (.-system_from r)
   :systemTo (.-system_to r)
   :createdAt (.-created_at r)
   :updatedAt (.-updated_at r)
   :attributions (or attrs #js [])})

(defn- fetch-attrs-map [db owner-id]
  (let [rows (.all (.prepare db "SELECT * FROM note_attributions WHERE owner_id = ? ORDER BY created_at ASC, rowid ASC") owner-id)
        by-note (js/Map.)]
    (doseq [r rows]
      (let [nid (.-note_id r)
            attr (row->attribution r)
            arr (or (.get by-note nid) #js [])]
        (.push arr attr)
        (.set by-note nid arr)))
    by-note))

(defn- hydrate-note [db owner-id row]
  (when row
    (let [arows (.all (.prepare db "SELECT * FROM note_attributions WHERE note_id = ? AND owner_id = ? ORDER BY created_at ASC, rowid ASC")
                      (.-id row) owner-id)]
      (row->note row (.map arows row->attribution)))))

(defn- hydrate-notes-batch [db owner-id rows]
  (if (or (nil? rows) (zero? (.-length rows)))
    #js []
    (let [attr-map (fetch-attrs-map db owner-id)]
      (.map rows (fn [r] (row->note r (or (.get attr-map (.-id r)) #js [])))))))

(defn- build-fts-query [raw-q]
  (let [cleaned (clean-str raw-q)
        tokens (.match cleaned (js/RegExp. "[\\p{L}\\p{N}_]+" "gu"))]
    (when (and tokens (> (.-length tokens) 0))
      (.join (.map tokens (fn [t] (str "\"" (.replace t (js/RegExp. "\"" "g") "\"\"") "\"*"))) " "))))

(defn- compute-topic-counts [db owner-id include-superseded?]
  (let [sql (if include-superseded?
              "SELECT topics_json FROM knowledge_notes WHERE owner_id = ?"
              "SELECT topics_json FROM knowledge_notes WHERE owner_id = ? AND status != 'superseded'")
        rows (.all (.prepare db sql) owner-id)
        counts (js/Map.)]
    (doseq [r rows]
      (let [topics (store/parse-json-safe (.-topics_json r) #js [])]
        (doseq [t topics]
          (let [clean-t (clean-str t)]
            (when (not= clean-t "")
              (.set counts clean-t (inc (or (.get counts clean-t) 0))))))))
    (let [out #js []]
      (.forEach counts (fn [cnt topic-name]
                         (.push out {:topic topic-name :count cnt})))
      (.sort out (fn [a b]
                   (let [dc (- (:count b) (:count a))]
                     (if (not= dc 0)
                       dc
                       (.localeCompare (:topic a) (:topic b))))))
      out)))

(defn get-note [store owner-id note-id]
  (when (valid-owner? owner-id)
    (let [db (.-db store)
          nid (clean-str note-id)
          row (when (not= nid "")
                (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (hydrate-note db owner-id row))))

(defn get-note-history [store owner-id note-id]
  (when (valid-owner? owner-id)
    (let [db (.-db store)
          nid (clean-str note-id)
          start-row (when (not= nid "")
                      (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (when start-row
        (let [seen-back (js/Set. #js [nid])
              root-row (loop [cur start-row]
                         (let [prev-id (.-supersedes_note_id cur)]
                           (if (and prev-id (not (.has seen-back prev-id)))
                             (let [prev-row (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") prev-id owner-id)]
                               (if prev-row
                                 (do (.add seen-back prev-id)
                                     (recur prev-row))
                                 cur))
                             cur)))
              seen-fwd (js/Set.)
              chain-rows #js []]
          (loop [cur root-row]
            (when (and cur (not (.has seen-fwd (.-id cur))))
              (.add seen-fwd (.-id cur))
              (.push chain-rows cur)
              (let [next-id (.-superseded_by_note_id cur)
                    next-row (if next-id
                               (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") next-id owner-id)
                               (.get (.prepare db "SELECT * FROM knowledge_notes WHERE supersedes_note_id = ? AND owner_id = ? ORDER BY created_at ASC, rowid ASC") (.-id cur) owner-id))]
                (when next-row
                  (recur next-row)))))
          (let [history (hydrate-notes-batch db owner-id chain-rows)
                current (hydrate-note db owner-id start-row)]
            {:ok true
             :status 200
             :noteId nid
             :note current
             :history history
             :message (str "Loaded history for note " nid ".")}))))))

(defn search-knowledge [store owner-id params]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to search knowledge notes."}
    (let [db (.-db store)
          p (or params #js {})
          q (clean-str (.-q p))
          topic (clean-str (.-topic p))
          person (clean-str (.-person p))
          status-raw (.toLowerCase (clean-str (.-status p)))
          inc-sup-raw (.toLowerCase (clean-str (.-includeSuperseded p)))
          inc-sup? (or (= (.-includeSuperseded p) true)
                       (= inc-sup-raw "true")
                       (= inc-sup-raw "1")
                       (= status-raw "superseded")
                       (= status-raw "all"))
          clauses #js ["kn.owner_id = ?"]
          sql-params #js [owner-id]]
      (cond
        (= status-raw "all") nil
        (= status-raw "active") (.push clauses "kn.status != 'superseded'")
        (not= status-raw "") (do (.push clauses "LOWER(kn.status) = ?")
                                 (.push sql-params status-raw))
        (not inc-sup?) (.push clauses "kn.status != 'superseded'"))
      (when (not= person "")
        (.push clauses "EXISTS (SELECT 1 FROM note_attributions na WHERE na.note_id = kn.id AND na.owner_id = kn.owner_id AND LOWER(na.person) LIKE ?)")
        (.push sql-params (str "%" (.toLowerCase person) "%")))
      (let [rows (if (not= q "")
                   (let [fts-q (build-fts-query q)]
                     (if fts-q
                       (try
                         (let [fts-clauses (.slice clauses)
                               fts-params (.slice sql-params)]
                           (.push fts-clauses "kf.owner_id = ?")
                           (.push fts-params owner-id)
                           (.push fts-clauses "knowledge_fts MATCH ?")
                           (.push fts-params fts-q)
                           (let [sql (str "SELECT kn.* FROM knowledge_fts kf "
                                          "JOIN knowledge_notes kn ON kn.id = kf.note_id AND kn.owner_id = kf.owner_id "
                                          "WHERE " (.join fts-clauses " AND ")
                                          " ORDER BY kn.updated_at DESC, kn.rowid DESC")
                                 stmt (.prepare db sql)]
                             (.apply (.-all stmt) stmt fts-params)))
                         (catch :default _err
                           (let [like-pat (str "%" (.toLowerCase q) "%")
                                 like-clauses (.slice clauses)
                                 like-params (.slice sql-params)]
                             (.push like-clauses "(LOWER(kn.title) LIKE ? OR LOWER(kn.summary) LIKE ? OR LOWER(kn.topics_json) LIKE ? OR EXISTS (SELECT 1 FROM note_attributions na2 WHERE na2.note_id = kn.id AND na2.owner_id = kn.owner_id AND (LOWER(na2.person) LIKE ? OR LOWER(na2.source) LIKE ?)))")
                             (.push like-params like-pat like-pat like-pat like-pat like-pat)
                             (let [sql (str "SELECT kn.* FROM knowledge_notes kn WHERE " (.join like-clauses " AND ") " ORDER BY kn.updated_at DESC, kn.rowid DESC")
                                   stmt (.prepare db sql)]
                               (.apply (.-all stmt) stmt like-params)))))
                       (let [like-pat (str "%" (.toLowerCase q) "%")
                             like-clauses (.slice clauses)
                             like-params (.slice sql-params)]
                         (.push like-clauses "(LOWER(kn.title) LIKE ? OR LOWER(kn.summary) LIKE ? OR LOWER(kn.topics_json) LIKE ? OR EXISTS (SELECT 1 FROM note_attributions na2 WHERE na2.note_id = kn.id AND na2.owner_id = kn.owner_id AND (LOWER(na2.person) LIKE ? OR LOWER(na2.source) LIKE ?)))")
                         (.push like-params like-pat like-pat like-pat like-pat like-pat)
                         (let [sql (str "SELECT kn.* FROM knowledge_notes kn WHERE " (.join like-clauses " AND ") " ORDER BY kn.updated_at DESC, kn.rowid DESC")
                               stmt (.prepare db sql)]
                           (.apply (.-all stmt) stmt like-params)))))
                   (let [sql (str "SELECT kn.* FROM knowledge_notes kn WHERE " (.join clauses " AND ") " ORDER BY kn.updated_at DESC, kn.rowid DESC")
                         stmt (.prepare db sql)]
                     (.apply (.-all stmt) stmt sql-params)))
            filtered-rows (if (= topic "")
                            rows
                            (let [target-lower (.toLowerCase topic)]
                              (.filter rows (fn [r]
                                              (let [tlist (store/parse-json-safe (.-topics_json r) #js [])]
                                                (.some tlist (fn [t] (= (.toLowerCase (clean-str t)) target-lower))))))))
            notes (hydrate-notes-batch db owner-id filtered-rows)
            topics (compute-topic-counts db owner-id inc-sup?)]
        {:ok true
         :status 200
         :notes notes
         :topics topics
         :message "Loaded personal knowledge notes."}))))

(defn capture-note [store oxigraph-url owner-id title summary topics conversation-id opts]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to capture knowledge notes."}
    (let [db (.-db store)
          clean-title (clean-str title)
          clean-summary (clean-str summary)
          clean-topics (normalize-topics topics)
          conv-id (opt-str conversation-id)
          options (or opts #js {})
          canvas-id (opt-str (.-sourceCanvasId options))
          ev-quote (opt-str (or (.-evidenceQuote options) (.-quote options)))
          ev-start (parse-int-opt (.-evidenceStart options))
          ev-end (parse-int-opt (.-evidenceEnd options))
          conf (parse-conf-opt (.-confidence options) 0.9)
          valid-from (opt-str (.-validFrom options))]
      (cond
        (or (= clean-title "") (= clean-summary ""))
        {:ok false
         :status 400
         :error "EmptyNote"
         :message "Provide a nonempty title and summary to capture a knowledge note."}

        (and conv-id (not (.get (.prepare db "SELECT id FROM conversations WHERE id = ? AND owner_id = ?") conv-id owner-id)))
        {:ok false
         :status 404
         :error "UnknownConversation"
         :message (str "Conversation " conv-id " was not found for this owner.")}

        (and canvas-id (not (.get (.prepare db "SELECT id FROM canvas_artifacts WHERE id = ? AND owner_id = ?") canvas-id owner-id)))
        {:ok false
         :status 404
         :error "UnknownCanvas"
         :message (str "Canvas " canvas-id " was not found for this owner.")}

        :else
        (let [note-id (store/new-id "note")
              payload #js {:noteId note-id
                           :title clean-title
                           :summary clean-summary
                           :topics clean-topics
                           :status "proposed"
                           :sourceConversationId conv-id
                           :sourceCanvasId canvas-id
                           :evidenceQuote ev-quote
                           :evidenceStart ev-start
                           :evidenceEnd ev-end
                           :confidence conf
                           :supersedesNoteId nil
                           :validFrom valid-from}]
          ((.-withTx store)
           (fn [tx-db]
             (let [evt ((.-appendEvent store) owner-id "knowledge" note-id "KnowledgeNoteCaptured" payload)
                   ts (:createdAt evt)]
               (.run (.prepare tx-db "INSERT INTO knowledge_notes (id, owner_id, title, summary, topics_json, status, source_conversation_id, source_canvas_id, evidence_quote, evidence_start, evidence_end, confidence, supersedes_note_id, valid_from, system_from, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'proposed', ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?)")
                     note-id owner-id clean-title clean-summary (js/JSON.stringify clean-topics)
                     conv-id canvas-id ev-quote ev-start ev-end conf valid-from ts ts ts)
               ((.-syncKnowledgeFts store) note-id owner-id))))
          (let [created (get-note store owner-id note-id)]
            (oxigraph/sync-notes! oxigraph-url #js [created])
            {:ok true
             :status 201
             :noteId note-id
             :id note-id
             :note created
             :message (str "Captured proposed note " note-id ".")}))))))

(defn approve-note [store oxigraph-url owner-id note-id]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to approve knowledge notes."}
    (let [db (.-db store)
          nid (clean-str note-id)
          existing (when (not= nid "")
                     (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (cond
        (not existing)
        {:ok false
         :status 404
         :error "UnknownNote"
         :message (str "Knowledge note " nid " was not found for this owner.")}

        (not= (.-status existing) "proposed")
        {:ok false
         :status 409
         :error "NoteAlreadyReviewed"
         :message (str "Knowledge note " nid " has already been reviewed (" (.-status existing) ").")}

        :else
        (do
          ((.-withTx store)
           (fn [tx-db]
             (let [evt ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteConfirmed" #js {:noteId nid})
                   ts (:createdAt evt)]
               (.run (.prepare tx-db "UPDATE knowledge_notes SET status = 'confirmed', valid_from = COALESCE(valid_from, ?), updated_at = ? WHERE id = ? AND owner_id = ?")
                     ts ts nid owner-id))))
          (let [updated (get-note store owner-id nid)]
            (oxigraph/sync-notes! oxigraph-url #js [updated])
            {:ok true
             :status 200
             :noteId nid
             :note updated
             :message (str "Confirmed note " nid ".")}))))))

(defn reject-note [store oxigraph-url owner-id note-id]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to reject knowledge notes."}
    (let [db (.-db store)
          nid (clean-str note-id)
          existing (when (not= nid "")
                     (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (cond
        (not existing)
        {:ok false
         :status 404
         :error "UnknownNote"
         :message (str "Knowledge note " nid " was not found for this owner.")}

        (not= (.-status existing) "proposed")
        {:ok false
         :status 409
         :error "NoteAlreadyReviewed"
         :message (str "Knowledge note " nid " has already been reviewed (" (.-status existing) ").")}

        :else
        (do
          ((.-withTx store)
           (fn [tx-db]
             (let [evt ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteRejected" #js {:noteId nid})
                   ts (:createdAt evt)]
               (.run (.prepare tx-db "UPDATE knowledge_notes SET status = 'rejected', updated_at = ? WHERE id = ? AND owner_id = ?")
                     ts nid owner-id))))
          (let [updated (get-note store owner-id nid)]
            (oxigraph/sync-notes! oxigraph-url #js [updated])
            {:ok true
             :status 200
             :noteId nid
             :note updated
             :message (str "Rejected note " nid ".")}))))))

(defn correct-evidence [store owner-id note-id quote start end]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to edit evidence."}
    (let [db (.-db store)
          nid (clean-str note-id)
          clean-quote (clean-str quote)
          s (parse-int-opt start)
          e (parse-int-opt end)
          existing (when (not= nid "")
                     (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (cond
        (not existing)
        {:ok false
         :status 404
         :error "UnknownNote"
         :message (str "Knowledge note " nid " was not found for this owner.")}

        (not= (.-status existing) "proposed")
        {:ok false
         :status 409
         :error "NoteAlreadyReviewed"
         :message (str "Evidence can only be corrected while note " nid " is proposed.")}

        (= clean-quote "")
        {:ok false
         :status 400
         :error "EmptyEvidence"
         :message "Provide a nonempty evidence quote."}

        (and (not (nil? s)) (not (nil? e)) (< e s))
        {:ok false
         :status 400
         :error "InvalidEvidenceSpan"
         :message "Evidence end offset must be greater than or equal to start offset."}

        :else
        (do
          ((.-withTx store)
           (fn [tx-db]
             (let [evt ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteEvidenceCorrected"
                                              #js {:noteId nid :quote clean-quote :start s :end e})
                   ts (:createdAt evt)]
               (.run (.prepare tx-db "UPDATE knowledge_notes SET evidence_quote = ?, evidence_start = ?, evidence_end = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                     clean-quote s e ts nid owner-id)
               ((.-syncKnowledgeFts store) nid owner-id))))
          (let [updated (get-note store owner-id nid)]
            {:ok true
             :status 200
             :noteId nid
             :note updated
             :message (str "Updated evidence quote on note " nid ".")}))))))

(defn supersede-note [store oxigraph-url owner-id note-id title summary]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to supersede knowledge notes."}
    (let [db (.-db store)
          nid (clean-str note-id)
          clean-title (clean-str title)
          clean-summary (clean-str summary)
          existing (when (not= nid "")
                     (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (cond
        (not existing)
        {:ok false
         :status 404
         :error "UnknownNote"
         :message (str "Knowledge note " nid " was not found for this owner.")}

        (not= (.-status existing) "confirmed")
        {:ok false
         :status 409
         :error "NoteNotConfirmed"
         :message "Only confirmed notes can be superseded."}

        (or (= clean-title "") (= clean-summary ""))
        {:ok false
         :status 400
         :error "EmptyNote"
         :message "Provide a nonempty replacement title and summary."}

        :else
        (let [new-note-id (store/new-id "note")
              inherited-topics (store/parse-json-safe (.-topics_json existing) #js [])
              conv-id (.-source_conversation_id existing)
              canvas-id (.-source_canvas_id existing)
              conf (or (.-confidence existing) 0.9)]
          ((.-withTx store)
           (fn [tx-db]
             (let [sup-evt ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteSuperseded"
                                                  #js {:noteId nid :supersededBy new-note-id})
                   sup-ts (:createdAt sup-evt)
                   cap-evt ((.-appendEvent store) owner-id "knowledge" new-note-id "KnowledgeNoteCaptured"
                                                  #js {:noteId new-note-id
                                                       :title clean-title
                                                       :summary clean-summary
                                                       :topics inherited-topics
                                                       :status "proposed"
                                                       :sourceConversationId conv-id
                                                       :sourceCanvasId canvas-id
                                                       :confidence conf
                                                       :supersedesNoteId nid})
                   cap-ts (:createdAt cap-evt)]
               (.run (.prepare tx-db "UPDATE knowledge_notes SET status = 'superseded', superseded_by_note_id = ?, valid_through = ?, system_to = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                     new-note-id sup-ts sup-ts sup-ts nid owner-id)
               (.run (.prepare tx-db "INSERT INTO knowledge_notes (id, owner_id, title, summary, topics_json, status, source_conversation_id, source_canvas_id, confidence, supersedes_note_id, system_from, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'proposed', ?, ?, ?, ?, ?, ?, ?)")
                     new-note-id owner-id clean-title clean-summary (js/JSON.stringify inherited-topics)
                     conv-id canvas-id conf nid cap-ts cap-ts cap-ts)
               ((.-syncKnowledgeFts store) new-note-id owner-id))))
          (let [prior-note (get-note store owner-id nid)
                new-note (get-note store owner-id new-note-id)]
            (oxigraph/sync-notes! oxigraph-url #js [prior-note new-note])
            {:ok true
             :status 201
             :noteId nid
             :newNoteId new-note-id
             :priorNote prior-note
             :newNote new-note
             :note new-note
             :message (str "Superseded note " nid " with " new-note-id ".")}))))))

(defn attribute-note-source [store oxigraph-url owner-id note-id person avatar-url source conference url]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to credit sources."}
    (let [db (.-db store)
          nid (clean-str note-id)
          clean-person (clean-str person)
          clean-avatar (opt-str avatar-url)
          clean-source (clean-str source)
          clean-conf (opt-str conference)
          clean-url (clean-str url)
          existing (when (not= nid "")
                     (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
      (cond
        (not existing)
        {:ok false
         :status 404
         :error "UnknownNote"
         :message (str "Knowledge note " nid " was not found for this owner.")}

        (or (= clean-person "")
            (= clean-source "")
            (not (vocab/valid-http-url? clean-url))
            (and clean-avatar (not (vocab/valid-http-url? clean-avatar))))
        {:ok false
         :status 400
         :error "InvalidSource"
         :message "Provide a person name, source title, and valid external link."}

        :else
        (let [attr-id (store/new-id "attr")]
          ((.-withTx store)
           (fn [tx-db]
             (let [evt ((.-appendEvent store) owner-id "knowledge" nid "NoteAttributionRecorded"
                                              #js {:attributionId attr-id
                                                   :noteId nid
                                                   :person clean-person
                                                   :avatarUrl clean-avatar
                                                   :source clean-source
                                                   :conference clean-conf
                                                   :url clean-url})
                   ts (:createdAt evt)]
               (.run (.prepare tx-db "INSERT INTO note_attributions (id, note_id, owner_id, person, avatar_url, source, conference, url, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                     attr-id nid owner-id clean-person clean-avatar clean-source clean-conf clean-url ts)
               ((.-syncKnowledgeFts store) nid owner-id))))
          (let [updated (get-note store owner-id nid)]
            (oxigraph/sync-notes! oxigraph-url #js [updated])
            {:ok true
             :status 201
             :noteId nid
             :attributionId attr-id
             :note updated
             :message (str "Credited " clean-person " on note " nid ".")}))))))

(defn read-catch-up-briefing [store owner-id since]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to read your catch-up briefing."}
    (let [db (.-db store)
          since-clean (clean-str since)
          has-since? (not= since-clean "")
          conv-rows (if has-since?
                      (.all (.prepare db "SELECT * FROM conversations WHERE owner_id = ? AND updated_at >= ? ORDER BY updated_at DESC, rowid DESC LIMIT 50") owner-id since-clean)
                      (.all (.prepare db "SELECT * FROM conversations WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC LIMIT 50") owner-id))
          sessions (.map conv-rows
                         (fn [c]
                           (let [cnt (.-cnt (.get (.prepare db "SELECT COUNT(*) AS cnt FROM turns WHERE conversation_id = ? AND owner_id = ? AND aborted = 0") (.-id c) owner-id))]
                             {:conversationId (.-id c)
                              :id (.-id c)
                              :title (.-title c)
                              :turnCount cnt
                              :createdAt (.-created_at c)
                              :updatedAt (.-updated_at c)})))
          task-rows (if has-since?
                      (.all (.prepare db "SELECT * FROM tasks WHERE owner_id = ? AND updated_at >= ? ORDER BY updated_at DESC, rowid DESC LIMIT 50") owner-id since-clean)
                      (.all (.prepare db "SELECT * FROM tasks WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC LIMIT 50") owner-id))
          tasks-list (.map task-rows
                           (fn [t]
                             {:taskId (.-id t)
                              :id (.-id t)
                              :workspace (.-workspace t)
                              :instruction (.-instruction t)
                              :status (.-status t)
                              :phase (.-phase t)
                              :createdAt (.-created_at t)
                              :updatedAt (.-updated_at t)}))
          note-rows (if has-since?
                      (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? AND status IN ('confirmed', 'superseded') AND updated_at >= ? ORDER BY updated_at DESC, rowid DESC LIMIT 50") owner-id since-clean)
                      (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? AND status IN ('confirmed', 'superseded') ORDER BY updated_at DESC, rowid DESC LIMIT 50") owner-id))
          decision-changes (.map note-rows
                                 (fn [n]
                                   {:noteId (.-id n)
                                    :id (.-id n)
                                    :title (.-title n)
                                    :summary (.-summary n)
                                    :status (.-status n)
                                    :supersedesNoteId (.-supersedes_note_id n)
                                    :supersededBy (.-superseded_by_note_id n)
                                    :validFrom (.-valid_from n)
                                    :validThrough (.-valid_through n)
                                    :createdAt (.-created_at n)
                                    :updatedAt (.-updated_at n)}))
          superseded-notes (.filter decision-changes (fn [d] (= (:status d) "superseded")))
          attr-rows (if has-since?
                      (.all (.prepare db "SELECT * FROM note_attributions WHERE owner_id = ? AND created_at >= ? ORDER BY created_at DESC, rowid DESC LIMIT 50") owner-id since-clean)
                      (.all (.prepare db "SELECT * FROM note_attributions WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC LIMIT 50") owner-id))
          attr-sources (.map attr-rows row->attribution)
          evt-rows (if has-since?
                     (.all (.prepare db "SELECT seq, event_id, aggregate_id, event_type, created_at FROM domain_events WHERE owner_id = ? AND created_at >= ? ORDER BY seq DESC LIMIT 25") owner-id since-clean)
                     (.all (.prepare db "SELECT seq, event_id, aggregate_id, event_type, created_at FROM domain_events WHERE owner_id = ? ORDER BY seq DESC LIMIT 25") owner-id))
          recent-events (.map evt-rows
                              (fn [e]
                                {:seq (.-seq e)
                                 :eventId (.-event_id e)
                                 :event_id (.-event_id e)
                                 :event_type (.-event_type e)
                                 :aggregate_id (.-aggregate_id e)
                                 :created_at (.-created_at e)}))
          summary-str (str "Since " (if has-since? since-clean "workspace start") ": "
                           (.-length sessions) " session(s), "
                           (.-length tasks-list) " task(s), "
                           (.-length decision-changes) " decision change(s), "
                           (.-length attr-sources) " credited source(s).")]
      {:ok true
       :status 200
       :readOnly true
       :since (when has-since? since-clean)
       :summary summary-str
       :sessions sessions
       :tasks tasks-list
       :decisionChanges decision-changes
       :supersededNotes superseded-notes
       :attributedSources attr-sources
       :events recent-events
       :message "Loaded catch-up briefing."})))

(defn export-knowledge [store owner-id format]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to export personal knowledge."}
    (let [db (.-db store)
          fmt-raw (.toLowerCase (clean-str format))
          fmt (if (= fmt-raw "") "jsonld" fmt-raw)]
      (cond
        (and (not= fmt "jsonld") (not= fmt "nquads"))
        {:ok false
         :status 400
         :error "InvalidExportFormat"
         :message "Supported export formats are 'jsonld' and 'nquads'."}

        :else
        (let [rows (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? ORDER BY created_at ASC, rowid ASC") owner-id)
              notes (hydrate-notes-batch db owner-id rows)]
          (if (= fmt "jsonld")
            {:ok true
             :status 200
             :format "jsonld"
             :contentType "application/ld+json; charset=utf-8"
             :body (str (js/JSON.stringify (vocab/export-jsonld notes) nil 2) "\n")}
            {:ok true
             :status 200
             :format "nquads"
             :contentType "application/n-quads; charset=utf-8"
             :body (vocab/export-nquads notes)}))))))

(defn- text-mentions-topic? [txt topic-lower topic-slug]
  (let [s (.toLowerCase (clean-str txt))]
    (if (= s "")
      false
      (let [esc-topic (.replace topic-lower (js/RegExp. "[.*+?^${}()|[\\]\\\\]" "g") "\\$&")
            esc-slug (.replace topic-slug (js/RegExp. "[.*+?^${}()|[\\]\\\\]" "g") "\\$&")
            re1 (js/RegExp. (str "(?:^|[^a-z0-9_-])#?" esc-topic "(?:$|[^a-z0-9_-])"))
            re2 (js/RegExp. (str "(?:^|[^a-z0-9_-])#?" esc-slug "(?:$|[^a-z0-9_-])"))]
        (or (.test re1 s) (.test re2 s))))))

(defn- note-matches-topic? [note topic-lower topic-slug]
  (let [topics (or (:topics note) #js [])]
    (.some topics (fn [t]
                    (let [ct (clean-str t)]
                      (or (= (.toLowerCase ct) topic-lower)
                          (= (vocab/slugify ct) topic-slug)))))))

(defn- make-bundle-file [rel-path content]
  {:path rel-path
   :content content
   :sha256 (sha256-hex content)
   :bytes (js/Buffer.byteLength content "utf8")})

(defn- render-interview-md [conv turns topic]
  (let [lines #js [(str "# " (.-title conv))
                   ""
                   (str "- **Conversation ID:** `" (.-id conv) "`")
                   (str "- **Topic:** `" topic "`")
                   (str "- **Owner:** `" (.-owner_id conv) "`")
                   (str "- **Created:** `" (.-created_at conv) "`")
                   ""
                   "## Verbatim Transcript"
                   ""]]
    (if (zero? (.-length turns))
      (.push lines "_No turns recorded._")
      (doseq [t turns]
        (.push lines (str "### " (.-seq t) ". " (.-author t) " (" (.-modality t) ") — " (.-created_at t)))
        (.push lines "")
        (.push lines (.-message t))
        (.push lines "")))
    (str (.join lines "\n") "\n")))

(defn- render-note-md [note]
  (let [lines #js [(str "# " (:title note))
                   ""
                   (str "- **Note ID:** `" (:noteId note) "`")
                   (str "- **Status:** `" (:status note) "`")
                   (str "- **Topics:** " (.join (or (:topics note) #js []) ", "))
                   (str "- **Created:** `" (:createdAt note) "`")]]
    (when (:sourceConversationId note)
      (.push lines (str "- **Source Conversation:** `" (:sourceConversationId note) "`")))
    (when (:sourceCanvasId note)
      (.push lines (str "- **Source Canvas:** `" (:sourceCanvasId note) "`")))
    (when (:supersedesNoteId note)
      (.push lines (str "- **Supersedes:** `" (:supersedesNoteId note) "`")))
    (when (:supersededBy note)
      (.push lines (str "- **Superseded By:** `" (:supersededBy note) "`")))
    (when (:evidenceQuote note)
      (.push lines (str "- **Evidence Quote:** > " (:evidenceQuote note))))
    (.push lines "")
    (.push lines "## Summary")
    (.push lines "")
    (.push lines (:summary note))
    (.push lines "")
    (when (> (.-length (:attributions note)) 0)
      (.push lines "## Attributions")
      (.push lines "")
      (doseq [a (:attributions note)]
        (.push lines (str "- **" (:person a) "** — [" (:source a) "](" (:url a) ")"
                          (when (:conference a) (str " (" (:conference a) ")"))))))
    (str (.join lines "\n") "\n")))

(defn- render-source-md [attr]
  (let [lines #js [(str "# " (:person attr) " — " (:source attr))
                   ""
                   (str "- **Attribution ID:** `" (:attributionId attr) "`")
                   (str "- **Note ID:** `" (:noteId attr) "`")
                   (str "- **Person:** " (:person attr))]]
    (when (:avatarUrl attr)
      (.push lines (str "- **Portrait:** " (:avatarUrl attr))))
    (.push lines (str "- **Source:** " (:source attr)))
    (when (:conference attr)
      (.push lines (str "- **Conference:** " (:conference attr))))
    (.push lines (str "- **URL:** " (:url attr)))
    (.push lines (str "- **Recorded:** `" (:createdAt attr) "`"))
    (.push lines "")
    (str (.join lines "\n") "\n")))

(defn export-raw-bundle [store owner-id topic]
  (if-not (valid-owner? owner-id)
    {:ok false :status 401 :error "Unauthenticated" :message "Sign in as the workspace owner to export raw discovery captures."}
    (let [clean-topic (clean-str topic)]
      (if (= clean-topic "")
        {:ok false
         :status 400
         :error "MissingTopic"
         :message "Provide a nonempty topic query parameter (e.g. ?topic=my-new-repo)."}
        (let [db (.-db store)
              topic-lower (.toLowerCase clean-topic)
              topic-slug (vocab/slugify clean-topic)
              note-rows (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? AND status != 'rejected' ORDER BY created_at ASC, rowid ASC") owner-id)
              all-notes (hydrate-notes-batch db owner-id note-rows)
              matching-notes (.filter all-notes (fn [n] (note-matches-topic? n topic-lower topic-slug)))
              linked-conv-ids (js/Set.)
              _ (doseq [n matching-notes]
                  (when (:sourceConversationId n)
                    (.add linked-conv-ids (:sourceConversationId n))))
              conv-rows (.all (.prepare db "SELECT * FROM conversations WHERE owner_id = ? ORDER BY created_at ASC, rowid ASC") owner-id)
              matching-convs #js []
              files #js []
              attr-count (atom 0)]
          (doseq [c conv-rows]
            (let [cid (.-id c)
                  turns (.all (.prepare db "SELECT * FROM turns WHERE conversation_id = ? AND owner_id = ? AND aborted = 0 ORDER BY seq ASC") cid owner-id)
                  matched? (or (.has linked-conv-ids cid)
                               (text-mentions-topic? (.-title c) topic-lower topic-slug)
                               (.some turns (fn [t] (text-mentions-topic? (.-message t) topic-lower topic-slug))))]
              (when matched?
                (.push matching-convs c)
                (let [date-part (.slice (str (.-created_at c)) 0 10)
                      rel-path (str "interviews/" date-part "-" (vocab/slugify (.-title c)) "-" cid ".md")
                      content (render-interview-md c turns clean-topic)]
                  (.push files (make-bundle-file rel-path content))))))
          (doseq [n matching-notes]
            (let [date-part (.slice (str (:createdAt n)) 0 10)
                  rel-path (str "notes/" date-part "-" (vocab/slugify (:title n)) "-" (:noteId n) ".md")
                  content (render-note-md n)]
              (.push files (make-bundle-file rel-path content))
              (doseq [a (:attributions n)]
                (swap! attr-count inc)
                (let [adate (.slice (str (:createdAt a)) 0 10)
                      spath (str "sources/" adate "-" (vocab/slugify (:person a)) "-" (:attributionId a) ".md")
                      scontent (render-source-md a)]
                  (.push files (make-bundle-file spath scontent))))))
          (let [prov-content (str (js/JSON.stringify (vocab/export-jsonld matching-notes) nil 2) "\n")]
            (.push files (make-bundle-file "provenance.jsonld" prov-content)))
          {:ok true
           :status 200
           :schema "kipina.raw-bundle.v1"
           :topic clean-topic
           :owner owner-id
           :noteCount (.-length matching-notes)
           :conversationCount (.-length matching-convs)
           :attributionCount @attr-count
           :files files
           :message (str "Exported raw discovery bundle for topic " clean-topic ".")})))))
