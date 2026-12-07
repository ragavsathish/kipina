(ns kipina.service.digital-twin
  (:require ["node:crypto" :as crypto]
            [kipina.store :as store]
            [kipina.vocab :as vocab]
            [kipina.oxigraph :as oxigraph]
            [kipina.service.conversation :as conv]))

(defn parse-topics [raw]
  (let [items (cond
                (js/Array.isArray raw) raw
                (string? raw) (.split raw ",")
                :else [])
        seen (js/Set.)
        out []]
    (doseq [item items]
      (let [t (.trim (str (or item "")))]
        (when (and (not= t "") (not (.has seen (.toLowerCase t))))
          (.add seen (.toLowerCase t))
          (.push out t))))
    out))

(defn row->attribution [r]
  {:attributionId (.-id r)
   :noteId (.-note_id r)
   :person (.-person r)
   :avatarUrl (.-avatar_url r)
   :source (.-source r)
   :conference (.-conference r)
   :url (.-url r)
   :createdAt (.-created_at r)})

(defn row->note [db owner-id r]
  (let [attrs (.all (.prepare db "SELECT * FROM note_attributions WHERE note_id = ? AND owner_id = ? ORDER BY created_at ASC") (.-id r) owner-id)]
    {:noteId (.-id r)
     :id (.-id r)
     :ownerId (.-owner_id r)
     :title (.-title r)
     :summary (.-summary r)
     :topics (store/parse-json-safe (.-topics_json r) [])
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
     :systemFrom (.-system_from r)
     :systemTo (.-system_to r)
     :createdAt (.-created_at r)
     :updatedAt (.-updated_at r)
     :attributions (.map attrs row->attribution)}))

