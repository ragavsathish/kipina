(ns kipina.adapters.memory-event-store
  "Immutable-value in-memory EventStore adapter implementing kipina.ports.event-store/EventStore.
   Models events as an append-only vector of immutable facts (matching Datomic's tx-log
   and point-in-time db value semantics) with zero SQLite dependency."
  (:require [kipina.db :as db]
            [kipina.grain :as grain]
            [kipina.ports.event-store :as port]))

(defrecord MemoryEventStore [state*]
  port/EventStore
  (store-kind [_] :memory)

  (append-event! [_ evt {:keys [aggregate-type aggregate-id]}]
    (let [ts (or (:created_at evt) (db/now-iso))
          validated (grain/validate-event! (dissoc evt :created_at :seq :event_id :aggregate_type :aggregate_id))
          committed (volatile! nil)]
      (swap! state*
             (fn [{:keys [seq events]}]
               (let [next-seq (inc seq)
                     e (assoc validated
                              :seq next-seq
                              :event_id (str "evt-" (subs (str (random-uuid)) 0 8))
                              :aggregate_type (or aggregate-type "domain")
                              :aggregate_id (or aggregate-id (:conversation_id evt) (:task_id evt) (:note_id evt) "root")
                              :created_at ts)]
                 (vreset! committed e)
                 {:seq next-seq :events (conj events e)})))
      @committed))

  (read-events [_ owner-id {:keys [since types aggregate-id]}]
    (->> (:events @state*)
         (filter (fn [e]
                   (and (= owner-id (:owner_id e))
                        (or (nil? since) (>= (compare (:created_at e) since) 0))
                        (or (empty? types) (contains? types (:type e)))
                        (or (nil? aggregate-id) (= aggregate-id (:aggregate_id e))))))
         vec))

  (rebuild-projections! [_]
    {:replayed (count (:events @state*))}))

(defn make-store []
  (->MemoryEventStore (atom {:seq 0 :events []})))
