(ns kipina.service.digital-twin
  "Digital Twin, Knowledge Review, Bi-Temporal Superseding, UR-07 Attribution, and Catch-Me-Up Briefing
   (C3 Component: service/digital_twin)."
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.decider :as decider]
            [kipina.grain :as grain]
            [kipina.semantic.vocab :as vocab]
            [next.jdbc :as jdbc]))

(defn- parse-topics [topics]
  (cond
    (nil? topics) []
    (string? topics) (->> (str/split topics #",")
                          (map str/trim)
                          (remove str/blank?)
                          distinct
                          vec)
    (sequential? topics) (->> topics
                              (map (comp str/trim str))
                              (remove str/blank?)
                              distinct
                              vec)
    :else []))

(defn- safe-avatar-url? [u]
  (let [s (str/trim (str u))]
    (or (str/blank? s)
        (boolean (re-matches #"^(https?://|/|data:image/(png|jpeg|svg\+xml|webp);).+$" s)))))

(defn- format-attribution [a]
  {:id (:id a)
   :noteId (:note_id a)
   :person (:person a)
   :avatarUrl (:avatar_url a)
   :source (:source_title a)
   :conference (:conference a)
   :url (:url a)
   :createdAt (:created_at a)})

(defn- hydrate-notes [conn-or-ds owner-id rows]
  (if (empty? rows)
    []
    (let [qfn (if (instance? java.sql.Connection conn-or-ds) db/query-tx db/query)
          ids (mapv :id rows)
          placeholders (str/join "," (repeat (count ids) "?"))
          topic-rows (qfn conn-or-ds (into [(str "SELECT note_id, topic FROM note_topics WHERE owner_id = ? AND note_id IN (" placeholders ") ORDER BY topic ASC")
                                            owner-id]
                                           ids))
          attr-rows (qfn conn-or-ds (into [(str "SELECT * FROM note_attributions WHERE owner_id = ? AND note_id IN (" placeholders ") ORDER BY seq ASC")
                                           owner-id]
                                          ids))
          topics-by-note (reduce (fn [m r] (update m (:note_id r) (fnil conj []) (:topic r))) {} topic-rows)
          attrs-by-note (reduce (fn [m r] (update m (:note_id r) (fnil conj []) (format-attribution r))) {} attr-rows)]
      (mapv (fn [n]
              {:id (:id n)
               :ownerId (:owner_id n)
               :title (:title n)
               :summary (:summary n)
               :status (:status n)
               :topics (get topics-by-note (:id n) [])
               :conversationId (:source_conversation_id n)
               :sourceTurnId (:source_turn_id n)
               :evidenceQuote (:evidence_quote n)
               :evidenceStart (:evidence_start n)
               :evidenceEnd (:evidence_end n)
               :confidence (:confidence n)
               :supersedesNoteId (:supersedes_note_id n)
               :supersededBy (:superseded_by n)
               :validFrom (:valid_from n)
               :validTo (:valid_to n)
               :attributions (get attrs-by-note (:id n) [])
               :createdAt (:created_at n)
               :updatedAt (:updated_at n)})
            rows))))

(defn get-note [ds owner-id note-id]
  (when-let [row (db/query-one ds ["SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?" note-id owner-id])]
    (first (hydrate-notes ds owner-id [row]))))

(defn get-note-history
  "Return the full bi-temporal chain (ancestors + target + descendants) for an owned note."
  [ds owner-id note-id]
  (when-let [start-note (get-note ds owner-id note-id)]
    (let [ancestors (loop [curr (:supersedesNoteId start-note) acc [] seen #{note-id}]
                      (if (or (nil? curr) (contains? seen curr))
                        (vec (reverse acc))
                        (if-let [prev (get-note ds owner-id curr)]
                          (recur (:supersedesNoteId prev) (conj acc prev) (conj seen curr))
                          (vec (reverse acc)))))
          descendants (loop [curr (:supersededBy start-note) acc [] seen #{note-id}]
                        (if (or (nil? curr) (contains? seen curr))
                          acc
                          (if-let [nxt (get-note ds owner-id curr)]
                            (recur (:supersededBy nxt) (conj acc nxt) (conj seen curr))
                            acc)))]
      {:ok true
       :status 200
       :note start-note
       :history (vec (concat ancestors [start-note] descendants))})))

(defn- fts-query-expr [q]
  (let [terms (db/tokenize-terms q)]
    (when (seq terms)
      (str/join " AND " (map #(str "\"" % "\"*") terms)))))

(defn search-knowledge
  "Owner-scoped search and filter across knowledge notes.
   Uses FTS5 + indexed topic/attribution tables on a single connection for <20ms p95 at 5,000+ notes (NFR-05.2)."
  [ds owner-id {:keys [q topic status person includeSuperseded include_superseded]}]
  (let [q-str (str/trim (str (or q "")))
        topic-str (str/trim (str (or topic "")))
        status-str (str/trim (str (or status "")))
        person-str (str/trim (str (or person "")))
        inc-sup? (contains? #{"true" "1" "yes"} (str/lower-case (str/trim (str (or includeSuperseded include_superseded "")))))
        clauses (atom ["k.owner_id = ?"])
        params (atom [owner-id])
        joins (atom [])]
    ;; Status / Superseded visibility
    (cond
      (= "all" (str/lower-case status-str))
      nil

      (not (str/blank? status-str))
      (do (swap! clauses conj "k.status = ?")
          (swap! params conj (str/lower-case status-str)))

      :else
      (do
        (when-not inc-sup?
          (swap! clauses conj "k.status != 'superseded' AND k.valid_to IS NULL"))
        (when (or (not (str/blank? q-str))
                  (not (str/blank? topic-str))
                  (not (str/blank? person-str)))
          (swap! clauses conj "k.status != 'rejected'"))))

    ;; Keyword search first (FTS5 index drives candidate note_ids in O(matches))
    (when-not (str/blank? q-str)
      (if-let [fts (fts-query-expr q-str)]
        (do
          (swap! clauses conj "k.id IN (SELECT note_id FROM knowledge_fts WHERE owner_id = ? AND knowledge_fts MATCH ?)")
          (swap! params conj owner-id fts))
        (let [like-pat (str "%" (str/lower-case q-str) "%")]
          (swap! clauses conj "(LOWER(k.title) LIKE ? OR LOWER(k.summary) LIKE ?)")
          (swap! params conj like-pat like-pat))))

    ;; Topic filter
    (when-not (str/blank? topic-str)
      (swap! joins conj "JOIN note_topics nt ON nt.note_id = k.id AND nt.owner_id = k.owner_id")
      (swap! clauses conj "nt.topic_norm = ?")
      (swap! params conj (str/lower-case topic-str)))

    ;; Person filter (UR-07)
    (when-not (str/blank? person-str)
      (swap! joins conj "JOIN note_attributions na ON na.note_id = k.id AND na.owner_id = k.owner_id")
      (swap! clauses conj "na.person_norm LIKE ?")
      (swap! params conj (str "%" (str/lower-case person-str) "%")))

    (let [sql (str "SELECT DISTINCT k.* FROM knowledge_notes k "
                   (str/join " " @joins)
                   " WHERE " (str/join " AND " @clauses)
                   " ORDER BY k.seq DESC LIMIT 500")]
      (with-open [conn (jdbc/get-connection ds)]
        (let [rows (db/query-tx conn (into [sql] @params))
              notes (hydrate-notes conn owner-id rows)
              all-topic-rows (db/query-tx conn ["SELECT nt.topic, COUNT(*) AS cnt
                                                 FROM note_topics nt
                                                 WHERE nt.owner_id = ?
                                                 GROUP BY nt.topic_norm
                                                 ORDER BY nt.topic ASC" owner-id])]
          {:ok true
           :status 200
           :notes notes
           :topics (mapv (fn [r] {:topic (:topic r) :count (:cnt r)}) all-topic-rows)
           :message "Loaded personal knowledge notes."})))))

(defn capture-note! [ds owner-id {:keys [title summary topics conversationId conversation_id turnId evidenceQuote confidence]}]
  (let [t (str/trim (str (or title "")))
        s (str/trim (str (or summary "")))
        topic-vec (parse-topics topics)
        cid (let [c (str/trim (str (or conversationId conversation_id "")))]
              (when-not (str/blank? c) c))]
    (cond
      (or (str/blank? t) (str/blank? s))
      {:ok false
       :status 400
       :code "EmptyNote"
       :error "EmptyNote"
       :message "Provide a nonempty title and summary to capture a knowledge note."}

      (and cid (nil? (db/query-one ds ["SELECT id FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])))
      {:ok false
       :status 404
       :code "UnknownConversation"
       :error "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}

      :else
      (let [nid (str "note-" (subs (str (random-uuid)) 0 8))
            cmd {:type :CaptureNote
                 :owner_id owner-id
                 :note_id nid
                 :title t
                 :summary s
                 :topics topic-vec
                 :conversation_id cid
                 :evidence_quote (when-not (str/blank? (str evidenceQuote)) (str/trim (str evidenceQuote)))
                 :confidence (or confidence 0.92)}]
        (grain/validate-command! cmd)
        (db/commit-events! ds [{:type :KnowledgeNoteCaptured
                                :note_id nid
                                :owner_id owner-id
                                :title t
                                :summary s
                                :topics topic-vec
                                :source_conversation_id cid
                                :source_turn_id turnId
                                :evidence_quote (:evidence_quote cmd)
                                :confidence (:confidence cmd)
                                :status "proposed"}]
                           {:aggregate-type :knowledge :aggregate-id nid})
        (let [note (get-note ds owner-id nid)
              res (search-knowledge ds owner-id {})]
          {:ok true
           :status 201
           :noteId nid
           :note note
           :notes (:notes res)
           :topics (:topics res)
           :message (str "Captured proposed note " nid ".")})))))

(defn correct-evidence! [ds owner-id note-id {:keys [quote start end]}]
  (let [nid (str/trim (str note-id))
        q (str/trim (str (or quote "")))
        note (db/query-one ds ["SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?" nid owner-id])]
    (cond
      (nil? note)
      {:ok false :status 404 :code "UnknownNote"
       :message (str "Knowledge note " nid " was not found for this owner.")}

      (not= "proposed" (:status note))
      {:ok false :status 409 :code "NoteAlreadyReviewed"
       :message (str "Knowledge note " nid " has already been reviewed.")}

      (str/blank? q)
      {:ok false :status 400 :code "EmptyQuote"
       :message "Provide a nonempty evidence quote."}

      :else
      (do
        (db/commit-events! ds [{:type :KnowledgeNoteEvidenceCorrected
                                :note_id nid
                                :owner_id owner-id
                                :quote q
                                :start start
                                :end end}]
                           {:aggregate-type :knowledge :aggregate-id nid})
        {:ok true :status 200 :noteId nid :note (get-note ds owner-id nid)}))))

(defn approve-note! [ds owner-id note-id]
  (let [nid (str/trim (str note-id))
        note (db/query-one ds ["SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?" nid owner-id])]
    (cond
      (nil? note)
      {:ok false :status 404 :code "UnknownNote" :error "UnknownNote"
       :message (str "Knowledge note " nid " was not found for this owner.")}

      (not= "proposed" (:status note))
      {:ok false :status 409 :code "NoteAlreadyReviewed" :error "NoteAlreadyReviewed"
       :message (str "Knowledge note " nid " has already been reviewed.")}

      :else
      (do
        (db/commit-events! ds [{:type :KnowledgeNoteConfirmed :note_id nid :owner_id owner-id}]
                           {:aggregate-type :knowledge :aggregate-id nid})
        (let [updated (get-note ds owner-id nid)
              res (search-knowledge ds owner-id {})]
          {:ok true
           :status 200
           :noteId nid
           :note updated
           :notes (:notes res)
           :topics (:topics res)
           :message (str "Confirmed note " nid ".")})))))

(defn reject-note! [ds owner-id note-id]
  (let [nid (str/trim (str note-id))
        note (db/query-one ds ["SELECT * FROM knowledge_notes WHERE id = ? AND owner_id = ?" nid owner-id])]
    (cond
      (nil? note)
      {:ok false :status 404 :code "UnknownNote" :error "UnknownNote"
       :message (str "Knowledge note " nid " was not found for this owner.")}

      (not= "proposed" (:status note))
      {:ok false :status 409 :code "NoteAlreadyReviewed" :error "NoteAlreadyReviewed"
       :message (str "Knowledge note " nid " has already been reviewed.")}

      :else
      (do
        (db/commit-events! ds [{:type :KnowledgeNoteRejected :note_id nid :owner_id owner-id}]
                           {:aggregate-type :knowledge :aggregate-id nid})
        (let [updated (get-note ds owner-id nid)
              res (search-knowledge ds owner-id {})]
          {:ok true
           :status 200
           :noteId nid
           :note updated
           :notes (:notes res)
           :topics (:topics res)
           :message (str "Rejected note " nid ".")})))))

(defn supersede-note! [ds owner-id note-id {:keys [title summary topics]}]
  (let [nid (str/trim (str note-id))
        t (str/trim (str (or title "")))
        s (str/trim (str (or summary "")))
        prior (get-note ds owner-id nid)]
    (cond
      (nil? prior)
      {:ok false :status 404 :code "UnknownNote" :error "UnknownNote"
       :message (str "Knowledge note " nid " was not found for this owner.")}

      (not= "confirmed" (:status prior))
      {:ok false :status 409 :code "NoteNotConfirmed" :error "NoteNotConfirmed"
       :message "Only confirmed notes can be superseded."}

      (or (str/blank? t) (str/blank? s))
      {:ok false :status 400 :code "EmptyNote" :error "EmptyNote"
       :message "Provide a nonempty replacement title and summary."}

      :else
      (let [new-id (str "note-" (subs (str (random-uuid)) 0 8))
            now-str (db/now-iso)
            new-topics (let [parsed (parse-topics topics)]
                         (if (seq parsed) parsed (:topics prior)))]
        (db/commit-events! ds [{:type :KnowledgeNoteSuperseded
                                :note_id nid
                                :owner_id owner-id
                                :superseded_by new-id
                                :valid_to now-str}
                               {:type :KnowledgeNoteCaptured
                                :note_id new-id
                                :owner_id owner-id
                                :title t
                                :summary s
                                :topics new-topics
                                :source_conversation_id (:conversationId prior)
                                :supersedes_note_id nid
                                :valid_from now-str
                                :status "proposed"}
                               {:type :KnowledgeNoteConfirmed
                                :note_id new-id
                                :owner_id owner-id}]
                           {:aggregate-type :knowledge :aggregate-id new-id})
        (let [new-note (get-note ds owner-id new-id)
              prior-updated (get-note ds owner-id nid)
              res (search-knowledge ds owner-id {})]
          {:ok true
           :status 200
           :noteId nid
           :newNoteId new-id
           :note new-note
           :priorNote prior-updated
           :notes (:notes res)
           :topics (:topics res)
           :message (str "Superseded note " nid " with " new-id ".")})))))

(defn attribute-source! [ds owner-id note-id {:keys [person avatarUrl avatar_url source conference url]}]
  (let [nid (str/trim (str note-id))
        p (str/trim (str (or person "")))
        src (str/trim (str (or source "")))
        u (str/trim (str (or url "")))
        av (let [a (str/trim (str (or avatarUrl avatar_url "")))]
             (when-not (str/blank? a) a))
        conf (let [c (str/trim (str (or conference "")))]
               (when-not (str/blank? c) c))
        note (get-note ds owner-id nid)]
    (cond
      (nil? note)
      {:ok false :status 404 :code "UnknownNote" :error "UnknownNote"
       :message (str "Knowledge note " nid " was not found for this owner.")}

      (or (str/blank? p)
          (str/blank? src)
          (not (decider/valid-external-url? u))
          (not (safe-avatar-url? av)))
      {:ok false :status 400 :code "InvalidSource" :error "InvalidSource"
       :message "Provide a person name, source title, and valid external link."}

      :else
      (let [aid (str "attr-" (subs (str (random-uuid)) 0 8))]
        (db/commit-events! ds [{:type :NoteAttributionRecorded
                                :attr_id aid
                                :note_id nid
                                :owner_id owner-id
                                :person p
                                :avatar_url av
                                :source src
                                :conference conf
                                :url u}]
                           {:aggregate-type :knowledge :aggregate-id nid})
        (let [updated (get-note ds owner-id nid)
              res (search-knowledge ds owner-id {})]
          {:ok true
           :status 200
           :noteId nid
           :attribution (last (:attributions updated))
           :attributions (:attributions updated)
           :note updated
           :notes (:notes res)
           :message (str "Credited " p " on note " nid ".")})))))

(defn- parse-since [since]
  (let [s (str/trim (str (or since "")))]
    (cond
      (str/blank? s)
      {:ok true :since (str (.minus (java.time.Instant/now) 7 java.time.temporal.ChronoUnit/DAYS))}

      (re-matches #"^\d{4}-\d{2}-\d{2}$" s)
      {:ok true :since (str s "T00:00:00Z")}

      :else
      (try
        (let [inst (java.time.Instant/parse s)]
          {:ok true :since (str inst)})
        (catch Throwable _
          {:ok false :status 400 :code "InvalidSinceDate"
           :message "Since date must be ISO-8601 (e.g. 2026-12-01)."})))))

(defn read-catch-up-briefing
  "Strictly read-only Catch-Me-Up briefing over [since, now] scoped to owner_id (@item-04-003).
   Performs ZERO writes to stored notes or domain_events."
  [ds owner-id {:keys [since]}]
  (let [parsed (parse-since since)]
    (if-not (:ok parsed)
      parsed
      (let [since-ts (:since parsed)
            sessions (db/query ds ["SELECT c.id, c.title, c.updated_at, COUNT(t.seq) AS turn_count
                                    FROM conversations c
                                    LEFT JOIN turns t ON t.conversation_id = c.id AND t.owner_id = c.owner_id
                                    WHERE c.owner_id = ? AND c.updated_at >= ?
                                    GROUP BY c.id
                                    ORDER BY c.updated_at DESC"
                                   owner-id since-ts])
            tasks (db/query ds ["SELECT id, request_id, workspace, instruction, status, routed, updated_at
                                 FROM tasks
                                 WHERE owner_id = ? AND updated_at >= ?
                                 ORDER BY updated_at DESC"
                                owner-id since-ts])
            confirmed-rows (db/query ds ["SELECT * FROM knowledge_notes
                                          WHERE owner_id = ? AND status = 'confirmed' AND updated_at >= ?
                                          ORDER BY seq DESC"
                                         owner-id since-ts])
            superseded-rows (db/query ds ["SELECT old.id AS prior_id, old.title AS prior_title, old.valid_to,
                                                  new.id AS new_id, new.title AS new_title
                                           FROM knowledge_notes old
                                           LEFT JOIN knowledge_notes new ON new.id = old.superseded_by AND new.owner_id = old.owner_id
                                           WHERE old.owner_id = ? AND old.status = 'superseded' AND old.valid_to >= ?
                                           ORDER BY old.valid_to DESC"
                                          owner-id since-ts])
            attr-rows (db/query ds ["SELECT a.*, k.title AS note_title
                                     FROM note_attributions a
                                     JOIN knowledge_notes k ON k.id = a.note_id AND k.owner_id = a.owner_id
                                     WHERE a.owner_id = ? AND a.created_at >= ?
                                     ORDER BY a.seq DESC"
                                    owner-id since-ts])
            confirmed-notes (hydrate-notes ds owner-id confirmed-rows)
            session-items (mapv (fn [s] {:id (:id s) :title (:title s) :turnCount (:turn_count s) :updatedAt (:updated_at s)}) sessions)
            task-items (mapv (fn [t] {:id (:id t) :workspace (:workspace t) :instruction (:instruction t) :status (:status t) :routed (= 1 (:routed t)) :updatedAt (:updated_at t)}) tasks)
            decision-changes (mapv (fn [r] {:priorNoteId (:prior_id r) :priorTitle (:prior_title r) :newNoteId (:new_id r) :newTitle (:new_title r) :validTo (:valid_to r)}) superseded-rows)
            attr-items (mapv (fn [a] (assoc (format-attribution a) :noteTitle (:note_title a))) attr-rows)
            summary (str "Since " since-ts ": " (count session-items) " session(s), "
                         (count task-items) " task(s), "
                         (count confirmed-notes) " confirmed note(s), "
                         (count decision-changes) " decision evolution(s), and "
                         (count attr-items) " attributed source(s).")]
        {:ok true
         :status 200
         :owner owner-id
         :since since-ts
         :sessions session-items
         :tasks task-items
         :confirmedNotes confirmed-notes
         :supersededDecisions decision-changes
         :attributions attr-items
         :summary summary
         :message "Loaded catch-up briefing."}))))

(defn export-knowledge
  "Export all owner-scoped Digital Twin notes using W3C open-standard vocabularies
   (PROV-O, Schema.org, SKOS, DCTERMS — ADR-009) as JSON-LD 1.1 or N-Quads."
  [ds owner-id fmt]
  (let [fmt-key (str/lower-case (str/trim (str (or fmt "jsonld"))))
        rows (db/query ds ["SELECT * FROM knowledge_notes WHERE owner_id = ? ORDER BY seq ASC" owner-id])
        notes (hydrate-notes ds owner-id rows)]
    (case fmt-key
      ("nquads" "nq")
      {:ok true
       :status 200
       :contentType "application/n-quads; charset=utf-8"
       :body (vocab/notes->nquads notes)}

      ("jsonld" "json-ld" "")
      {:ok true
       :status 200
       :contentType "application/ld+json; charset=utf-8"
       :jsonld (vocab/notes->jsonld notes)}

      {:ok false
       :status 400
       :code "InvalidExportFormat"
       :error "InvalidExportFormat"
       :message "Supported export formats are 'jsonld' and 'nquads'."})))

