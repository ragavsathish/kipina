(ns kipina.store
  (:require ["node:fs" :refer [mkdirSync]]
            ["node:path" :refer [dirname]]
            ["node:crypto" :refer [randomUUID]]
            ["node:sqlite" :refer [DatabaseSync]]))

(defn now-iso []
  (.toISOString (js/Date.)))

(defn new-id [prefix]
  (let [raw (.replaceAll (randomUUID) "-" "")]
    (str prefix "-" (.slice raw 0 12))))

(defn parse-json-safe [raw fallback]
  (if (or (nil? raw) (= raw ""))
    fallback
    (try
      (js/JSON.parse raw)
      (catch :default _e fallback))))

(defn validate-event-envelope! [owner-id stream aggregate-id event-type payload]
  (when (or (nil? owner-id) (= (.trim (str owner-id)) ""))
    (throw (js/Error. "SchemaError: owner_id is required on every domain event")))
  (when (or (nil? stream) (= (.trim (str stream)) ""))
    (throw (js/Error. "SchemaError: stream is required on every domain event")))
  (when (or (nil? aggregate-id) (= (.trim (str aggregate-id)) ""))
    (throw (js/Error. "SchemaError: aggregate_id is required on every domain event")))
  (when (or (nil? event-type) (= (.trim (str event-type)) ""))
    (throw (js/Error. "SchemaError: event_type is required on every domain event")))
  (when (or (nil? payload) (not (= (js/typeof payload) "object")))
    (throw (js/Error. "SchemaError: payload object is required on every domain event"))))

