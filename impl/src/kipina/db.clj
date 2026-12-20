(ns kipina.db
  (:require [cheshire.core :as json])
  (:import [java.sql Connection DriverManager]))

(defonce conn (atom nil))

(def ^:private schema-statements
  ["PRAGMA journal_mode=WAL"
   "PRAGMA busy_timeout=5000"
   "CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)"
   "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')"
   "CREATE TABLE IF NOT EXISTS voice_sessions(id TEXT PRIMARY KEY,owner TEXT,conversation_id TEXT,context_id TEXT,input_filter TEXT DEFAULT 'voxlock',started_at_ms INTEGER DEFAULT 0,state TEXT,stop_reason TEXT,offer_token TEXT)"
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
   "CREATE INDEX IF NOT EXISTS idx_domain_events_owner_agg ON domain_events(owner_id, aggregate_id, id)"])

(def ^:private voice-session-migrations
  [["input_filter" "TEXT DEFAULT 'voxlock'"]
   ["started_at_ms" "INTEGER DEFAULT 0"]])

(def ^:private knowledge-note-migrations
  [["source_canvas_id" "TEXT"]])

(defn- row-map [rs meta col-count]
  (into {}
        (for [i (range 1 (inc col-count))]
          [(keyword (.getColumnLabel meta i)) (.getObject rs i)])))

(defn result-rows [rs]
  (let [meta (.getMetaData rs)
        col-count (.getColumnCount meta)]
    (loop [out []]
      (if (.next rs)
        (recur (conj out (row-map rs meta col-count)))
        out))))

(defn- execute-sql! [^Connection c sql]
  (with-open [st (.createStatement c)]
    (.execute st sql)))

(defn- existing-columns [^Connection c table-name]
  (with-open [st (.createStatement c)
              rs (.executeQuery st (str "PRAGMA table_info(" table-name ")"))]
    (set (map :name (result-rows rs)))))

(defn- ensure-columns! [^Connection c table-name migrations]
  (let [cols (existing-columns c table-name)]
    (doseq [[col ddl] migrations
            :when (not (contains? cols col))]
      (execute-sql! c (str "ALTER TABLE " table-name " ADD COLUMN " col " " ddl)))))

(defn- ensure-voice-session-columns! [^Connection c]
  (ensure-columns! c "voice_sessions" voice-session-migrations))

(defn ensure-knowledge-note-columns! [^Connection c]
  (ensure-columns! c "knowledge_notes" knowledge-note-migrations))

(defn init! []
  (let [path (or (System/getenv "KIPINA_DB_PATH") "kipina.sqlite")
        c (DriverManager/getConnection (str "jdbc:sqlite:" path))]
    (reset! conn c)
    (doseq [sql schema-statements]
      (execute-sql! c sql))
    (ensure-voice-session-columns! c)
    (ensure-knowledge-note-columns! c)
    c))

(defn with-transaction [f]
  (let [^Connection c @conn]
    (locking c
      (let [prev-auto (.getAutoCommit c)]
        (.setAutoCommit c false)
        (try
          (let [res (f)]
            (.commit c)
            res)
          (catch Throwable t
            (try (.rollback c) (catch Throwable _ nil))
            (throw t))
          (finally
            (.setAutoCommit c prev-auto)))))))

(defn query [sql & args]
  (let [c @conn]
    (locking c
      (with-open [stmt (.prepareStatement c sql)]
        (doseq [[i v] (map-indexed vector args)]
          (.setObject stmt (inc i) v))
        (with-open [rs (.executeQuery stmt)]
          (result-rows rs))))))

(defn exec! [sql & args]
  (let [c @conn]
    (locking c
      (with-open [stmt (.prepareStatement c sql)]
        (doseq [[i v] (map-indexed vector args)]
          (.setObject stmt (inc i) v))
        (.executeUpdate stmt)))))

(defn recent-turns [conversation-id limit]
  (->> (query "SELECT role,content FROM turns WHERE conversation_id=? ORDER BY id DESC LIMIT ?"
              conversation-id limit)
       reverse
       vec))

(defn audit! [id phase data]
  (exec! "INSERT INTO audit(task_id,phase,data) VALUES(?,?,?)"
         id phase (json/generate-string data)))
