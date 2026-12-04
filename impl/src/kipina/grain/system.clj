(ns kipina.grain.system
  "Integrant-style lifecycle and command dispatcher for Kipinä Core on ObneyAI Grain
   (grain-core-v2 + grain-event-store-sqlite-v3 + LMDB read-model cache)."
  (:require [ai.obney.grain.event-store-v3.interface :as es]
            [ai.obney.grain.event-store-sqlite-v3.interface]
            [ai.obney.grain.command-processor-v2.interface :as cp]
            [ai.obney.grain.kv-store.interface :as kv]
            [ai.obney.grain.kv-store-lmdb.interface :as lmdb]
            [ai.obney.grain.time.interface :as gtime]
            [kipina.grain.twin])
  (:import [java.nio.charset StandardCharsets]
           [java.util UUID]))

(defn owner->tenant-id
  "Deterministically maps a verified owner login string to a structural Grain :tenant-id UUID."
  ^UUID [^String owner-id]
  (UUID/nameUUIDFromBytes (.getBytes (str "kipina-owner:" owner-id) StandardCharsets/UTF_8)))

(defn start-system
  "Starts Kipinä's embedded SQLite WAL Grain Event Store and LMDB Read-Model Cache."
  [{:keys [db-file lmdb-dir db-name]
    :or {db-name "kipina-read-models"}}]
  (let [event-store (es/start {:conn {:type :sqlite :database-file db-file}})
        cache       (kv/start (lmdb/->KV-Store-LMDB {:storage-dir lmdb-dir :db-name db-name}))]
    {:event-store event-store
     :cache       cache
     :stopped?    (atom false)}))

(defn stop-system
  [{:keys [event-store cache stopped?]}]
  (when (or (nil? stopped?) (compare-and-set! stopped? false true))
    (when cache (kv/stop cache))
    (when event-store (es/stop event-store))))

(defn owner-context
  [system owner-id]
  (assoc system :tenant-id (owner->tenant-id owner-id)))

(defn dispatch!
  "Dispatches a Grain command for a verified owner."
  [system owner-id cmd-name payload]
  (cp/process-command
   (assoc (owner-context system owner-id)
          :command (merge {:command/name cmd-name
                           :command/id (random-uuid)
                           :command/timestamp (gtime/now)}
                          payload))))