(def FULL_SCHEMA_SQL "
CREATE TABLE IF NOT EXISTS domain_events (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  event_id TEXT UNIQUE NOT NULL,
  owner_id TEXT NOT NULL,
  stream TEXT NOT NULL,
  aggregate_id TEXT NOT NULL,
  event_type TEXT NOT NULL,
  payload TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_events_owner_seq ON domain_events(owner_id, seq);
CREATE INDEX IF NOT EXISTS idx_events_owner_agg ON domain_events(owner_id, aggregate_id, seq);

CREATE TABLE IF NOT EXISTS conversations (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL,
  title TEXT NOT NULL,
  compaction_held INTEGER NOT NULL DEFAULT 0,
  compaction_command_id TEXT,
  compaction_reason TEXT,
  compaction_summary TEXT,
  uncertain_turn_id TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_conv_owner ON conversations(owner_id, updated_at);

CREATE TABLE IF NOT EXISTS turns (
  id TEXT PRIMARY KEY,
  conversation_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  seq INTEGER NOT NULL,
  author TEXT NOT NULL,
  modality TEXT NOT NULL,
  message TEXT NOT NULL,
  tool_activity TEXT,
  uncertain INTEGER NOT NULL DEFAULT 0,
  aborted INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_turns_conv ON turns(conversation_id, seq);

CREATE TABLE IF NOT EXISTS compaction_commands (
  owner_id TEXT NOT NULL,
  conversation_id TEXT NOT NULL,
  command_id TEXT NOT NULL,
  status TEXT NOT NULL,
  summary TEXT,
  created_at TEXT NOT NULL,
  PRIMARY KEY (owner_id, conversation_id, command_id)
);

CREATE TABLE IF NOT EXISTS tasks (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL,
  request_id TEXT NOT NULL,
  workspace TEXT NOT NULL,
  instruction TEXT NOT NULL,
  status TEXT NOT NULL,
  pi_conv_id INTEGER,
  pi_task_id INTEGER,
  phase TEXT,
  restarts INTEGER NOT NULL DEFAULT 0,
  result_json TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(owner_id, request_id)
);
CREATE INDEX IF NOT EXISTS idx_tasks_owner ON tasks(owner_id, created_at);

CREATE TABLE IF NOT EXISTS task_routes (
  owner_id TEXT PRIMARY KEY,
  task_id TEXT NOT NULL,
  conversation_id TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS task_progress (
  id TEXT PRIMARY KEY,
  task_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  seq INTEGER NOT NULL,
  summary TEXT NOT NULL,
  percent INTEGER,
  narrated INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_task_progress_task ON task_progress(task_id, seq);

CREATE TABLE IF NOT EXISTS task_traces (
  id TEXT PRIMARY KEY,
  task_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  seq INTEGER NOT NULL,
  action TEXT NOT NULL,
  summary TEXT NOT NULL,
  url TEXT,
  screenshot_ref TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_task_traces_task ON task_traces(task_id, seq);

CREATE TABLE IF NOT EXISTS task_artifacts (
  id TEXT PRIMARY KEY,
  task_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  name TEXT NOT NULL,
  content_type TEXT NOT NULL,
  content TEXT NOT NULL,
  created_at TEXT NOT NULL,
  UNIQUE(task_id, name)
);

CREATE TABLE IF NOT EXISTS voice_sessions (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL,
  conversation_id TEXT NOT NULL,
  state TEXT NOT NULL,
  muted INTEGER NOT NULL DEFAULT 0,
  stop_reason TEXT,
  started_at TEXT NOT NULL,
  stopped_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_voice_owner ON voice_sessions(owner_id, started_at);

CREATE TABLE IF NOT EXISTS knowledge_notes (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL,
  title TEXT NOT NULL,
  summary TEXT NOT NULL,
  topics_json TEXT NOT NULL,
  status TEXT NOT NULL,
  source_conversation_id TEXT,
  source_canvas_id TEXT,
  evidence_quote TEXT,
  evidence_start INTEGER,
  evidence_end INTEGER,
  confidence REAL,
  supersedes_note_id TEXT,
  superseded_by_note_id TEXT,
  valid_from TEXT,
  valid_through TEXT,
  system_from TEXT NOT NULL,
  system_to TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_notes_owner_status ON knowledge_notes(owner_id, status);

CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING fts5(
  note_id UNINDEXED,
  owner_id UNINDEXED,
  title,
  summary,
  topics,
  people,
  tokenize='unicode61'
);

CREATE TABLE IF NOT EXISTS note_attributions (
  id TEXT PRIMARY KEY,
  note_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  person TEXT NOT NULL,
  avatar_url TEXT,
  source TEXT NOT NULL,
  conference TEXT,
  url TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_attr_note ON note_attributions(note_id, owner_id);
CREATE INDEX IF NOT EXISTS idx_attr_owner_person ON note_attributions(owner_id, person);

CREATE TABLE IF NOT EXISTS canvas_artifacts (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL,
  conversation_id TEXT,
  modality TEXT NOT NULL,
  title TEXT NOT NULL,
  current_version INTEGER NOT NULL DEFAULT 1,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_canvas_owner ON canvas_artifacts(owner_id, updated_at);

CREATE TABLE IF NOT EXISTS canvas_versions (
  id TEXT PRIMARY KEY,
  canvas_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  version INTEGER NOT NULL,
  content TEXT NOT NULL,
  summary TEXT,
  created_at TEXT NOT NULL,
  UNIQUE(canvas_id, version)
);

CREATE TABLE IF NOT EXISTS audio_settings (
  owner_id TEXT PRIMARY KEY,
  filter_name TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audio_diagnostics (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL,
  voice_session_id TEXT NOT NULL,
  conversation_id TEXT NOT NULL,
  filter_name TEXT NOT NULL,
  duration_ms INTEGER NOT NULL,
  dropped_chunks INTEGER NOT NULL,
  rms_db REAL NOT NULL,
  snr_db REAL NOT NULL,
  vad_json TEXT NOT NULL,
  waveform_json TEXT NOT NULL,
  created_at TEXT NOT NULL,
  seq INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_diag_owner_seq ON audio_diagnostics(owner_id, seq);
")

(defn sync-knowledge-fts! [db note-id owner-id]
  (let [note (.get (.prepare db "SELECT id, owner_id, title, summary, topics_json FROM knowledge_notes WHERE id = ? AND owner_id = ?") note-id owner-id)]
    (.run (.prepare db "DELETE FROM knowledge_fts WHERE note_id = ? AND owner_id = ?") note-id owner-id)
    (when note
      (let [topics (parse-json-safe (.-topics_json note) [])
            topics-str (.join topics " ")
            attrs (.all (.prepare db "SELECT person, source, conference FROM note_attributions WHERE note_id = ? AND owner_id = ?") note-id owner-id)
            people-str (.join (.map attrs (fn [a] (str (.-person a) " " (.-source a) " " (or (.-conference a) "")))) " ")]
        (.run (.prepare db "INSERT INTO knowledge_fts (note_id, owner_id, title, summary, topics, people) VALUES (?, ?, ?, ?, ?, ?)")
              note-id owner-id (.-title note) (.-summary note) topics-str people-str)))))

(defn apply-event-to-projections! [db evt]
  (let [etype (.-event_type evt)
        owner-id (.-owner_id evt)
        agg-id (.-aggregate_id evt)
        created-at (.-created_at evt)
        p (if (= (js/typeof (.-payload evt)) "string")
            (js/JSON.parse (.-payload evt))
            (.-payload evt))]
    (cond
      (= etype "ConversationStarted")
      (.run (.prepare db "INSERT OR REPLACE INTO conversations (id, owner_id, title, compaction_held, uncertain_turn_id, created_at, updated_at) VALUES (?, ?, ?, 0, NULL, ?, ?)")
            agg-id owner-id (or (.-title p) "Untitled conversation") created-at created-at)

      (or (= etype "TurnRecorded") (= etype "SpokenTurnRecorded"))
      (do
        (when (.-ownerTurn p)
          (let [t (.-ownerTurn p)]
            (.run (.prepare db "INSERT OR REPLACE INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)")
                  (.-id t) (.-conversationId p) owner-id (.-seq t) (.-author t) (.-modality t) (.-message t)
                  (if (.-toolActivity t) (js/JSON.stringify (.-toolActivity t)) nil)
                  (if (.-uncertain t) 1 0)
                  (or (.-createdAt t) created-at))))
        (when (.-assistantTurn p)
          (let [t (.-assistantTurn p)]
            (.run (.prepare db "INSERT OR REPLACE INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?)")
                  (.-id t) (.-conversationId p) owner-id (.-seq t) (.-author t) (.-modality t) (.-message t)
                  (if (.-toolActivity t) (js/JSON.stringify (.-toolActivity t)) nil)
                  (or (.-createdAt t) created-at))))
        (.run (.prepare db "UPDATE conversations SET updated_at = ? WHERE id = ? AND owner_id = ?")
              created-at (.-conversationId p) owner-id))

      (= etype "TurnMarkedUncertain")
      (do
        (.run (.prepare db "UPDATE turns SET uncertain = 1 WHERE id = ? AND owner_id = ?") (.-turnId p) owner-id)
        (.run (.prepare db "UPDATE conversations SET uncertain_turn_id = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
              (.-turnId p) created-at agg-id owner-id))

      (= etype "TurnAborted")
      (do
        (.run (.prepare db "UPDATE turns SET uncertain = 0, aborted = 1 WHERE id = ? AND owner_id = ?") (.-turnId p) owner-id)
        (.run (.prepare db "UPDATE conversations SET uncertain_turn_id = NULL, updated_at = ? WHERE id = ? AND owner_id = ?")
              created-at agg-id owner-id))

      (= etype "ContextCompactionHeld")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO compaction_commands (owner_id, conversation_id, command_id, status, summary, created_at) VALUES (?, ?, ?, 'held', NULL, ?)")
              owner-id agg-id (.-commandId p) created-at)
        (.run (.prepare db "UPDATE conversations SET compaction_held = 1, compaction_command_id = ?, compaction_reason = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
              (.-commandId p) (or (.-reason p) "service-restarted") created-at agg-id owner-id))

      (= etype "ContextCompacted")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO compaction_commands (owner_id, conversation_id, command_id, status, summary, created_at) VALUES (?, ?, ?, 'completed', ?, ?)")
              owner-id agg-id (.-commandId p) (or (.-summary p) "") created-at)
        (.run (.prepare db "UPDATE conversations SET compaction_held = 0, compaction_summary = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
              (or (.-summary p) "") created-at agg-id owner-id))

      (= etype "CompactionHoldCleared")
      (do
        (.run (.prepare db "UPDATE compaction_commands SET status = 'cleared' WHERE owner_id = ? AND conversation_id = ? AND command_id = ?")
              owner-id agg-id (.-commandId p))
        (.run (.prepare db "UPDATE conversations SET compaction_held = 0, compaction_command_id = NULL, compaction_reason = NULL, updated_at = ? WHERE id = ? AND owner_id = ?")
              created-at agg-id owner-id))

      (= etype "TaskAdmitted")
      (.run (.prepare db "INSERT OR REPLACE INTO tasks (id, owner_id, request_id, workspace, instruction, status, pi_conv_id, pi_task_id, phase, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            agg-id owner-id (.-requestId p) (.-workspace p) (.-instruction p) (or (.-status p) "accepted")
            (.-piConvId p) (.-piTaskId p) (.-phase p) created-at created-at)

      (= etype "TaskRoutingAttached")
      (.run (.prepare db "INSERT OR REPLACE INTO task_routes (owner_id, task_id, conversation_id, updated_at) VALUES (?, ?, ?, ?)")
            owner-id agg-id (.-conversationId p) created-at)

      (= etype "TaskRoutingDetached")
      (.run (.prepare db "DELETE FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id agg-id)

      (= etype "TaskProgressRecorded")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO task_progress (id, task_id, owner_id, seq, summary, percent, narrated, created_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)")
              (.-progressId p) agg-id owner-id (.-seq p) (.-summary p) (if (nil? (.-percent p)) nil (.-percent p)) created-at)
        (.run (.prepare db "UPDATE tasks SET status = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
              (or (.-status p) "running") created-at agg-id owner-id))

      (= etype "TaskCompleted")
      (.run (.prepare db "UPDATE tasks SET status = 'completed', phase = ?, result_json = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
            (or (.-phase p) "artifact") (if (.-result p) (js/JSON.stringify (.-result p)) nil) created-at agg-id owner-id)

      (= etype "TaskCanceled")
      (.run (.prepare db "UPDATE tasks SET status = 'canceled', updated_at = ? WHERE id = ? AND owner_id = ?")
            created-at agg-id owner-id)

      (= etype "AgentActionTraceRecorded")
      (.run (.prepare db "INSERT OR REPLACE INTO task_traces (id, task_id, owner_id, seq, action, summary, url, screenshot_ref, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
            (.-traceId p) agg-id owner-id (.-seq p) (or (.-action p) "browser.step") (.-summary p) (.-url p) (.-screenshotRef p) created-at)

      (= etype "TaskArtifactStored")
      (.run (.prepare db "INSERT OR REPLACE INTO task_artifacts (id, task_id, owner_id, name, content_type, content, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
            (.-artifactId p) agg-id owner-id (.-name p) (or (.-contentType p) "text/plain") (.-content p) created-at)

      (= etype "VoiceSessionStarted")
      (.run (.prepare db "INSERT OR REPLACE INTO voice_sessions (id, owner_id, conversation_id, state, muted, stop_reason, started_at, stopped_at) VALUES (?, ?, ?, 'listening', 0, NULL, ?, NULL)")
            agg-id owner-id (.-conversationId p) created-at)

      (= etype "VoiceMuteToggled")
      (.run (.prepare db "UPDATE voice_sessions SET muted = ? WHERE id = ? AND owner_id = ?")
            (if (.-muted p) 1 0) agg-id owner-id)

      (= etype "VoiceSessionStopped")
      (.run (.prepare db "UPDATE voice_sessions SET state = 'stopped', stop_reason = ?, stopped_at = ? WHERE id = ? AND owner_id = ?")
            (or (.-reason p) "owner-stop") created-at agg-id owner-id)

      (= etype "KnowledgeNoteCaptured")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO knowledge_notes (id, owner_id, title, summary, topics_json, status, source_conversation_id, source_canvas_id, evidence_quote, evidence_start, evidence_end, confidence, supersedes_note_id, valid_from, system_from, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
              agg-id owner-id (.-title p) (.-summary p) (js/JSON.stringify (or (.-topics p) []))
              (or (.-status p) "proposed") (.-sourceConversationId p) (.-sourceCanvasId p)
              (.-evidenceQuote p) (.-evidenceStart p) (.-evidenceEnd p) (.-confidence p)
              (.-supersedesNoteId p) (.-validFrom p) created-at created-at created-at)
        (sync-knowledge-fts! db agg-id owner-id))

      (= etype "KnowledgeNoteEvidenceCorrected")
      (do
        (.run (.prepare db "UPDATE knowledge_notes SET evidence_quote = ?, evidence_start = ?, evidence_end = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
              (.-quote p) (.-start p) (.-end p) created-at agg-id owner-id)
        (sync-knowledge-fts! db agg-id owner-id))

      (= etype "KnowledgeNoteConfirmed")
      (.run (.prepare db "UPDATE knowledge_notes SET status = 'confirmed', valid_from = COALESCE(valid_from, ?), updated_at = ? WHERE id = ? AND owner_id = ?")
            created-at created-at agg-id owner-id)

      (= etype "KnowledgeNoteRejected")
      (.run (.prepare db "UPDATE knowledge_notes SET status = 'rejected', updated_at = ? WHERE id = ? AND owner_id = ?")
            created-at agg-id owner-id)

      (= etype "KnowledgeNoteSuperseded")
      (.run (.prepare db "UPDATE knowledge_notes SET status = 'superseded', superseded_by_note_id = ?, valid_through = ?, system_to = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
            (.-supersededBy p) created-at created-at created-at agg-id owner-id)

      (= etype "NoteAttributionRecorded")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO note_attributions (id, note_id, owner_id, person, avatar_url, source, conference, url, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
              (.-attributionId p) agg-id owner-id (.-person p) (.-avatarUrl p) (.-source p) (.-conference p) (.-url p) created-at)
        (sync-knowledge-fts! db agg-id owner-id))

      (= etype "ModalityTransformed")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO canvas_artifacts (id, owner_id, conversation_id, modality, title, current_version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, ?, ?)")
              agg-id owner-id (.-conversationId p) (.-modality p) (.-title p) created-at created-at)
        (.run (.prepare db "INSERT OR REPLACE INTO canvas_versions (id, canvas_id, owner_id, version, content, summary, created_at) VALUES (?, ?, ?, 1, ?, ?, ?)")
              (.-versionId p) agg-id owner-id (.-content p) (.-summary p) created-at))

      (= etype "CanvasEditRecorded")
      (do
        (.run (.prepare db "INSERT OR REPLACE INTO canvas_versions (id, canvas_id, owner_id, version, content, summary, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
              (.-versionId p) agg-id owner-id (.-version p) (.-content p) (.-summary p) created-at)
        (.run (.prepare db "UPDATE canvas_artifacts SET current_version = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
              (.-version p) created-at agg-id owner-id))

      (= etype "AudioFilterSelected")
      (.run (.prepare db "INSERT OR REPLACE INTO audio_settings (owner_id, filter_name, updated_at) VALUES (?, ?, ?)")
            owner-id (.-filter p) created-at)

      (= etype "AudioDiagnosticRecorded")
      (.run (.prepare db "INSERT OR REPLACE INTO audio_diagnostics (id, owner_id, voice_session_id, conversation_id, filter_name, duration_ms, dropped_chunks, rms_db, snr_db, vad_json, waveform_json, created_at, seq) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            agg-id owner-id (.-voiceSessionId p) (.-conversationId p) (.-filter p)
            (.-durationMs p) (.-droppedChunks p) (.-rmsDb p) (.-snrDb p)
            (js/JSON.stringify (or (.-vad p) [])) (js/JSON.stringify (or (.-waveform p) []))
            created-at (.-seq p))

      (= etype "AudioDiagnosticEvicted")
      (.run (.prepare db "DELETE FROM audio_diagnostics WHERE id = ? AND owner_id = ?") agg-id owner-id)

      :else nil)))

(defn create-sqlite-store [db-path]
  (when (and db-path (not= db-path ":memory:"))
    (mkdirSync (dirname db-path) #js {:recursive true}))
  (let [db (DatabaseSync. (or db-path ":memory:") #js {:timeout 5000})]
    (.exec db "PRAGMA journal_mode = WAL;")
    (.exec db "PRAGMA synchronous = FULL;")
    (.exec db "PRAGMA foreign_keys = ON;")
    (.exec db "PRAGMA busy_timeout = 5000;")
    (.exec db FULL_SCHEMA_SQL)
    (let [orig-prep (.bind (.-prepare db) db)
          stmt-cache (js/Map.)
          norm-args (fn [args]
                      (.map (js/Array.from (or args #js [])) (fn [x] (if (nil? x) nil x))))]
      (set! (.-prepare db)
            (fn [sql]
              (or (.get stmt-cache sql)
                  (let [raw-stmt (orig-prep sql)
                        o-run (.bind (.-run raw-stmt) raw-stmt)
                        o-get (.bind (.-get raw-stmt) raw-stmt)
                        o-all (.bind (.-all raw-stmt) raw-stmt)
                        wrapped #js {:run (fn [& args] (.apply o-run raw-stmt (norm-args args)))
                                     :get (fn [& args] (.apply o-get raw-stmt (norm-args args)))
                                     :all (fn [& args] (.apply o-all raw-stmt (norm-args args)))}]
                    (.set stmt-cache sql wrapped)
                    wrapped)))))
    (let [append-stmt (.prepare db "INSERT INTO domain_events (event_id, owner_id, stream, aggregate_id, event_type, payload, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
          with-tx (fn [work]
                    (.exec db "BEGIN IMMEDIATE;")
                    (try
                      (let [res (work db)]
                        (.exec db "COMMIT;")
                        res)
                      (catch :default err
                        (try (.exec db "ROLLBACK;") (catch :default _e nil))
                        (throw err))))
          append-event! (fn [owner-id stream aggregate-id event-type payload]
                          (validate-event-envelope! owner-id stream aggregate-id event-type payload)
                          (let [event-id (new-id "evt")
                                created-at (now-iso)
                                payload-str (js/JSON.stringify payload)]
                            (.run append-stmt event-id owner-id stream aggregate-id event-type payload-str created-at)
                            {:eventId event-id
                             :ownerId owner-id
                             :stream stream
                             :aggregateId aggregate-id
                             :eventType event-type
                             :payload payload
                             :createdAt created-at}))
          read-events (fn [owner-id opts]
                        (when (or (nil? owner-id) (= (.trim (str owner-id)) ""))
                          (throw (js/Error. "owner_id is required to read events")))
                        (let [o (or opts {})
                              agg-id (.-aggregateId o)
                              etype (.-eventType o)
                              since (.-since o)
                              clauses ["owner_id = ?"]
                              params [owner-id]]
                          (when agg-id
                            (.push clauses "aggregate_id = ?")
                            (.push params agg-id))
                          (when etype
                            (.push clauses "event_type = ?")
                            (.push params etype))
                          (when since
                            (.push clauses "created_at >= ?")
                            (.push params since))
                          (let [sql (str "SELECT seq, event_id, owner_id, stream, aggregate_id, event_type, payload, created_at FROM domain_events WHERE "
                                         (.join clauses " AND ")
                                         " ORDER BY seq ASC")
                                stmt (.prepare db sql)
                                rows (.apply (.-all stmt) stmt params)]
                            (.map rows (fn [r]
                                         {:seq (.-seq r)
                                          :eventId (.-event_id r)
                                          :ownerId (.-owner_id r)
                                          :stream (.-stream r)
                                          :aggregateId (.-aggregate_id r)
                                          :eventType (.-event_type r)
                                          :payload (parse-json-safe (.-payload r) {})
                                          :createdAt (.-created_at r)})))))
          rebuild-projections! (fn [owner-id]
                                 (when (or (nil? owner-id) (= (.trim (str owner-id)) ""))
                                   (throw (js/Error. "owner_id is required to rebuild projections")))
                                 (with-tx
                                   (fn [tx-db]
                                     (doseq [tbl ["turns" "compaction_commands" "conversations"
                                                  "task_routes" "task_progress" "task_traces" "task_artifacts" "tasks"
                                                  "voice_sessions" "note_attributions" "knowledge_fts" "knowledge_notes"
                                                  "canvas_versions" "canvas_artifacts" "audio_diagnostics" "audio_settings"]]
                                       (.run (.prepare tx-db (str "DELETE FROM " tbl " WHERE owner_id = ?")) owner-id))
                                     (let [rows (.all (.prepare tx-db "SELECT seq, event_id, owner_id, stream, aggregate_id, event_type, payload, created_at FROM domain_events WHERE owner_id = ? ORDER BY seq ASC") owner-id)]
                                       (doseq [r rows]
                                         (apply-event-to-projections! tx-db r))
                                       (.-length rows)))))]
      {:storeKind "sqlite-wal"
       :db db
       :dbPath (or db-path ":memory:")
       :withTx with-tx
       :appendEvent append-event!
       :readEvents read-events
       :rebuildProjections rebuild-projections!
       :syncKnowledgeFts (fn [note-id owner-id] (sync-knowledge-fts! db note-id owner-id))
       :close (fn [] (try (.close db) (catch :default _e nil)))})))

(defn create-memory-store []
  (create-sqlite-store ":memory:"))
