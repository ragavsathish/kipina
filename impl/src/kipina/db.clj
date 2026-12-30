(ns kipina.db
  (:require [cheshire.core :as json]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs])
  (:import [org.sqlite SQLiteConfig$JournalMode SQLiteConfig$SynchronousMode SQLiteDataSource]))

(defonce datasource (atom nil))
(def ^:dynamic *connectable* nil)

(def ^:private query-opts {:builder-fn rs/as-unqualified-lower-maps})

(def ^:private schema-statements
  ["CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)"
   "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')"
   "CREATE TABLE IF NOT EXISTS voice_sessions(id TEXT PRIMARY KEY,owner TEXT,conversation_id TEXT,context_id TEXT,input_filter TEXT DEFAULT 'voxlock',started_at_ms INTEGER DEFAULT 0,state TEXT,stop_reason TEXT)"
   "CREATE TABLE IF NOT EXISTS audio_diagnostics(id TEXT PRIMARY KEY,owner TEXT NOT NULL,voice_session_id TEXT NOT NULL,input_filter TEXT NOT NULL,duration_ms INTEGER NOT NULL,dropped_chunks INTEGER NOT NULL,latency_ms REAL,suppression_db REAL,created_at INTEGER NOT NULL)"
   "CREATE INDEX IF NOT EXISTS idx_audio_diagnostics_owner_created ON audio_diagnostics(owner, created_at DESC)"
   "CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY,owner TEXT,request_id TEXT,workspace TEXT,instruction TEXT,status TEXT,UNIQUE(owner,request_id))"
   "CREATE TABLE IF NOT EXISTS audit(id INTEGER PRIMARY KEY AUTOINCREMENT,task_id TEXT,phase TEXT,data TEXT)"
   "CREATE TABLE IF NOT EXISTS knowledge_notes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,title TEXT NOT NULL,summary TEXT NOT NULL,topics TEXT NOT NULL,person TEXT,source_conversation_id TEXT,source_canvas_id TEXT,status TEXT NOT NULL DEFAULT 'proposed',created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
   "CREATE TABLE IF NOT EXISTS canvases(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,conversation_id TEXT,modality TEXT NOT NULL,resource_uri TEXT NOT NULL,title TEXT NOT NULL,current_version INTEGER NOT NULL,created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
   "CREATE INDEX IF NOT EXISTS idx_canvases_owner_created ON canvases(owner_id, created_at)"
   "CREATE TABLE IF NOT EXISTS canvas_versions(id INTEGER PRIMARY KEY AUTOINCREMENT,canvas_id TEXT NOT NULL,version INTEGER NOT NULL,content TEXT NOT NULL,summary TEXT,created_at TEXT NOT NULL,UNIQUE(canvas_id,version))"
   "CREATE INDEX IF NOT EXISTS idx_canvas_versions_canvas_ver ON canvas_versions(canvas_id, version)"
   "CREATE TABLE IF NOT EXISTS domain_events(id INTEGER PRIMARY KEY AUTOINCREMENT,owner_id TEXT NOT NULL,aggregate_id TEXT NOT NULL,event_type TEXT NOT NULL,payload TEXT NOT NULL,created_at TEXT NOT NULL)"
   "CREATE INDEX IF NOT EXISTS idx_domain_events_owner_agg ON domain_events(owner_id, aggregate_id, id)"
   "CREATE TABLE IF NOT EXISTS whatsapp_routes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,jid TEXT NOT NULL,mattermost_channel_id TEXT NOT NULL,channel_slug TEXT,inbound INTEGER NOT NULL DEFAULT 1,outbound_mode TEXT NOT NULL DEFAULT 'approval_required',created_at TEXT NOT NULL,updated_at TEXT NOT NULL,UNIQUE(owner_id,jid))"
   "CREATE INDEX IF NOT EXISTS idx_whatsapp_routes_jid ON whatsapp_routes(jid)"
   "CREATE TABLE IF NOT EXISTS whatsapp_drafts(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,route_id TEXT NOT NULL,jid TEXT NOT NULL,mattermost_channel_id TEXT NOT NULL,mattermost_post_id TEXT,text TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'pending_approval',external_message_id TEXT,created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
   "CREATE INDEX IF NOT EXISTS idx_whatsapp_drafts_owner ON whatsapp_drafts(owner_id, created_at DESC)"])

(def ^:private voice-session-migrations
  [["input_filter" "TEXT DEFAULT 'voxlock'"]
   ["started_at_ms" "INTEGER DEFAULT 0"]])

(def ^:private knowledge-note-migrations
  [["source_canvas_id" "TEXT"]])

(defn make-datasource [path]
  (let [ds (SQLiteDataSource.)]
    (.setUrl ds (str "jdbc:sqlite:" path))
    (doto (.getConfig ds)
      (.setJournalMode SQLiteConfig$JournalMode/WAL)
      (.setBusyTimeout 5000)
      (.setSynchronous SQLiteConfig$SynchronousMode/FULL))
    ds))

(defn- connectable []
  (or *connectable* @datasource))

(defn- existing-columns [ds table-name]
  (let [rows (jdbc/execute! ds [(str "PRAGMA table_info(" table-name ")")] query-opts)]
    (set (map :name rows))))

(defn- ensure-columns! [ds table-name migrations]
  (let [cols (existing-columns ds table-name)]
    (doseq [[col ddl] migrations
            :when (not (contains? cols col))]
      (jdbc/execute! ds [(str "ALTER TABLE " table-name " ADD COLUMN " col " " ddl)]))))

(defn ensure-voice-session-columns! [ds]
  (ensure-columns! ds "voice_sessions" voice-session-migrations))

(defn ensure-knowledge-note-columns! [ds]
  (ensure-columns! ds "knowledge_notes" knowledge-note-migrations))

(defn init-path! [path]
  (let [ds (make-datasource path)]
    (reset! datasource ds)
    (doseq [sql schema-statements]
      (jdbc/execute! ds [sql]))
    (ensure-voice-session-columns! ds)
    (ensure-knowledge-note-columns! ds)
    ds))

(defn init! []
  (init-path! (or (System/getenv "KIPINA_DB_PATH") "kipina.sqlite")))

(defn with-transaction [f]
  (if *connectable*
    (f)
    (jdbc/with-transaction [tx @datasource]
      (binding [*connectable* tx]
        (f)))))

(defn query [sql & args]
  (vec (jdbc/execute! (connectable) (into [sql] args) query-opts)))

(defn exec! [sql & args]
  (let [res (jdbc/execute! (connectable) (into [sql] args))]
    (long (or (:next.jdbc/update-count (first res)) 0))))

(defn recent-turns [conversation-id limit]
  (->> (query "SELECT role,content FROM turns WHERE conversation_id=? ORDER BY id DESC LIMIT ?"
              conversation-id limit)
       reverse
       vec))

(defn audit! [id phase data]
  (exec! "INSERT INTO audit(task_id,phase,data) VALUES(?,?,?)"
         id phase (json/generate-string data)))
