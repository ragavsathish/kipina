(ns kipina.db
  "Embedded SQLite WAL event store & normalized read-model projections (ADR-002, ADR-007).
   Commits domain_events and normalized read-model projections in a single ACID transaction,
   supports cold-cache deterministic replay (NFR-06.1), and indexed knowledge search (NFR-05.2)."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kipina.grain :as grain]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]))

(defonce write-lock (Object.))

(def ^:private jdbc-opts
  {:builder-fn rs/as-unqualified-lower-maps})

(defn now-iso []
  (str (java.time.Instant/now)))

(defn ensure-parent-dir! [db-path]
  (when-not (= db-path ":memory:")
    (let [f (io/file db-path)
          p (.getParentFile f)]
      (when (and p (not (.exists p)))
        (.mkdirs p)))))

(defn make-datasource [db-path]
  (ensure-parent-dir! db-path)
  (jdbc/get-datasource {:dbtype "sqlite" :dbname db-path}))

(defn configure-wal! [ds]
  (with-open [conn (jdbc/get-connection ds)]
    (doseq [pragma ["PRAGMA journal_mode = WAL;"
                    "PRAGMA synchronous = FULL;"
                    "PRAGMA foreign_keys = ON;"
                    "PRAGMA busy_timeout = 5000;"
                    "PRAGMA temp_store = MEMORY;"]]
      (jdbc/execute! conn [pragma]))))

(def ^:private ddl-statements
  ["CREATE TABLE IF NOT EXISTS domain_events (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      event_id TEXT NOT NULL UNIQUE,
      owner_id TEXT NOT NULL,
      event_type TEXT NOT NULL,
      aggregate_type TEXT,
      aggregate_id TEXT,
      payload_json TEXT NOT NULL,
      created_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_domain_events_owner_seq ON domain_events(owner_id, seq);"

   "CREATE TABLE IF NOT EXISTS conversations (
      id TEXT PRIMARY KEY,
      owner_id TEXT NOT NULL,
      title TEXT NOT NULL,
      pending_uncertain_turn_id TEXT,
      pending_uncertain_message TEXT,
      compaction_held_cmd_id TEXT,
      compaction_held_reason TEXT,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_conversations_owner_updated ON conversations(owner_id, updated_at DESC);"

   "CREATE TABLE IF NOT EXISTS turns (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      conversation_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      author TEXT NOT NULL,
      modality TEXT NOT NULL,
      message TEXT NOT NULL,
      tool_name TEXT,
      status TEXT NOT NULL DEFAULT 'committed',
      created_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_turns_owner_conv_seq ON turns(owner_id, conversation_id, seq);"

   "CREATE TABLE IF NOT EXISTS compaction_commands (
      owner_id TEXT NOT NULL,
      conversation_id TEXT NOT NULL,
      command_id TEXT NOT NULL,
      status TEXT NOT NULL,
      reason TEXT,
      updated_at TEXT NOT NULL,
      PRIMARY KEY (owner_id, conversation_id, command_id)
    );"

   "CREATE TABLE IF NOT EXISTS voice_sessions (
      id TEXT PRIMARY KEY,
      owner_id TEXT NOT NULL,
      conversation_id TEXT NOT NULL,
      state TEXT NOT NULL,
      muted INTEGER NOT NULL DEFAULT 0,
      playback_active INTEGER NOT NULL DEFAULT 0,
      stop_reason TEXT,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_voice_owner_created ON voice_sessions(owner_id, created_at DESC);"

   "CREATE TABLE IF NOT EXISTS canvas_presentations (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      owner_id TEXT NOT NULL,
      conversation_id TEXT NOT NULL,
      modality TEXT NOT NULL,
      source_ref TEXT,
      content TEXT NOT NULL,
      created_at TEXT NOT NULL
    );"

   "CREATE TABLE IF NOT EXISTS canvases (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      owner_id TEXT NOT NULL,
      conversation_id TEXT NOT NULL,
      modality TEXT NOT NULL,
      title TEXT NOT NULL,
      current_version INTEGER NOT NULL DEFAULT 1,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_canvases_owner_updated ON canvases(owner_id, updated_at DESC);"

   "CREATE TABLE IF NOT EXISTS canvas_versions (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      canvas_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      version INTEGER NOT NULL,
      content TEXT NOT NULL,
      summary TEXT,
      created_at TEXT NOT NULL,
      UNIQUE (canvas_id, version)
    );"

   "CREATE TABLE IF NOT EXISTS tasks (
      id TEXT PRIMARY KEY,
      owner_id TEXT NOT NULL,
      request_id TEXT NOT NULL,
      workspace TEXT NOT NULL,
      instruction TEXT NOT NULL,
      canonical_key TEXT NOT NULL,
      status TEXT NOT NULL DEFAULT 'accepted',
      routed INTEGER NOT NULL DEFAULT 0,
      summary TEXT,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL,
      UNIQUE (owner_id, request_id)
    );"
   "CREATE INDEX IF NOT EXISTS idx_tasks_owner_created ON tasks(owner_id, created_at DESC);"

   "CREATE TABLE IF NOT EXISTS task_progress (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      task_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      message TEXT NOT NULL,
      created_at TEXT NOT NULL
    );"

   "CREATE TABLE IF NOT EXISTS task_traces (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      task_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      summary TEXT NOT NULL,
      created_at TEXT NOT NULL
    );"

   "CREATE TABLE IF NOT EXISTS task_artifacts (
      id TEXT PRIMARY KEY,
      task_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      name TEXT NOT NULL,
      content_type TEXT NOT NULL,
      body TEXT NOT NULL,
      created_at TEXT NOT NULL,
      UNIQUE (task_id, name)
    );"

   "CREATE TABLE IF NOT EXISTS knowledge_notes (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      owner_id TEXT NOT NULL,
      title TEXT NOT NULL,
      summary TEXT NOT NULL,
      status TEXT NOT NULL,
      source_conversation_id TEXT,
      source_turn_id TEXT,
      evidence_quote TEXT,
      evidence_start INTEGER,
      evidence_end INTEGER,
      confidence REAL DEFAULT 0.9,
      supersedes_note_id TEXT,
      superseded_by TEXT,
      valid_from TEXT NOT NULL,
      valid_to TEXT,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_notes_owner_status_seq ON knowledge_notes(owner_id, status, seq DESC);"
   "CREATE INDEX IF NOT EXISTS idx_notes_owner_valid_to ON knowledge_notes(owner_id, valid_to);"

   "CREATE TABLE IF NOT EXISTS note_topics (
      note_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      topic TEXT NOT NULL,
      topic_norm TEXT NOT NULL,
      PRIMARY KEY (note_id, topic_norm)
    );"
   "CREATE INDEX IF NOT EXISTS idx_note_topics_owner_norm ON note_topics(owner_id, topic_norm, note_id);"

   "CREATE TABLE IF NOT EXISTS note_terms (
      owner_id TEXT NOT NULL,
      term TEXT NOT NULL,
      note_id TEXT NOT NULL,
      PRIMARY KEY (owner_id, term, note_id)
    );"
   "CREATE INDEX IF NOT EXISTS idx_note_terms_lookup ON note_terms(owner_id, term);"

   "CREATE TABLE IF NOT EXISTS note_attributions (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      note_id TEXT NOT NULL,
      owner_id TEXT NOT NULL,
      person TEXT NOT NULL,
      person_norm TEXT NOT NULL,
      avatar_url TEXT,
      source_title TEXT NOT NULL,
      conference TEXT,
      url TEXT NOT NULL,
      created_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_note_attr_owner_person ON note_attributions(owner_id, person_norm, note_id);"
   "CREATE INDEX IF NOT EXISTS idx_note_attr_owner_note ON note_attributions(owner_id, note_id);"

   "CREATE TABLE IF NOT EXISTS audio_diagnostics (
      seq INTEGER PRIMARY KEY AUTOINCREMENT,
      id TEXT NOT NULL UNIQUE,
      owner_id TEXT NOT NULL,
      voice_session_id TEXT,
      filter_mode TEXT NOT NULL,
      duration_ms INTEGER NOT NULL DEFAULT 1200,
      dropped_chunks INTEGER NOT NULL DEFAULT 0,
      rms_db REAL NOT NULL DEFAULT -18.5,
      snr_db REAL NOT NULL DEFAULT 22.4,
      created_at TEXT NOT NULL
    );"
   "CREATE INDEX IF NOT EXISTS idx_audio_diag_owner_seq ON audio_diagnostics(owner_id, seq);"

   "CREATE TABLE IF NOT EXISTS owner_prefs (
      owner_id TEXT PRIMARY KEY,
      audio_filter TEXT NOT NULL DEFAULT 'voxlock',
      updated_at TEXT NOT NULL
    );"])

