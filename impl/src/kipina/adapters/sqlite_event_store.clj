(ns kipina.adapters.sqlite-event-store
  "SQLite WAL adapter implementing kipina.ports.event-store/EventStore."
  (:require [cheshire.core :as json]
            [kipina.db :as db]
            [kipina.ports.event-store :as port]))

(defrecord SqliteWalEventStore [ds]
  port/EventStore
  (store-kind [_] :sqlite-wal)

  (append-event! [_ evt opts]
    (db/with-write-tx ds
      (fn [tx]
        (db/append-event-in-tx! tx evt opts))))

  (read-events [_ owner-id {:keys [since types aggregate-id]}]
    (let [rows (db/query ds ["SELECT seq, event_id, owner_id, event_type, aggregate_type, aggregate_id, payload_json, created_at
                              FROM domain_events
                              WHERE owner_id = ?
                              ORDER BY seq ASC"
                             owner-id])]
      (->> rows
           (map (fn [r]
                  (let [payload (json/parse-string (:payload_json r) true)]
                    (assoc payload
                           :seq (:seq r)
                           :event_id (:event_id r)
                           :owner_id (:owner_id r)
                           :type (keyword (:event_type r))
                           :aggregate_type (:aggregate_type r)
                           :aggregate_id (:aggregate_id r)
                           :created_at (:created_at r)))))
           (filter (fn [e]
                     (and (or (nil? since) (>= (compare (:created_at e) since) 0))
                          (or (empty? types) (contains? types (:type e)))
                          (or (nil? aggregate-id) (= aggregate-id (:aggregate_id e))))))
           vec)))

  (rebuild-projections! [_]
    (db/rebuild-read-models! ds)))

(defn make-store [ds]
  (->SqliteWalEventStore ds))
