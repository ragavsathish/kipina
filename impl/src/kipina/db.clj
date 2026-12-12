(ns kipina.db (:require [cheshire.core :as json]) (:import [java.sql DriverManager]))
(defonce conn (atom nil))
(defn init! []
  (let [p (or (System/getenv "KIPINA_DB_PATH") "kipina.sqlite") c (DriverManager/getConnection (str "jdbc:sqlite:" p))]
    (reset! conn c)
    (doseq [s ["PRAGMA journal_mode=WAL" "CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)" "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')" "CREATE TABLE IF NOT EXISTS voice_sessions(id TEXT PRIMARY KEY,owner TEXT,conversation_id TEXT,context_id TEXT,state TEXT,stop_reason TEXT,offer_token TEXT)" "CREATE TABLE IF NOT EXISTS tasks(id TEXT PRIMARY KEY,owner TEXT,request_id TEXT,workspace TEXT,instruction TEXT,status TEXT,UNIQUE(owner,request_id))" "CREATE TABLE IF NOT EXISTS audit(id INTEGER PRIMARY KEY AUTOINCREMENT,task_id TEXT,phase TEXT,data TEXT)" "CREATE TABLE IF NOT EXISTS knowledge_notes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,title TEXT NOT NULL,summary TEXT NOT NULL,topics TEXT NOT NULL,person TEXT,source_conversation_id TEXT,status TEXT NOT NULL DEFAULT 'proposed',created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"]]
      (with-open [st (.createStatement c)] (.execute st s)))
    c))
(defn- row-map [r m n]
  (into {} (for [i (range 1 (inc n))] [(keyword (.getColumnLabel m i)) (.getObject r i)])))
(defn result-rows [r]
  (let [m (.getMetaData r) n (.getColumnCount m)]
    (loop [out []]
      (if (.next r)
        (recur (conj out (row-map r m n)))
        out))))
(defn query [sql & args]
  (let [c @conn]
    (with-open [p (.prepareStatement c sql)]
      (doseq [[i v] (map-indexed vector args)] (.setObject p (inc i) v))
      (with-open [r (.executeQuery p)] (result-rows r)))))
(defn exec! [sql & args]
  (let [c @conn]
    (locking c
      (with-open [p (.prepareStatement c sql)]
        (doseq [[i v] (map-indexed vector args)] (.setObject p (inc i) v))
        (.executeUpdate p)))))
(defn audit! [id phase data]
  (exec! "INSERT INTO audit(task_id,phase,data) VALUES(?,?,?)" id phase (json/generate-string data)))
