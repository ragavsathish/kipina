(ns kipina.event-store-port-test
  "Shared persistence-agnostic contract test suite proving every EventStore adapter
   (SQLite WAL today, Memory/Datomic-shape, and future Datomic Local/Pro) obeys the
   exact same schema validation, monotonic ordering, owner isolation, and replay guarantees."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [kipina.adapters.memory-event-store :as mem]
            [kipina.adapters.sqlite-event-store :as sqlite]
            [kipina.db :as db]
            [kipina.ports.event-store :as port]))

(defn- assert-event-store-contract! [label store]
  (testing (str "EventStore contract on " label)
    ;; 1. Schema-invalid event rejected before append (NFR-06.3)
    (is (thrown? clojure.lang.ExceptionInfo
                 (port/append-event! store {:type :ConversationStarted :owner_id "alice"} {})))
    (is (empty? (port/read-events store "alice" {})))

    ;; 2. Valid events append monotonically and isolate owners (NFR-06.2)
    (let [e1 (port/append-event! store
                                 {:type :ConversationStarted
                                  :conversation_id "conv-1"
                                  :owner_id "alice"
                                  :title "Datomic port test"}
                                 {:aggregate-type "conversation" :aggregate-id "conv-1"})
          e2 (port/append-event! store
                                 {:type :ModalityTransformed
                                  :conversation_id "conv-1"
                                  :owner_id "alice"
                                  :modality "diagram"
                                  :source_ref "canvas-1"}
                                 {:aggregate-type "canvas" :aggregate-id "canvas-1"})
          _bob (port/append-event! store
                                   {:type :ConversationStarted
                                    :conversation_id "conv-b"
                                    :owner_id "bob"
                                    :title "Bob secret"}
                                   {:aggregate-type "conversation" :aggregate-id "conv-b"})]
      (is (some? e1))
      (is (some? e2))
      (is (= 2 (count (port/read-events store "alice" {}))))
      (is (= 1 (count (port/read-events store "bob" {}))))
      (is (= [:ConversationStarted :ModalityTransformed]
             (mapv :type (port/read-events store "alice" {}))))
      (is (= [:ModalityTransformed]
             (mapv :type (port/read-events store "alice" {:types #{:ModalityTransformed}}))))
      (is (= ["canvas-1"]
             (mapv :aggregate_id (port/read-events store "alice" {:aggregate-id "canvas-1"}))))
      ;; 3. Deterministic projection rebuild (NFR-06.1)
      (is (some? (port/rebuild-projections! store))))))

(deftest persistence-agnostic-event-store-port-parity-test
  (testing "In-memory (Datomic tx-log shape) adapter satisfies EventStore port"
    (let [m (mem/make-store)]
      (is (= :memory (port/store-kind m)))
      (assert-event-store-contract! ":memory" m)))

  (testing "SQLite WAL adapter satisfies identical EventStore port"
    (let [db-path (str "/tmp/kipina-port-" (random-uuid) ".db")
          ds (db/make-datasource db-path)]
      (try
        (db/init-schema! ds)
        (let [s (sqlite/make-store ds)]
          (is (= :sqlite-wal (port/store-kind s)))
          (assert-event-store-contract! ":sqlite-wal" s))
        (finally
          (doseq [suf ["" "-wal" "-shm"]]
            (let [f (io/file (str db-path suf))]
              (when (.exists f) (.delete f)))))))))