(defn init-schema! [ds]
  (configure-wal! ds)
  (locking write-lock
    (with-open [conn (jdbc/get-connection ds)]
      (doseq [stmt ddl-statements]
        (jdbc/execute! conn [stmt]))
      ;; FTS5 virtual table for fast substring/prefix/keyword search (NFR-05.2)
      (jdbc/execute! conn
                     ["CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING fts5(
                         note_id UNINDEXED,
                         owner_id UNINDEXED,
                         title,
                         summary,
                         topics_text,
                         tokenize='unicode61'
                       );"])))
  ds)

(defn tokenize-terms [s]
  (->> (str/split (str/lower-case (str s)) #"[^\p{L}\p{N}]+")
       (remove str/blank?)
       distinct))

(defn- index-note-terms! [tx owner-id note-id title summary topics]
  (let [topics-str (str/join " " topics)
        terms (tokenize-terms (str title " " summary " " topics-str))]
    (jdbc/execute! tx ["DELETE FROM note_terms WHERE owner_id = ? AND note_id = ?" owner-id note-id])
    (doseq [term terms]
      (jdbc/execute! tx ["INSERT OR IGNORE INTO note_terms(owner_id, term, note_id) VALUES (?, ?, ?)"
                         owner-id term note-id]))
    (jdbc/execute! tx ["DELETE FROM knowledge_fts WHERE note_id = ?" note-id])
    (jdbc/execute! tx ["INSERT INTO knowledge_fts(note_id, owner_id, title, summary, topics_text) VALUES (?, ?, ?, ?, ?)"
                       note-id owner-id title summary topics-str])))

(defn apply-event-to-db!
  "Project a single domain event into normalized SQLite tables inside the active transaction."
  [tx {:keys [type owner_id created_at] :as evt}]
  (let [ts (or created_at (now-iso))]
    (case type
      :ConversationStarted
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO conversations(id, owner_id, title, created_at, updated_at)
                       VALUES (?, ?, ?, ?, ?)"
                      (:conversation_id evt) owner_id (:title evt) ts ts])

      :TurnRecorded
      (do
        (jdbc/execute! tx
                       ["INSERT OR IGNORE INTO turns(id, conversation_id, owner_id, author, modality, message, status, created_at)
                         VALUES (?, ?, ?, ?, ?, ?, 'committed', ?)"
                        (:turn_id evt) (:conversation_id evt) owner_id (:author evt)
                        (or (:modality evt) "text") (:message evt) ts])
        (jdbc/execute! tx
                       ["UPDATE conversations SET updated_at = ? WHERE id = ? AND owner_id = ?"
                        ts (:conversation_id evt) owner_id]))

      :ToolActivityRecorded
      (do
        (jdbc/execute! tx
                       ["INSERT OR IGNORE INTO turns(id, conversation_id, owner_id, author, modality, message, tool_name, status, created_at)
                         VALUES (?, ?, ?, 'tool', 'tool', ?, ?, ?, ?)"
                        (or (:turn_id evt) (str "tool-" (random-uuid)))
                        (:conversation_id evt) owner_id
                        (str (:tool_name evt) " -> " (:status evt))
                        (:tool_name evt) (:status evt) ts])
        (jdbc/execute! tx
                       ["UPDATE conversations SET updated_at = ? WHERE id = ? AND owner_id = ?"
                        ts (:conversation_id evt) owner_id]))

      :TurnMarkedUncertain
      (jdbc/execute! tx
                     ["UPDATE conversations SET pending_uncertain_turn_id = ?, pending_uncertain_message = ?, updated_at = ?
                       WHERE id = ? AND owner_id = ?"
                      (:turn_id evt) (:message evt) ts (:conversation_id evt) owner_id])

      :TurnAborted
      (jdbc/execute! tx
                     ["UPDATE conversations SET pending_uncertain_turn_id = NULL, pending_uncertain_message = NULL, updated_at = ?
                       WHERE id = ? AND owner_id = ?"
                      ts (:conversation_id evt) owner_id])

      :ContextCompacted
      (do
        (jdbc/execute! tx
                       ["INSERT OR REPLACE INTO compaction_commands(owner_id, conversation_id, command_id, status, reason, updated_at)
                         VALUES (?, ?, ?, 'compacted', NULL, ?)"
                        owner_id (:conversation_id evt) (:command_id evt) ts])
        (jdbc/execute! tx
                       ["UPDATE conversations SET compaction_held_cmd_id = NULL, compaction_held_reason = NULL, updated_at = ?
                         WHERE id = ? AND owner_id = ?"
                        ts (:conversation_id evt) owner_id]))

      :ContextCompactionHeld
      (do
        (jdbc/execute! tx
                       ["INSERT OR REPLACE INTO compaction_commands(owner_id, conversation_id, command_id, status, reason, updated_at)
                         VALUES (?, ?, ?, 'held', ?, ?)"
                        owner_id (:conversation_id evt) (:command_id evt) (:reason evt) ts])
        (jdbc/execute! tx
                       ["UPDATE conversations SET compaction_held_cmd_id = ?, compaction_held_reason = ?, updated_at = ?
                         WHERE id = ? AND owner_id = ?"
                        (:command_id evt) (:reason evt) ts (:conversation_id evt) owner_id]))

      :CompactionHoldCleared
      (do
        (jdbc/execute! tx
                       ["INSERT OR REPLACE INTO compaction_commands(owner_id, conversation_id, command_id, status, reason, updated_at)
                         VALUES (?, ?, ?, 'cleared', NULL, ?)"
                        owner_id (:conversation_id evt) (:command_id evt) ts])
        (jdbc/execute! tx
                       ["UPDATE conversations SET compaction_held_cmd_id = NULL, compaction_held_reason = NULL, updated_at = ?
                         WHERE id = ? AND owner_id = ?"
                        ts (:conversation_id evt) owner_id]))

      :VoiceSessionStarted
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO voice_sessions(id, owner_id, conversation_id, state, muted, playback_active, created_at, updated_at)
                       VALUES (?, ?, ?, 'listening', 0, 0, ?, ?)"
                      (:voice_session_id evt) owner_id (:conversation_id evt) ts ts])

      :VoiceMuteToggled
      (jdbc/execute! tx
                     ["UPDATE voice_sessions SET muted = ?, updated_at = ? WHERE id = ? AND owner_id = ?"
                      (if (:muted evt) 1 0) ts (:voice_session_id evt) owner_id])

      :SpokenTurnRecorded
      (do
        (jdbc/execute! tx
                       ["INSERT OR IGNORE INTO turns(id, conversation_id, owner_id, author, modality, message, status, created_at)
                         VALUES (?, ?, ?, ?, 'voice', ?, 'committed', ?)"
                        (:turn_id evt) (:conversation_id evt) owner_id
                        (or (:author evt) "owner") (:transcript evt) ts])
        (jdbc/execute! tx
                       ["UPDATE voice_sessions SET playback_active = 1, updated_at = ? WHERE id = ? AND owner_id = ?"
                        ts (:voice_session_id evt) owner_id])
        (jdbc/execute! tx
                       ["UPDATE conversations SET updated_at = ? WHERE id = ? AND owner_id = ?"
                        ts (:conversation_id evt) owner_id]))

      :VisualPresentationRendered
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO canvas_presentations(id, owner_id, conversation_id, modality, source_ref, content, created_at)
                       VALUES (?, ?, ?, ?, ?, ?, ?)"
                      (or (:presentation_id evt) (str "pres-" (random-uuid)))
                      owner_id (:conversation_id evt) (:modality evt) (:source_ref evt) (:content evt) ts])

      :VoiceTurnInterrupted
      (jdbc/execute! tx
                     ["UPDATE voice_sessions SET playback_active = 0, state = 'listening', updated_at = ?
                       WHERE id = ? AND owner_id = ? AND state = 'listening'"
                      ts (:voice_session_id evt) owner_id])

      :VoiceSessionStopped
      (jdbc/execute! tx
                     ["UPDATE voice_sessions SET state = 'stopped', stop_reason = ?, playback_active = 0, updated_at = ?
                       WHERE id = ? AND owner_id = ?"
                      (:reason evt) ts (:voice_session_id evt) owner_id])

      :ModalityTransformed
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO canvas_presentations(id, owner_id, conversation_id, modality, source_ref, content, created_at)
                       VALUES (?, ?, ?, ?, ?, ?, ?)"
                      (or (:presentation_id evt) (str "mod-" (random-uuid)))
                      owner_id (:conversation_id evt) (:modality evt) (:source_ref evt)
                      (or (:content evt) (str "Transformed " (:source_ref evt) " -> " (:modality evt))) ts])

      :CanvasEditRecorded
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO canvas_presentations(id, owner_id, conversation_id, modality, source_ref, content, created_at)
                       VALUES (?, ?, ?, 'canvas-edit', ?, ?, ?)"
                      (or (:presentation_id evt) (str "edit-" (random-uuid)))
                      owner_id (:conversation_id evt) (:source_ref evt) (:summary evt) ts])

      :TaskAdmitted
      (let [ck (json/generate-string [(:workspace evt) (:instruction evt)])]
        (jdbc/execute! tx
                       ["INSERT INTO tasks(id, owner_id, request_id, workspace, instruction, canonical_key, status, routed, created_at, updated_at)
                         VALUES (?, ?, ?, ?, ?, ?, 'accepted', 0, ?, ?)"
                        (:task_id evt) owner_id (:request_id evt) (:workspace evt)
                        (:instruction evt) ck ts ts]))

      :TaskReused
      nil

      :TaskConflictRefused
      nil

      :TaskRoutingAttached
      (do
        (jdbc/execute! tx ["UPDATE tasks SET routed = 0, updated_at = ? WHERE owner_id = ?" ts owner_id])
        (jdbc/execute! tx ["UPDATE tasks SET routed = 1, updated_at = ? WHERE id = ? AND owner_id = ?"
                           ts (:task_id evt) owner_id]))

      :TaskRoutingDetached
      (jdbc/execute! tx ["UPDATE tasks SET routed = 0, updated_at = ? WHERE id = ? AND owner_id = ?"
                         ts (:task_id evt) owner_id])

      :TaskProgressRecorded
      (do
        (jdbc/execute! tx ["INSERT INTO task_progress(task_id, owner_id, message, created_at) VALUES (?, ?, ?, ?)"
                           (:task_id evt) owner_id (:message evt) ts])
        (jdbc/execute! tx ["UPDATE tasks SET status = 'running', updated_at = ? WHERE id = ? AND owner_id = ? AND status IN ('accepted', 'running')"
                           ts (:task_id evt) owner_id]))

      :TaskCompleted
      (jdbc/execute! tx ["UPDATE tasks SET status = 'completed', summary = ?, updated_at = ? WHERE id = ? AND owner_id = ?"
                         (:summary evt) ts (:task_id evt) owner_id])

      :TaskCanceled
      (jdbc/execute! tx ["UPDATE tasks SET status = 'canceled', routed = 0, updated_at = ? WHERE id = ? AND owner_id = ?"
                         ts (:task_id evt) owner_id])

      :AgentActionTraceRecorded
      (jdbc/execute! tx ["INSERT INTO task_traces(task_id, owner_id, summary, created_at) VALUES (?, ?, ?, ?)"
                         (:task_id evt) owner_id (:summary evt) ts])

      :KnowledgeNoteCaptured
      (let [topics (vec (remove str/blank? (map str/trim (or (:topics evt) []))))
            nid (:note_id evt)
            title (:title evt)
            summary (:summary evt)]
        (jdbc/execute! tx
                       ["INSERT OR IGNORE INTO knowledge_notes(
                           id, owner_id, title, summary, status, source_conversation_id, source_turn_id,
                           evidence_quote, evidence_start, evidence_end, confidence,
                           supersedes_note_id, valid_from, valid_to, created_at, updated_at)
                         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)"
                        nid owner_id title summary (or (:status evt) "proposed")
                        (:source_conversation_id evt) (:source_turn_id evt)
                        (:evidence_quote evt) (:evidence_start evt) (:evidence_end evt)
                        (or (:confidence evt) 0.92)
                        (:supersedes_note_id evt)
                        (or (:valid_from evt) ts) ts ts])
        (doseq [topic topics]
          (jdbc/execute! tx
                         ["INSERT OR IGNORE INTO note_topics(note_id, owner_id, topic, topic_norm)
                           VALUES (?, ?, ?, ?)"
                          nid owner_id topic (str/lower-case topic)]))
        (index-note-terms! tx owner_id nid title summary topics))

      :KnowledgeNoteEvidenceCorrected
      (jdbc/execute! tx
                     ["UPDATE knowledge_notes SET evidence_quote = ?, evidence_start = ?, evidence_end = ?, updated_at = ?
                       WHERE id = ? AND owner_id = ?"
                      (:quote evt) (:start evt) (:end evt) ts (:note_id evt) owner_id])

      :KnowledgeNoteConfirmed
      (jdbc/execute! tx
                     ["UPDATE knowledge_notes SET status = 'confirmed', updated_at = ? WHERE id = ? AND owner_id = ?"
                      ts (:note_id evt) owner_id])

      :KnowledgeNoteRejected
      (jdbc/execute! tx
                     ["UPDATE knowledge_notes SET status = 'rejected', updated_at = ? WHERE id = ? AND owner_id = ?"
                      ts (:note_id evt) owner_id])

      :KnowledgeNoteSuperseded
      (jdbc/execute! tx
                     ["UPDATE knowledge_notes SET status = 'superseded', superseded_by = ?, valid_to = ?, updated_at = ?
                       WHERE id = ? AND owner_id = ?"
                      (:superseded_by evt) (or (:valid_to evt) ts) ts (:note_id evt) owner_id])

      :NoteAttributionRecorded
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO note_attributions(id, note_id, owner_id, person, person_norm, avatar_url, source_title, conference, url, created_at)
                       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                      (or (:attr_id evt) (str "attr-" (random-uuid)))
                      (:note_id evt) owner_id
                      (:person evt) (str/lower-case (str/trim (:person evt)))
                      (:avatar_url evt) (:source evt) (:conference evt) (:url evt) ts])

      :AudioFilterSelected
      (jdbc/execute! tx
                     ["INSERT OR REPLACE INTO owner_prefs(owner_id, audio_filter, updated_at) VALUES (?, ?, ?)"
                      owner_id (:filter_mode evt) ts])

      :AudioDiagnosticRecorded
      (jdbc/execute! tx
                     ["INSERT OR IGNORE INTO audio_diagnostics(id, owner_id, voice_session_id, filter_mode, duration_ms, dropped_chunks, created_at)
                       VALUES (?, ?, ?, ?, ?, ?, ?)"
                      (:diag_id evt) owner_id (:voice_session_id evt) (:filter_mode evt)
                      (or (:duration_ms evt) 1400) (or (:dropped_chunks evt) 0) ts])

      :AudioDiagnosticEvicted
      (jdbc/execute! tx
                     ["DELETE FROM audio_diagnostics WHERE id = ? AND owner_id = ?"
                      (:diag_id evt) owner_id])

      nil)))

