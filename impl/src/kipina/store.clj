(ns kipina.store
  "Durable SQLite WAL storage for Kipinä Slice 01 (ADR-002).
   Uses SQLite WAL + synchronous=FULL + UNIQUE(owner_id, request_id) for
   SIGKILL durability and race-safe idempotent task admission."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]))

(defn- sql-quote [v]
  (cond
    (nil? v) "NULL"
    (number? v) (str v)
    :else (str "'" (str/replace (str v) "'" "''") "'")))

(defn- exec-sql!
  "Execute SQL against SQLite db-path; when json? is true, parse JSON rows."
  [db-path sql & {:keys [json?] :or {json? false}}]
  (let [args (cond-> ["sqlite3" "-cmd" ".timeout 5000"]
               json? (conj "-json")
               true (conj (str db-path)))
        res (apply p/shell {:in sql :out :string :err :string :continue true} args)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "sqlite3 failed: " (str/trim (:err res)))
                      {:exit (:exit res) :err (:err res)})))
    (if json?
      (let [out (str/trim (:out res))]
        (if (str/blank? out) [] (json/parse-string out true)))
      (:out res))))

(def ^:private schema-sql
  "PRAGMA journal_mode=WAL;
   PRAGMA synchronous=FULL;
   PRAGMA foreign_keys=ON;
   CREATE TABLE IF NOT EXISTS conversations (
     id TEXT PRIMARY KEY,
     owner_id TEXT NOT NULL,
     title TEXT NOT NULL,
     created_at TEXT NOT NULL
   );
   CREATE TABLE IF NOT EXISTS turns (
     seq INTEGER PRIMARY KEY AUTOINCREMENT,
     id TEXT UNIQUE NOT NULL,
     conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
     owner_id TEXT NOT NULL,
     author TEXT NOT NULL,
     modality TEXT NOT NULL DEFAULT 'text',
     message TEXT NOT NULL,
     created_at TEXT NOT NULL
   );
   CREATE TABLE IF NOT EXISTS voice_sessions (
     id TEXT PRIMARY KEY,
     owner_id TEXT NOT NULL,
     conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
     state TEXT NOT NULL,
     stop_reason TEXT,
     created_at TEXT NOT NULL,
     stopped_at TEXT
   );
   CREATE TABLE IF NOT EXISTS tasks (
     id TEXT PRIMARY KEY,
     owner_id TEXT NOT NULL,
     request_id TEXT NOT NULL,
     workspace TEXT NOT NULL,
     instruction TEXT NOT NULL,
     created_at TEXT NOT NULL,
     UNIQUE(owner_id, request_id)
   );
   CREATE TABLE IF NOT EXISTS knowledge_notes (
     id TEXT PRIMARY KEY,
     owner_id TEXT NOT NULL,
     title TEXT NOT NULL,
     summary TEXT NOT NULL,
     topics_json TEXT NOT NULL,
     source_conversation_id TEXT,
     status TEXT NOT NULL,
     valid_from TEXT NOT NULL DEFAULT '',
     valid_to TEXT,
     supersedes_note_id TEXT REFERENCES knowledge_notes(id),
     created_at TEXT NOT NULL,
     reviewed_at TEXT
   );
   CREATE TABLE IF NOT EXISTS domain_events (
     seq INTEGER PRIMARY KEY AUTOINCREMENT,
     event_type TEXT NOT NULL,
     aggregate_id TEXT NOT NULL,
     owner_id TEXT NOT NULL,
     payload_json TEXT NOT NULL,
     created_at TEXT NOT NULL
   );
   CREATE INDEX IF NOT EXISTS idx_events_owner_time ON domain_events(owner_id, created_at);
   CREATE TABLE IF NOT EXISTS people (
     id TEXT PRIMARY KEY,
     owner_id TEXT NOT NULL,
     name TEXT NOT NULL,
     avatar_url TEXT,
     UNIQUE(owner_id, name)
   );
   CREATE TABLE IF NOT EXISTS sources (
     id TEXT PRIMARY KEY,
     owner_id TEXT NOT NULL,
     person_id TEXT NOT NULL REFERENCES people(id) ON DELETE CASCADE,
     title TEXT NOT NULL,
     conference TEXT,
     url TEXT NOT NULL
   );
   CREATE TABLE IF NOT EXISTS note_attributions (
     note_id TEXT NOT NULL REFERENCES knowledge_notes(id) ON DELETE CASCADE,
     source_id TEXT NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
     PRIMARY KEY (note_id, source_id)
   );
   CREATE TABLE IF NOT EXISTS note_terms (
     owner_id TEXT NOT NULL,
     term TEXT NOT NULL,
     note_id TEXT NOT NULL REFERENCES knowledge_notes(id) ON DELETE CASCADE,
     PRIMARY KEY (owner_id, term, note_id)
   ) WITHOUT ROWID;")

(defn open-store
  "Initialize SQLite WAL database and return a store handle with a write lock."
  [db-path]
  (when-let [parent (fs/parent (fs/absolutize db-path))]
    (fs/create-dirs parent))
  (let [p (str (fs/absolutize db-path))]
    (exec-sql! p schema-sql)
    {:path p :lock (Object.)}))

(defn- now-iso []
  (str (java.time.Instant/now)))

(defn create-conversation! [{:keys [path lock]} owner-id title]
  (locking lock
    (let [id (str "conv-" (subs (str (java.util.UUID/randomUUID)) 0 8))
          ts (now-iso)]
      (exec-sql! path
                 (format "INSERT INTO conversations(id, owner_id, title, created_at) VALUES(%s, %s, %s, %s);"
                         (sql-quote id) (sql-quote owner-id) (sql-quote title) (sql-quote ts)))
      {:id id :owner_id owner-id :title title :created_at ts :turns []})))

(defn get-conversation [{:keys [path]} conv-id]
  (first (exec-sql! path
                    (format "SELECT id, owner_id, title, created_at FROM conversations WHERE id = %s;"
                            (sql-quote conv-id))
                    :json? true)))

(defn list-conversations [{:keys [path]} owner-id]
  (let [convs (exec-sql! path
                         (format "SELECT id, owner_id, title, created_at FROM conversations WHERE owner_id = %s ORDER BY rowid DESC;"
                                 (sql-quote owner-id))
                         :json? true)
        turns (exec-sql! path
                         (format "SELECT seq, id, conversation_id, author, modality, message, created_at FROM turns WHERE owner_id = %s ORDER BY seq ASC;"
                                 (sql-quote owner-id))
                         :json? true)
        by-conv (group-by :conversation_id turns)]
    (mapv (fn [c] (assoc c :turns (vec (get by-conv (:id c) [])))) convs)))

(defn append-turn-pair!
  "Atomically persist an owner turn and its bounded assistant reply."
  ([st owner-id conv-id owner-msg reply-msg]
   (append-turn-pair! st owner-id conv-id owner-msg reply-msg "text"))
  ([{:keys [path lock]} owner-id conv-id owner-msg reply-msg modality]
   (locking lock
     (let [tid1 (str "turn-" (subs (str (java.util.UUID/randomUUID)) 0 8))
           tid2 (str "turn-" (subs (str (java.util.UUID/randomUUID)) 0 8))
           ts (now-iso)
           sql (str "BEGIN IMMEDIATE;\n"
                    (format "INSERT INTO turns(id, conversation_id, owner_id, author, modality, message, created_at) VALUES(%s, %s, %s, 'owner', %s, %s, %s);\n"
                            (sql-quote tid1) (sql-quote conv-id) (sql-quote owner-id) (sql-quote modality) (sql-quote owner-msg) (sql-quote ts))
                    (format "INSERT INTO turns(id, conversation_id, owner_id, author, modality, message, created_at) VALUES(%s, %s, %s, 'assistant', %s, %s, %s);\n"
                            (sql-quote tid2) (sql-quote conv-id) (sql-quote owner-id) (sql-quote modality) (sql-quote reply-msg) (sql-quote ts))
                    "COMMIT;")]
       (exec-sql! path sql)
       [{:id tid1 :conversation_id conv-id :author "owner" :modality modality :message owner-msg :created_at ts}
        {:id tid2 :conversation_id conv-id :author "assistant" :modality modality :message reply-msg :created_at ts}]))))

(defn create-voice-session! [{:keys [path lock]} owner-id conv-id]
  (locking lock
    (let [id (str "voice-" (subs (str (java.util.UUID/randomUUID)) 0 8))
          ts (now-iso)]
      (exec-sql! path
                 (format "INSERT INTO voice_sessions(id, owner_id, conversation_id, state, created_at) VALUES(%s, %s, %s, 'listening', %s);"
                         (sql-quote id) (sql-quote owner-id) (sql-quote conv-id) (sql-quote ts)))
      {:id id :owner_id owner-id :conversation_id conv-id :state "listening"
       :stop_reason nil :created_at ts :stopped_at nil})))

(defn get-voice-session [{:keys [path]} vs-id]
  (first (exec-sql! path
                    (format "SELECT id, owner_id, conversation_id, state, stop_reason, created_at, stopped_at FROM voice_sessions WHERE id = %s;"
                            (sql-quote vs-id))
                    :json? true)))

(defn stop-voice-session! [{:keys [path lock]} vs-id reason]
  (locking lock
    (let [ts (now-iso)]
      (exec-sql! path
                 (format "UPDATE voice_sessions SET state = 'stopped', stop_reason = COALESCE(stop_reason, %s), stopped_at = COALESCE(stopped_at, %s) WHERE id = %s;"
                         (sql-quote reason) (sql-quote ts) (sql-quote vs-id)))
      (get-voice-session {:path path} vs-id))))

(defn admit-task-atomic!
  "Atomically admit or reuse a task by (owner_id, request_id).
   Returns {:status :created|:reused|:conflict :task existing-or-new}."
  [{:keys [path lock]} owner-id request-id workspace instruction]
  (locking lock
    (let [existing (first (exec-sql! path
                                     (format "SELECT id, owner_id, request_id, workspace, instruction, created_at FROM tasks WHERE owner_id = %s AND request_id = %s;"
                                             (sql-quote owner-id) (sql-quote request-id))
                                     :json? true))]
      (cond
        (nil? existing)
        (let [id (str "task-" (subs (str (java.util.UUID/randomUUID)) 0 8))
              ts (now-iso)]
          (exec-sql! path
                     (format "INSERT INTO tasks(id, owner_id, request_id, workspace, instruction, created_at) VALUES(%s, %s, %s, %s, %s, %s);"
                             (sql-quote id) (sql-quote owner-id) (sql-quote request-id)
                             (sql-quote workspace) (sql-quote instruction) (sql-quote ts)))
          {:status :created
           :task {:id id :owner_id owner-id :request_id request-id
                  :workspace workspace :instruction instruction :created_at ts}})

        (and (= (:workspace existing) workspace)
             (= (:instruction existing) instruction))
        {:status :reused :task existing}

        :else
        {:status :conflict :task existing}))))

(defn get-task [{:keys [path]} task-id]
  (first (exec-sql! path
                    (format "SELECT id, owner_id, request_id, workspace, instruction, created_at FROM tasks WHERE id = %s;"
                            (sql-quote task-id))
                    :json? true)))

(defn list-tasks [{:keys [path]} owner-id]
  (exec-sql! path
             (format "SELECT id, owner_id, request_id, workspace, instruction, created_at FROM tasks WHERE owner_id = %s ORDER BY rowid DESC;"
                     (sql-quote owner-id))
             :json? true))

(defn- note-attributions [path note-id]
  (exec-sql! path
             (format "SELECT p.name AS person, p.avatar_url, s.title AS source, s.conference, s.url
                      FROM note_attributions na
                      JOIN sources s ON s.id = na.source_id
                      JOIN people p ON p.id = s.person_id
                      WHERE na.note_id = %s
                      ORDER BY p.name ASC;"
                     (sql-quote note-id))
             :json? true))

(defn- decode-note [path row]
  (when row
    (-> row
        (assoc :topics (vec (json/parse-string (or (:topics_json row) "[]")))
               :attributions (vec (note-attributions path (:id row))))
        (dissoc :topics_json))))

(defn- extract-terms [title summary topics]
  (->> (concat (str/split (str/lower-case (str title " " summary)) #"[^a-z0-9_-]+")
               (map #(str/lower-case (str %)) topics))
       (remove #(or (str/blank? %) (< (count %) 2)))
       distinct
       (take 64)))

(defn- term-inserts-sql [owner-id note-id terms]
  (str/join "\n"
            (for [t terms]
              (format "INSERT OR IGNORE INTO note_terms(owner_id, term, note_id) VALUES(%s, %s, %s);"
                      (sql-quote owner-id) (sql-quote t) (sql-quote note-id)))))

(defn create-note! [{:keys [path lock]} owner-id title summary topics source-conv-id]
  (locking lock
    (let [id (str "note-" (subs (str (java.util.UUID/randomUUID)) 0 8))
          ts (now-iso)
          topics-json (json/generate-string (vec topics))
          terms (extract-terms title summary topics)
          ev-payload (json/generate-string {:noteId id :title title :status "proposed"})]
      (exec-sql! path
                 (str "BEGIN IMMEDIATE;\n"
                      (format "INSERT INTO knowledge_notes(id, owner_id, title, summary, topics_json, source_conversation_id, status, valid_from, valid_to, supersedes_note_id, created_at) VALUES(%s, %s, %s, %s, %s, %s, 'proposed', %s, NULL, NULL, %s);\n"
                              (sql-quote id) (sql-quote owner-id) (sql-quote title) (sql-quote summary)
                              (sql-quote topics-json) (sql-quote source-conv-id) (sql-quote ts) (sql-quote ts))
                      (term-inserts-sql owner-id id terms) "\n"
                      (format "INSERT INTO domain_events(event_type, aggregate_id, owner_id, payload_json, created_at) VALUES('KnowledgeNoteCaptured', %s, %s, %s, %s);\n"
                              (sql-quote id) (sql-quote owner-id) (sql-quote ev-payload) (sql-quote ts))
                      "COMMIT;"))
      {:id id :owner_id owner-id :title title :summary summary :topics (vec topics)
       :source_conversation_id source-conv-id :status "proposed"
       :valid_from ts :valid_to nil :supersedes_note_id nil
       :attributions [] :created_at ts :reviewed_at nil})))

(defn get-note [{:keys [path]} note-id]
  (decode-note path
               (first (exec-sql! path
                                 (format "SELECT id, owner_id, title, summary, topics_json, source_conversation_id, status, valid_from, valid_to, supersedes_note_id, created_at, reviewed_at FROM knowledge_notes WHERE id = %s;"
                                         (sql-quote note-id))
                                 :json? true))))

(defn set-note-status! [{:keys [path lock]} note-id new-status]
  (locking lock
    (let [ts (now-iso)
          existing (get-note {:path path} note-id)
          ev-type (if (= "confirmed" new-status) "KnowledgeNoteConfirmed" "KnowledgeNoteRejected")
          ev-payload (json/generate-string {:noteId note-id :status new-status})]
      (exec-sql! path
                 (str "BEGIN IMMEDIATE;\n"
                      (format "UPDATE knowledge_notes SET status = %s, reviewed_at = %s WHERE id = %s;\n"
                              (sql-quote new-status) (sql-quote ts) (sql-quote note-id))
                      (format "INSERT INTO domain_events(event_type, aggregate_id, owner_id, payload_json, created_at) VALUES(%s, %s, %s, %s, %s);\n"
                              (sql-quote ev-type) (sql-quote note-id) (sql-quote (:owner_id existing))
                              (sql-quote ev-payload) (sql-quote ts))
                      "COMMIT;"))
      (get-note {:path path} note-id))))

(defn supersede-note! [{:keys [path lock]} owner-id old-note-id title summary topics]
  (locking lock
    (let [new-id (str "note-" (subs (str (java.util.UUID/randomUUID)) 0 8))
          ts (now-iso)
          topics-json (json/generate-string (vec topics))
          terms (extract-terms title summary topics)
          sup-payload (json/generate-string {:noteId old-note-id :supersededBy new-id})
          cap-payload (json/generate-string {:noteId new-id :title title :supersedes old-note-id :status "confirmed"})]
      (exec-sql! path
                 (str "BEGIN IMMEDIATE;\n"
                      (format "UPDATE knowledge_notes SET valid_to = %s WHERE id = %s AND owner_id = %s;\n"
                              (sql-quote ts) (sql-quote old-note-id) (sql-quote owner-id))
                      (format "INSERT INTO knowledge_notes(id, owner_id, title, summary, topics_json, source_conversation_id, status, valid_from, valid_to, supersedes_note_id, created_at, reviewed_at) VALUES(%s, %s, %s, %s, %s, NULL, 'confirmed', %s, NULL, %s, %s, %s);\n"
                              (sql-quote new-id) (sql-quote owner-id) (sql-quote title) (sql-quote summary)
                              (sql-quote topics-json) (sql-quote ts) (sql-quote old-note-id) (sql-quote ts) (sql-quote ts))
                      (term-inserts-sql owner-id new-id terms) "\n"
                      (format "INSERT INTO domain_events(event_type, aggregate_id, owner_id, payload_json, created_at) VALUES('KnowledgeNoteSuperseded', %s, %s, %s, %s);\n"
                              (sql-quote old-note-id) (sql-quote owner-id) (sql-quote sup-payload) (sql-quote ts))
                      (format "INSERT INTO domain_events(event_type, aggregate_id, owner_id, payload_json, created_at) VALUES('KnowledgeNoteConfirmed', %s, %s, %s, %s);\n"
                              (sql-quote new-id) (sql-quote owner-id) (sql-quote cap-payload) (sql-quote ts))
                      "COMMIT;"))
      {:prior (get-note {:path path} old-note-id)
       :note  (get-note {:path path} new-id)})))

(defn attribute-note-source! [{:keys [path lock]} owner-id note-id {:keys [person avatar-url source conference url]}]
  (locking lock
    (let [ts (now-iso)
          existing-person (first (exec-sql! path
                                            (format "SELECT id FROM people WHERE owner_id = %s AND name = %s;"
                                                    (sql-quote owner-id) (sql-quote person))
                                            :json? true))
          person-id (or (:id existing-person)
                        (str "person-" (subs (str (java.util.UUID/randomUUID)) 0 8)))
          source-id (str "src-" (subs (str (java.util.UUID/randomUUID)) 0 8))
          ev-payload (json/generate-string {:noteId note-id :person person :source source :url url})]
      (exec-sql! path
                 (str "BEGIN IMMEDIATE;\n"
                      (if existing-person
                        (if (not (str/blank? avatar-url))
                          (format "UPDATE people SET avatar_url = %s WHERE id = %s;\n"
                                  (sql-quote avatar-url) (sql-quote person-id))
                          "")
                        (format "INSERT INTO people(id, owner_id, name, avatar_url) VALUES(%s, %s, %s, %s);\n"
                                (sql-quote person-id) (sql-quote owner-id) (sql-quote person) (sql-quote avatar-url)))
                      (format "INSERT INTO sources(id, owner_id, person_id, title, conference, url) VALUES(%s, %s, %s, %s, %s, %s);\n"
                              (sql-quote source-id) (sql-quote owner-id) (sql-quote person-id)
                              (sql-quote source) (sql-quote conference) (sql-quote url))
                      (format "INSERT OR IGNORE INTO note_attributions(note_id, source_id) VALUES(%s, %s);\n"
                              (sql-quote note-id) (sql-quote source-id))
                      (format "INSERT INTO domain_events(event_type, aggregate_id, owner_id, payload_json, created_at) VALUES('NoteAttributionRecorded', %s, %s, %s, %s);\n"
                              (sql-quote note-id) (sql-quote owner-id) (sql-quote ev-payload) (sql-quote ts))
                      "COMMIT;"))
      (get-note {:path path} note-id))))

(defn list-notes [{:keys [path]} owner-id]
  (mapv #(decode-note path %)
        (exec-sql! path
                   (format "SELECT id, owner_id, title, summary, topics_json, source_conversation_id, status, valid_from, valid_to, supersedes_note_id, created_at, reviewed_at FROM knowledge_notes WHERE owner_id = %s ORDER BY rowid DESC;"
                           (sql-quote owner-id))
                   :json? true)))

(defn list-domain-events [{:keys [path]} owner-id since]
  (let [where (if (str/blank? since)
                (format "owner_id = %s" (sql-quote owner-id))
                (format "owner_id = %s AND created_at >= %s" (sql-quote owner-id) (sql-quote since)))]
    (mapv (fn [row]
            (-> row
                (assoc :payload (json/parse-string (or (:payload_json row) "{}") true))
                (dissoc :payload_json)))
          (exec-sql! path
                     (format "SELECT seq, event_type, aggregate_id, owner_id, payload_json, created_at FROM domain_events WHERE %s ORDER BY seq ASC;"
                             where)
                     :json? true))))