(defn get-note [store owner-id note-id]
  (let [nid (.trim (str (or note-id "")))
        db (.-db store)
        row (when (not= nid "")
              (.get (.prepare db "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id))]
    (when row (row->note db owner-id row))))

(defn capture-note [store oxigraph-url owner-id title summary topics conversation-id opts]
  (let [ttl (.trim (str (or title "")))
        sum (.trim (str (or summary "")))
        cid (.trim (str (or conversation-id "")))
        options (or opts #js {})]
    (cond
      (or (= ttl "") (= sum ""))
      {:ok false
       :status 400
       :error "EmptyNote"
       :message "Provide a nonempty title and summary to capture a knowledge note."}

      (and (not= cid "") (not (conv/get-conversation store owner-id cid)))
      {:ok false
       :status 404
       :error "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}

      :else
      (let [note-id (store/new-id "note")
            topic-list (parse-topics topics)
            conv-link (when (not= cid "") cid)
            canvas-link (when (and (.-sourceCanvasId options) (not= (.trim (str (.-sourceCanvasId options))) ""))
                          (.trim (str (.-sourceCanvasId options))))
            quote (when (.-evidenceQuote options) (.trim (str (.-evidenceQuote options))))
            conf (if (number? (.-confidence options)) (.-confidence options) 0.85)
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT INTO knowledge_notes (id, owner_id, title, summary, topics_json, status, source_conversation_id, source_canvas_id, evidence_quote, evidence_start, evidence_end, confidence, system_from, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'proposed', ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                 note-id owner-id ttl sum (js/JSON.stringify topic-list) conv-link canvas-link
                 quote (.-evidenceStart options) (.-evidenceEnd options) conf ts ts ts)
           ((.-syncKnowledgeFts store) note-id owner-id)
           ((.-appendEvent store) owner-id "knowledge" note-id "KnowledgeNoteCaptured"
                                  #js {:noteId note-id
                                       :title ttl
                                       :summary sum
                                       :topics topic-list
                                       :status "proposed"
                                       :sourceConversationId conv-link
                                       :sourceCanvasId canvas-link
                                       :evidenceQuote quote
                                       :confidence conf})))
        (let [note (get-note store owner-id note-id)]
          (when oxigraph-url
            (oxigraph/sync-notes! oxigraph-url [note]))
          {:ok true
           :status 201
           :noteId note-id
           :note note
           :message (str "Captured proposed note " note-id ".")})))))

(defn approve-note [store oxigraph-url owner-id note-id]
  (let [nid (.trim (str (or note-id "")))
        existing (.get (.prepare (.-db store) "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id)]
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
       :message (str "Knowledge note " nid " was already reviewed (" (.-status existing) ").")}

      :else
      (let [ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "UPDATE knowledge_notes SET status = 'confirmed', valid_from = COALESCE(valid_from, ?), updated_at = ? WHERE id = ? AND owner_id = ?")
                 ts ts nid owner-id)
           ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteConfirmed"
                                  #js {:noteId nid :validFrom ts})))
        (let [note (get-note store owner-id nid)]
          (when oxigraph-url
            (oxigraph/sync-notes! oxigraph-url [note]))
          {:ok true
           :status 200
           :noteId nid
           :note note
           :message (str "Confirmed note " nid ".")})))))

(defn reject-note [store oxigraph-url owner-id note-id]
  (let [nid (.trim (str (or note-id "")))
        existing (.get (.prepare (.-db store) "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id)]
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
       :message (str "Knowledge note " nid " was already reviewed (" (.-status existing) ").")}

      :else
      (let [ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "UPDATE knowledge_notes SET status = 'rejected', updated_at = ? WHERE id = ? AND owner_id = ?")
                 ts nid owner-id)
           ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteRejected"
                                  #js {:noteId nid})))
        (let [note (get-note store owner-id nid)]
          (when oxigraph-url
            (oxigraph/sync-notes! oxigraph-url [note]))
          {:ok true
           :status 200
           :noteId nid
           :note note
           :message (str "Rejected note " nid ".")})))))

(defn correct-evidence [store owner-id note-id quote start-idx end-idx]
  (let [nid (.trim (str (or note-id "")))
        q (.trim (str (or quote "")))
        existing (.get (.prepare (.-db store) "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id)]
    (cond
      (not existing)
      {:ok false :status 404 :error "UnknownNote" :message (str "Knowledge note " nid " was not found for this owner.")}

      (not= (.-status existing) "proposed")
      {:ok false :status 409 :error "NoteAlreadyReviewed" :message (str "Knowledge note " nid " was already reviewed.")}

      (= q "")
      {:ok false :status 400 :error "EmptyEvidence" :message "Provide nonempty quoted evidence."}

      :else
      (let [ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "UPDATE knowledge_notes SET evidence_quote = ?, evidence_start = ?, evidence_end = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 q start-idx end-idx ts nid owner-id)
           ((.-syncKnowledgeFts store) nid owner-id)
           ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteEvidenceCorrected"
                                  #js {:noteId nid :quote q :start start-idx :end end-idx})))
        {:ok true :status 200 :noteId nid :note (get-note store owner-id nid) :message (str "Updated evidence on note " nid ".")}))))

(defn supersede-note [store oxigraph-url owner-id note-id title summary]
  (let [nid (.trim (str (or note-id "")))
        ttl (.trim (str (or title "")))
        sum (.trim (str (or summary "")))
        existing (.get (.prepare (.-db store) "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id)]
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

      (or (= ttl "") (= sum ""))
      {:ok false
       :status 400
       :error "EmptyNote"
       :message "Provide a nonempty title and summary to capture a knowledge note."}

      :else
      (let [new-note-id (store/new-id "note")
            ts (store/now-iso)
            topics (store/parse-json-safe (.-topics_json existing) [])
            conv-link (.-source_conversation_id existing)
            canvas-link (.-source_canvas_id existing)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "UPDATE knowledge_notes SET status = 'superseded', superseded_by_note_id = ?, valid_through = ?, system_to = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 new-note-id ts ts ts nid owner-id)
           (.run (.prepare tx-db "INSERT INTO knowledge_notes (id, owner_id, title, summary, topics_json, status, source_conversation_id, source_canvas_id, supersedes_note_id, valid_from, system_from, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'proposed', ?, ?, ?, ?, ?, ?, ?)")
                 new-note-id owner-id ttl sum (.-topics_json existing) conv-link canvas-link nid ts ts ts ts)
           ((.-syncKnowledgeFts store) new-note-id owner-id)
           ((.-appendEvent store) owner-id "knowledge" nid "KnowledgeNoteSuperseded"
                                  #js {:noteId nid :supersededBy new-note-id :validThrough ts :systemTo ts})
           ((.-appendEvent store) owner-id "knowledge" new-note-id "KnowledgeNoteCaptured"
                                  #js {:noteId new-note-id
                                       :title ttl
                                       :summary sum
                                       :topics topics
                                       :status "proposed"
                                       :sourceConversationId conv-link
                                       :sourceCanvasId canvas-link
                                       :supersedesNoteId nid
                                       :validFrom ts})))
        (let [prior-note (get-note store owner-id nid)
              new-note (get-note store owner-id new-note-id)]
          (when oxigraph-url
            (oxigraph/sync-notes! oxigraph-url [prior-note new-note]))
          {:ok true
           :status 201
           :noteId nid
           :newNoteId new-note-id
           :priorNote prior-note
           :note new-note
           :message (str "Superseded note " nid " with " new-note-id ".")})))))

(defn attribute-note-source [store oxigraph-url owner-id note-id person avatar-url source conference url]
  (let [nid (.trim (str (or note-id "")))
        p (.trim (str (or person "")))
        av (.trim (str (or avatar-url "")))
        src (.trim (str (or source "")))
        conf (.trim (str (or conference "")))
        link (.trim (str (or url "")))
        existing (.get (.prepare (.-db store) "SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?") nid owner-id)]
    (cond
      (not existing)
      {:ok false
       :status 404
       :error "UnknownNote"
       :message (str "Knowledge note " nid " was not found for this owner.")}

      (or (= p "") (= src "") (not (vocab/valid-http-url? link)))
      {:ok false
       :status 400
       :error "InvalidSource"
       :message "Provide a person name, source title, and valid external link."}

      :else
      (let [attr-id (store/new-id "attr")
            ts (store/now-iso)
            av-clean (when (not= av "") av)
            conf-clean (when (not= conf "") conf)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT INTO note_attributions (id, note_id, owner_id, person, avatar_url, source, conference, url, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                 attr-id nid owner-id p av-clean src conf-clean link ts)
           ((.-syncKnowledgeFts store) nid owner-id)
           ((.-appendEvent store) owner-id "knowledge" nid "NoteAttributionRecorded"
                                  #js {:attributionId attr-id
                                       :noteId nid
                                       :person p
                                       :avatarUrl av-clean
                                       :source src
                                       :conference conf-clean
                                       :url link})))
        (let [note (get-note store owner-id nid)]
          (when oxigraph-url
            (oxigraph/sync-notes! oxigraph-url [note]))
          {:ok true
           :status 201
           :noteId nid
           :attributionId attr-id
           :attribution {:attributionId attr-id :noteId nid :person p :avatarUrl av-clean :source src :conference conf-clean :url link :createdAt ts}
           :note note
           :message (str "Credited " p " on note " nid ".")})))))

(defn build-fts-query [q]
  (let [tokens (-> (.split (.trim (str q)) (js/RegExp. "\\s+" "g"))
                   (.map (fn [t] (.replace t (js/RegExp. "[\"*]" "g") "")))
                   (.filter (fn [t] (not= t ""))))]
    (when (> (.-length tokens) 0)
      (.join (.map tokens (fn [t] (str "\"" t "\"*")))
             " AND "))))

(defn note-matches-filters? [note q-lower topic-lower person-lower]
  (let [topics (or (:topics note) [])
        attrs (or (:attributions note) [])
        topic-ok (or (= topic-lower "")
                     (.some topics (fn [t] (.includes (.toLowerCase (str t)) topic-lower))))
        person-ok (or (= person-lower "")
                      (.some attrs (fn [a] (.includes (.toLowerCase (str (:person a))) person-lower))))
        q-ok (or (= q-lower "")
                 (.includes (.toLowerCase (str (:title note))) q-lower)
                 (.includes (.toLowerCase (str (:summary note))) q-lower)
                 (.some topics (fn [t] (.includes (.toLowerCase (str t)) q-lower)))
                 (.some attrs (fn [a]
                                (or (.includes (.toLowerCase (str (:person a))) q-lower)
                                    (.includes (.toLowerCase (str (:source a))) q-lower)
                                    (.includes (.toLowerCase (str (or (:conference a) ""))) q-lower)))))]
    (and topic-ok person-ok q-ok)))

(defn search-knowledge [store owner-id params]
  (let [db (.-db store)
        p (or params #js {})
        q (.trim (str (or (.-q p) "")))
        topic (.trim (str (or (.-topic p) "")))
        person (.trim (str (or (.-person p) "")))
        status (.trim (.toLowerCase (str (or (.-status p) ""))))
        include-superseded? (or (= (str (or (.-includeSuperseded p) "")) "true")
                                (= (str (or (.-includeSuperseded p) "")) "1")
                                (= status "all")
                                (= status "superseded"))
        q-lower (.toLowerCase q)
        topic-lower (.toLowerCase topic)
        person-lower (.toLowerCase person)
        fts-q (when (not= q "") (build-fts-query q))
        candidate-rows (if fts-q
                         (try
                           (let [ids (.all (.prepare db "SELECT note_id FROM knowledge_fts WHERE owner_id = ? AND knowledge_fts MATCH ?") owner-id fts-q)]
                             (if (zero? (.-length ids))
                               (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC") owner-id)
                               (let [sql (str "SELECT * FROM knowledge_notes WHERE owner_id = ? AND id IN (" (.join (.map ids (fn [_] "?")) ",") ") ORDER BY updated_at DESC, rowid DESC")
                                     stmt (.prepare db sql)
                                     params (.concat #js [owner-id] (.map ids (fn [x] (.-note_id x))))]
                                 (.apply (.-all stmt) stmt params))))
                           (catch :default _e
                             (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC") owner-id)))
                         (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC") owner-id))
        notes []
        topic-counts (js/Map.)]
    (doseq [r candidate-rows]
      (let [st (.-status r)
            status-ok (cond
                        (= status "all") true
                        (not= status "") (= st status)
                        include-superseded? true
                        :else (not= st "superseded"))]
        (when status-ok
          (let [note (row->note db owner-id r)]
            (when (note-matches-filters? note q-lower topic-lower person-lower)
              (.push notes note)
              (doseq [t (:topics note)]
                (.set topic-counts t (inc (or (.get topic-counts t) 0)))))))))
    (let [topics-summary []]
      (.forEach topic-counts (fn [cnt t] (.push topics-summary #js {:topic t :count cnt})))
      {:ok true
       :status 200
       :notes notes
       :topics topics-summary
       :message "Loaded personal knowledge notes."})))

(defn get-note-history [store owner-id note-id]
  (let [root (get-note store owner-id note-id)]
    (when root
      (let [chain [root]
            seen (js/Set. [(:noteId root)])]
        (loop [cur (:supersedesNoteId root)]
          (when (and cur (not (.has seen cur)))
            (.add seen cur)
            (let [prev (get-note store owner-id cur)]
              (when prev
                (.unshift chain prev)
                (recur (:supersedesNoteId prev))))))
        (loop [cur (:supersededBy root)]
          (when (and cur (not (.has seen cur)))
            (.add seen cur)
            (let [nxt (get-note store owner-id cur)]
              (when nxt
                (.push chain nxt)
                (recur (:supersededBy nxt))))))
        {:ok true :status 200 :noteId note-id :history chain}))))

(defn read-catch-up-briefing [store owner-id since]
  (let [db (.-db store)
        since-raw (.trim (str (or since "")))
        since-iso (cond
                    (= since-raw "") "1970-01-01T00:00:00.000Z"
                    (and (= (.-length since-raw) 10) (.includes since-raw "-")) (str since-raw "T00:00:00.000Z")
                    :else since-raw)
        conv-rows (.all (.prepare db "SELECT * FROM conversations WHERE owner_id = ? AND updated_at >= ? ORDER BY updated_at DESC") owner-id since-iso)
        sessions (.map conv-rows (fn [c]
                                   (let [tcnt (.-cnt (.get (.prepare db "SELECT COUNT(*) AS cnt FROM turns WHERE conversation_id = ? AND owner_id = ?") (.-id c) owner-id))]
                                     {:conversationId (.-id c)
                                      :title (.-title c)
                                      :turnCount tcnt
                                      :updatedAt (.-updated_at c)})))
        task-rows (.all (.prepare db "SELECT * FROM tasks WHERE owner_id = ? AND updated_at >= ? ORDER BY updated_at DESC") owner-id since-iso)
        tasks (.map task-rows (fn [t]
                                {:taskId (.-id t)
                                 :requestId (.-request_id t)
                                 :workspace (.-workspace t)
                                 :instruction (.-instruction t)
                                 :status (.-status t)
                                 :phase (.-phase t)
                                 :updatedAt (.-updated_at t)}))
        note-rows (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? AND updated_at >= ? ORDER BY updated_at DESC") owner-id since-iso)
        decision-changes []
        attributed-sources []
        seen-attr (js/Set.)]
    (doseq [r note-rows]
      (let [note (row->note db owner-id r)]
        (when (or (= (:status note) "confirmed") (= (:status note) "superseded") (= (:status note) "proposed"))
          (.push decision-changes {:noteId (:noteId note)
                                   :title (:title note)
                                   :summary (:summary note)
                                   :status (:status note)
                                   :supersedesNoteId (:supersedesNoteId note)
                                   :supersededBy (:supersededBy note)
                                   :validFrom (:validFrom note)
                                   :validThrough (:validThrough note)
                                   :updatedAt (:updatedAt note)}))
        (doseq [a (:attributions note)]
          (when-not (.has seen-attr (:attributionId a))
            (.add seen-attr (:attributionId a))
            (.push attributed-sources (assoc a :noteTitle (:title note)))))))
    {:ok true
     :status 200
     :readOnly true
     :since (if (= since-raw "") nil since-raw)
     :sessions sessions
     :tasks tasks
     :decisionChanges decision-changes
     :attributedSources attributed-sources
     :summary (str "Briefing: " (.-length sessions) " session(s), " (.-length tasks) " task(s), " (.-length decision-changes) " decision record(s), " (.-length attributed-sources) " attributed source(s).")
     :message "Loaded catch-up briefing."}))

(defn export-knowledge [store owner-id format]
  (let [fmt-raw (.trim (.toLowerCase (str (or format ""))))
        fmt (if (= fmt-raw "") "jsonld" fmt-raw)]
    (if (and (not= fmt "jsonld") (not= fmt "nquads"))
      {:ok false
       :status 400
       :error "InvalidExportFormat"
       :message "Supported export formats are 'jsonld' and 'nquads'."}
      (let [db (.-db store)
            rows (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? ORDER BY created_at ASC, rowid ASC") owner-id)
            notes (.map rows (fn [r] (row->note db owner-id r)))]
        (if (= fmt "jsonld")
          (let [doc (vocab/export-jsonld notes)]
            {:ok true
             :status 200
             :format "jsonld"
             :contentType "application/ld+json; charset=utf-8"
             :noteCount (.-length notes)
             :data doc
             :body (js/JSON.stringify doc nil 2)
             :message "Exported personal knowledge."})
          (let [nq (vocab/export-nquads notes)]
            {:ok true
             :status 200
             :format "nquads"
             :contentType "application/n-quads; charset=utf-8"
             :noteCount (.-length notes)
             :body nq
             :message "Exported personal knowledge."}))))))

(defn- sha256-utf8 [text]
  (.digest (.update (crypto/createHash "sha256") (str text) "utf8") "hex"))

(defn- iso-date-prefix [iso]
  (let [s (str (or iso ""))]
    (if (>= (.-length s) 10) (.slice s 0 10) "undated")))

(defn- yaml-str [v]
  (js/JSON.stringify (str (or v ""))))

(defn- render-note-markdown [topic note]
  (let [lines ["---"
               (str "urn: " (yaml-str (str "urn:kipina:note:" (:noteId note))))
               (str "topic: " (yaml-str topic))
               (str "title: " (yaml-str (:title note)))
               (str "status: " (yaml-str (:status note)))
               (str "created_at: " (yaml-str (:createdAt note)))
               (str "system_from: " (yaml-str (:systemFrom note)))]]
    (when (:validFrom note)
      (.push lines (str "valid_from: " (yaml-str (:validFrom note)))))
    (when (:validThrough note)
      (.push lines (str "valid_through: " (yaml-str (:validThrough note)))))
    (when (:supersedesNoteId note)
      (.push lines (str "supersedes: " (yaml-str (str "urn:kipina:note:" (:supersedesNoteId note))))))
    (when (:sourceConversationId note)
      (.push lines (str "source_conversation: " (yaml-str (str "urn:kipina:conversation:" (:sourceConversationId note))))))
    (.push lines (str "topics: " (js/JSON.stringify (:topics note))))
    (.push lines "---")
    (.push lines "")
    (.push lines (str "# " (:title note)))
    (.push lines "")
    (.push lines (str (:summary note)))
    (when (:evidenceQuote note)
      (.push lines "")
      (.push lines "## Verbatim Evidence")
      (.push lines "")
      (.push lines (str "> " (:evidenceQuote note))))
    (when (pos? (.-length (:attributions note)))
      (.push lines "")
      (.push lines "## Attributions")
      (.push lines "")
      (doseq [a (:attributions note)]
        (.push lines (str "- **" (:person a) "**"
                          (when (:source a) (str " — *" (:source a) "*"))
                          (when (:conference a) (str " (" (:conference a) ")"))
                          (when (:url a) (str " — " (:url a)))))))
    (.push lines "")
    (.join lines "\n")))

(defn- render-conversation-markdown [topic conv-row turns]
  (let [lines ["---"
               (str "urn: " (yaml-str (str "urn:kipina:conversation:" (.-id conv-row))))
               (str "topic: " (yaml-str topic))
               (str "title: " (yaml-str (.-title conv-row)))
               (str "created_at: " (yaml-str (.-created_at conv-row)))
               (str "turn_count: " (.-length turns))
               "---"
               ""
               (str "# " (.-title conv-row))
               ""]]
    (doseq [t turns]
      (.push lines (str "### [" (.-seq t) "] " (.-author t) " (" (.-modality t) " · " (.-created_at t) ")"))
      (.push lines "")
      (.push lines (str (.-message t)))
      (.push lines ""))
    (.join lines "\n")))

(defn- render-sources-markdown [topic note]
  (let [lines ["---"
               (str "urn: " (yaml-str (str "urn:kipina:sources:" (:noteId note))))
               (str "note_urn: " (yaml-str (str "urn:kipina:note:" (:noteId note))))
               (str "topic: " (yaml-str topic))
               "---"
               ""
               (str "# Attributed Sources — " (:title note))
               ""]]
    (doseq [a (:attributions note)]
      (.push lines (str "- **Person:** " (:person a)))
      (when (:source a) (.push lines (str "  - **Work:** " (:source a))))
      (when (:conference a) (.push lines (str "  - **Venue:** " (:conference a))))
      (when (:url a) (.push lines (str "  - **URL:** " (:url a))))
      (.push lines (str "  - **Captured:** " (:createdAt a)))
      (.push lines ""))
    (.join lines "\n")))

(defn- title-matches-topic? [title topic-lc]
  (let [t (.toLowerCase (str (or title "")))]
    (or (.includes t (str "#" topic-lc))
        (.includes t (str "[" topic-lc "]")))))

(defn export-raw-bundle [store owner-id topic-raw]
  (let [topic (.trim (str (or topic-raw "")))
        topic-lc (.toLowerCase topic)]
    (if (= topic "")
      {:ok false
       :status 400
       :error "MissingTopic"
       :message "Provide a nonempty ?topic=<project-slug> query parameter to export a raw discovery bundle."}
      (let [db (.-db store)
            all-note-rows (.all (.prepare db "SELECT * FROM knowledge_notes WHERE owner_id = ? AND status != 'rejected' ORDER BY created_at ASC, rowid ASC") owner-id)
            matched-notes []
            conv-ids (js/Set.)]
        (doseq [r all-note-rows]
          (let [note (row->note db owner-id r)
                has-topic? (.some (:topics note) (fn [t] (= (.toLowerCase (str t)) topic-lc)))]
            (when has-topic?
              (.push matched-notes note)
              (when (:sourceConversationId note)
                (.add conv-ids (:sourceConversationId note))))))
        ;; Also include owner conversations explicitly tagged with #topic or [topic] in their title
        (let [all-convs (.all (.prepare db "SELECT * FROM conversations WHERE owner_id = ? ORDER BY created_at ASC, rowid ASC") owner-id)
              matched-convs []]
          (doseq [c all-convs]
            (when (or (.has conv-ids (.-id c)) (title-matches-topic? (.-title c) topic-lc))
              (.push matched-convs c)))
          (let [files []
                push-file! (fn [rel-path kind content]
                             (.push files {:path rel-path
                                           :kind kind
                                           :sha256 (sha256-utf8 content)
                                           :content content}))]
            ;; Verbatim conversations / voice transcripts -> interviews/
            (doseq [c matched-convs]
              (let [turns (.all (.prepare db "SELECT * FROM turns WHERE owner_id = ? AND conversation_id = ? ORDER BY seq ASC") owner-id (.-id c))
                    rel (str "interviews/" (iso-date-prefix (.-created_at c)) "-" (.-id c) ".md")]
                (push-file! rel "interview" (render-conversation-markdown topic c turns))))
            ;; Captured Digital Twin notes -> notes/ and optional sources/
            (doseq [n matched-notes]
              (let [rel (str "notes/" (iso-date-prefix (:createdAt n)) "-" (:noteId n) ".md")]
                (push-file! rel "note" (render-note-markdown topic n)))
              (when (pos? (.-length (:attributions n)))
                (push-file! (str "sources/" (:noteId n) "-sources.md") "sources" (render-sources-markdown topic n))))
            ;; W3C PROV-O + Schema.org + SKOS + DCTERMS provenance graph
            (let [prov-doc (vocab/export-jsonld matched-notes)
                  prov-text (str (js/JSON.stringify prov-doc nil 2) "\n")]
              (push-file! "provenance.jsonld" "provenance" prov-text))
            (.sort files (fn [a b] (.localeCompare (:path a) (:path b))))
            (let [sums (.join (.map files (fn [f] (str (:sha256 f) "  " (:path f)))) "\n")]
              {:ok true
               :status 200
               :schema "kipina.raw-bundle.v1"
               :topic topic
               :ownerId owner-id
               :exportedAt (store/now-iso)
               :noteCount (.-length matched-notes)
               :conversationCount (.-length matched-convs)
               :fileCount (.-length files)
               :files files
               :sha256sums (str sums "\n")
               :message (str "Exported raw discovery bundle for topic '" topic "' (" (.-length files) " file(s)).")})))))))