(declare with-write-tx append-event-in-tx!)

(defn commit-events!
  "Atomically validate, append domain_events, and apply projections in a single SQLite WAL transaction."
  [ds events & [opts]]
  (let [ts (now-iso)]
    (with-write-tx ds
      (fn [conn]
        (mapv (fn [e]
                (append-event-in-tx! conn (assoc e :created_at (or (:created_at e) ts)) opts))
              events)))))

(defn with-write-tx
  "Execute f with a single serialized BEGIN IMMEDIATE SQLite WAL transaction.
   Supports appending events atomically after performing serialized reads (e.g. idempotent AdmitTask)."
  [ds f]
  (locking write-lock
    (with-open [conn (jdbc/get-connection ds)]
      (jdbc/execute! conn ["PRAGMA foreign_keys = ON;"])
      (jdbc/execute! conn ["PRAGMA busy_timeout = 5000;"])
      (jdbc/execute! conn ["BEGIN IMMEDIATE;"])
      (try
        (let [res (f conn)]
          (jdbc/execute! conn ["COMMIT;"])
          res)
        (catch Throwable t
          (try (jdbc/execute! conn ["ROLLBACK;"]) (catch Throwable _))
          (throw t))))))

(defn append-event-in-tx!
  "Append one validated event and update projection inside an already-open BEGIN IMMEDIATE transaction."
  [conn evt & [{:keys [aggregate-type aggregate-id]}]]
  (let [ts (or (:created_at evt) (now-iso))
        evt-full (assoc evt :created_at ts)
        _ (grain/validate-event!
            (select-keys evt-full
                         (case (:type evt-full)
                           :ConversationStarted [:type :conversation_id :owner_id :title]
                           :TurnRecorded [:type :turn_id :conversation_id :owner_id :author :modality :message]
                           :ToolActivityRecorded [:type :conversation_id :owner_id :tool_name :status]
                           :TurnMarkedUncertain [:type :conversation_id :owner_id :turn_id :message]
                           :TurnAborted [:type :conversation_id :owner_id :turn_id]
                           :ContextCompacted [:type :conversation_id :owner_id :command_id]
                           :ContextCompactionHeld [:type :conversation_id :owner_id :command_id :reason]
                           :CompactionHoldCleared [:type :conversation_id :owner_id :command_id]
                           :VoiceSessionStarted [:type :voice_session_id :conversation_id :owner_id :state]
                           :VoiceMuteToggled [:type :voice_session_id :owner_id :muted]
                           :SpokenTurnRecorded [:type :turn_id :voice_session_id :conversation_id :owner_id :author :modality :transcript]
                           :VisualPresentationRendered [:type :conversation_id :owner_id :modality :content]
                           :VoiceTurnInterrupted [:type :voice_session_id :owner_id]
                           :VoiceSessionStopped [:type :voice_session_id :owner_id :reason]
                           :ModalityTransformed [:type :conversation_id :owner_id :modality :source_ref]
                           :CanvasEditRecorded [:type :conversation_id :owner_id :summary]
                           :TaskAdmitted [:type :task_id :owner_id :request_id :workspace :instruction]
                           :TaskReused [:type :task_id :owner_id :request_id]
                           :TaskConflictRefused [:type :owner_id :request_id :message]
                           :TaskRoutingAttached [:type :owner_id :task_id]
                           :TaskRoutingDetached [:type :owner_id :task_id]
                           :TaskProgressRecorded [:type :owner_id :task_id :message]
                           :TaskCompleted [:type :owner_id :task_id :summary]
                           :TaskCanceled [:type :owner_id :task_id]
                           :AgentActionTraceRecorded [:type :owner_id :task_id :summary]
                           :KnowledgeNoteCaptured [:type :note_id :owner_id :title :summary :status]
                           :KnowledgeNoteEvidenceCorrected [:type :note_id :owner_id :quote]
                           :KnowledgeNoteConfirmed [:type :note_id :owner_id]
                           :KnowledgeNoteRejected [:type :note_id :owner_id]
                           :KnowledgeNoteSuperseded [:type :note_id :owner_id :superseded_by :valid_to]
                           :NoteAttributionRecorded [:type :note_id :owner_id :person :source :url]
                           :AudioFilterSelected [:type :owner_id :filter_mode]
                           :AudioDiagnosticRecorded [:type :diag_id :owner_id :voice_session_id :filter_mode :dropped_chunks]
                           :AudioDiagnosticEvicted [:type :diag_id :owner_id]
                           (keys evt-full))))
        eid (str "evt-" (random-uuid))
        agg-type (or aggregate-type :domain)
        agg-id (or aggregate-id (:note_id evt-full) (:task_id evt-full)
                   (:voice_session_id evt-full) (:conversation_id evt-full))]
    (jdbc/execute! conn
                   ["INSERT INTO domain_events(event_id, owner_id, event_type, aggregate_type, aggregate_id, payload_json, created_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?)"
                    eid (:owner_id evt-full) (name (:type evt-full))
                    (name agg-type) agg-id (json/generate-string evt-full) ts])
    (apply-event-to-db! conn evt-full)
    evt-full))

(defn query
  [ds sql-params]
  (with-open [conn (jdbc/get-connection ds)]
    (jdbc/execute! conn sql-params jdbc-opts)))

(defn query-one
  [ds sql-params]
  (with-open [conn (jdbc/get-connection ds)]
    (jdbc/execute-one! conn sql-params jdbc-opts)))

(defn query-tx
  [conn sql-params]
  (jdbc/execute! conn sql-params jdbc-opts))

(defn query-one-tx
  [conn sql-params]
  (jdbc/execute-one! conn sql-params jdbc-opts))

(defn rebuild-read-models!
  "Deterministic cold-cache rebuild: clears normalized projection tables and replays
   domain_events in exact causal seq order (NFR-06.1)."
  [ds]
  (with-write-tx ds
    (fn [conn]
      (doseq [tbl ["owner_prefs" "audio_diagnostics" "note_attributions"
                   "note_terms" "note_topics" "knowledge_fts" "knowledge_notes"
                   "task_traces" "task_progress" "tasks"
                   "canvas_presentations" "voice_sessions"
                   "compaction_commands" "turns" "conversations"]]
        (jdbc/execute! conn [(str "DELETE FROM " tbl)]))
      (let [rows (query-tx conn ["SELECT seq, owner_id, event_type, payload_json, created_at FROM domain_events ORDER BY seq ASC"])]
        (doseq [r rows]
          (let [evt (-> (json/parse-string (:payload_json r) true)
                        (assoc :type (keyword (:event_type r))
                               :owner_id (:owner_id r)
                               :created_at (:created_at r)))]
            (apply-event-to-db! conn evt)))
        {:replayed (count rows)}))))
