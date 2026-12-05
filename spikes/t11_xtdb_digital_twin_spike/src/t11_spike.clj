(ns t11-spike
  "Spike T11: Evaluate XTDB v2 (v2.1.0) embedded node for Bounded Context #5
   (Digital Twin & Attribution: UR-06 bi-temporality, UR-07 attribution,
   Catch-Me-Up deltas, ADR-008 EventStore port parity, and single-host footprint)."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [malli.core :as m]
            [xtdb.api :as xt]
            [xtdb.node :as xtn])
  (:import [java.io File]
           [java.nio.file Files]
           [java.time Instant]))

(defn- delete-tree! [^File f]
  (when (.exists f)
    (when (.isDirectory f)
      (doseq [c (.listFiles f)]
        (delete-tree! c)))
    (.delete f)))

(defn- dir-size-bytes [^File f]
  (if (.isDirectory f)
    (reduce + 0 (map dir-size-bytes (.listFiles f)))
    (.length f)))

(defn- mem-summary []
  (let [rt (Runtime/getRuntime)
        heap-mb (/ (- (.totalMemory rt) (.freeMemory rt)) (* 1024.0 1024.0))
        pid (.pid (java.lang.ProcessHandle/current))
        rss-mb (try
                 (let [p (.exec rt (into-array String ["ps" "-o" "rss=" "-p" (str pid)]))
                       out (str/trim (slurp (.getInputStream p)))]
                   (.waitFor p)
                   (when (seq out)
                     (format "%.1f" (/ (Long/parseLong out) 1024.0))))
                 (catch Exception _ "n/a"))]
    (format "heap=%.1f MB, RSS=%s MB" heap-mb (or rss-mb "n/a"))))

(defn- ms-since [t0]
  (/ (- (System/nanoTime) t0) 1e6))

(def ^:private event-schema
  [:or
   [:map
    [:type [:= :ConversationStarted]]
    [:conversation_id string?]
    [:owner_id string?]
    [:title string?]]
   [:map
    [:type [:= :ModalityTransformed]]
    [:conversation_id string?]
    [:owner_id string?]
    [:modality string?]
    [:source_ref string?]]])

(defprotocol EventStore
  (store-kind [store])
  (append-event! [store evt opts])
  (read-events [store owner-id opts])
  (rebuild-projections! [store]))

(defrecord XtdbEventStore [node seq-atom]
  EventStore
  (store-kind [_] :xtdb-v2)
  (append-event! [_ evt opts]
    (when-not (m/validate event-schema evt)
      (throw (ex-info "Invalid domain event" {:event evt})))
    (let [s (swap! seq-atom inc)
          eid (str "evt-" s)
          now (str (Instant/now))
          doc {:xt/id eid
               :seq s
               :event_id eid
               :event_type (name (:type evt))
               :owner_id (:owner_id evt)
               :aggregate_type (or (:aggregate-type opts) "unknown")
               :aggregate_id (or (:aggregate-id opts) "unknown")
               :payload (pr-str evt)
               :created_at now}]
      (xt/execute-tx node [[:put-docs :domain_events doc]])
      (assoc evt :seq s :event_id eid :created_at now)))
  (read-events [_ owner-id opts]
    (let [rows (xt/q node
                     ["SELECT _id, seq, event_type, owner_id, aggregate_id, payload, created_at
                       FROM domain_events
                       WHERE owner_id = ?
                       ORDER BY seq ASC" owner-id])
          types (:types opts)
          agg-id (:aggregate-id opts)]
      (->> rows
           (map (fn [r]
                  (let [evt (read-string (:payload r))]
                    (assoc evt
                           :seq (:seq r)
                           :event_id (:xt/id r)
                           :aggregate_id (:aggregate-id r)
                           :created_at (:created-at r)))))
           (filter (fn [e]
                     (and (or (nil? types) (contains? types (:type e)))
                          (or (nil? agg-id) (= agg-id (:aggregate_id e))))))
           vec)))
  (rebuild-projections! [_]
    {:replayed (count (xt/q node "SELECT _id FROM domain_events"))}))

(defn- start-local-node [base-dir]
  (xtn/start-node
   {:log [:local {:path (str base-dir "/log")}]
    :storage [:local {:path (str base-dir "/storage")}]}))

(defn- assert! [pred msg]
  (when-not pred
    (throw (ex-info (str "ASSERTION FAILED: " msg) {}))))

(defn -main [& _]
  (let [tmp-dir (.toFile (Files/createTempDirectory "kipina-t11-xtdb-" (make-array java.nio.file.attribute.FileAttribute 0)))
        base-path (.getAbsolutePath tmp-dir)]
    (try
      (println "=== Spike T11: XTDB v2.1.0 Embedded Digital Twin Evaluation ===")
      (let [t0 (System/nanoTime)
            node (start-local-node base-path)
            boot-ms (ms-since t0)]
        (println (format "1. Cold boot (local log + storage): %.1f ms (%s)" boot-ms (mem-summary)))

        ;; --- Test 1: Bi-temporal supersede & retroactive correction (UR-06) ---
        (let [tx1 (xt/execute-tx node
                   ["INSERT INTO knowledge_notes
                     (_id, owner_id, summary, status, attributed_person, attributed_url, _valid_from)
                     VALUES
                     ('note-arch-1', 'owner-1', 'Use microservices', 'confirmed',
                      'Rich Hickey', 'https://youtu.be/rI8tNMsozo0',
                      TIMESTAMP '2026-01-01T00:00:00Z')"])
              sys-t1 (:system-time tx1)
              _ (Thread/sleep 20)
              tx2 (xt/execute-tx node
                   ["INSERT INTO knowledge_notes
                     (_id, owner_id, summary, status, attributed_person, attributed_url, _valid_from)
                     VALUES
                     ('note-arch-1', 'owner-1', 'Use Modular Monolith + Grain', 'confirmed',
                      'Simon Brown', 'https://c4model.com',
                      TIMESTAMP '2026-03-01T00:00:00Z')"])
              sys-t2 (:system-time tx2)
              _ (Thread/sleep 20)
              _tx3 (xt/execute-tx node
                    ["UPDATE knowledge_notes
                      FOR PORTION OF VALID_TIME FROM TIMESTAMP '2026-01-01T00:00:00Z'
                                                TO TIMESTAMP '2026-03-01T00:00:00Z'
                      SET summary = 'Use Modular Monolith (initial draft)'
                      WHERE _id = 'note-arch-1'"])

              ;; Query A: Current valid time (latest system time)
              q-now (xt/q node
                     "SELECT _id, summary, attributed_person, attributed_url
                      FROM knowledge_notes
                      WHERE _id = 'note-arch-1'")
              ;; Query B: Valid time Feb 1 at latest system time (sees retroactive correction)
              q-feb-now (xt/q node
                         "SELECT _id, summary, attributed_person
                          FROM knowledge_notes FOR VALID_TIME AS OF TIMESTAMP '2026-02-01T00:00:00Z'
                          WHERE _id = 'note-arch-1'")
              ;; Query C: Valid time Feb 1 as of system time T1 (sees original belief before correction!)
              q-feb-at-t1 (xt/q node
                           [(str "SELECT _id, summary, attributed_person
                                  FROM knowledge_notes
                                  FOR SYSTEM_TIME AS OF TIMESTAMP '" sys-t1 "'
                                  FOR VALID_TIME AS OF TIMESTAMP '2026-02-01T00:00:00Z'
                                  WHERE _id = 'note-arch-1'")])
              ;; Query D: Full valid-time history of note-arch-1
              q-history (xt/q node
                         "SELECT _id, summary, _valid_from, _valid_to
                          FROM knowledge_notes FOR ALL VALID_TIME
                          WHERE _id = 'note-arch-1'
                          ORDER BY _valid_from ASC")]

          (assert! (= "Use Modular Monolith + Grain" (:summary (first q-now)))
                   (str "Current belief mismatch: " q-now))
          (assert! (= "Use Modular Monolith (initial draft)" (:summary (first q-feb-now)))
                   (str "Retroactive Feb belief mismatch: " q-feb-now))
          (assert! (= "Use microservices" (:summary (first q-feb-at-t1)))
                   (str "As-of-T1 audit mismatch: " q-feb-at-t1))
          (assert! (= 2 (count q-history))
                   (str "Expected 2 valid-time intervals, got: " q-history))
          (println "2. Bi-temporal UR-06 PASS:")
          (println "   - Now:            " (:summary (first q-now)))
          (println "   - Feb 1 (latest): " (:summary (first q-feb-now)))
          (println "   - Feb 1 (as of T1):" (:summary (first q-feb-at-t1)))
          (println "   - Valid intervals:" (count q-history))

          ;; --- Test 2: Attribution (UR-07) & Catch-Me-Up delta ---
          (let [q-attr (xt/q node
                        "SELECT _id, summary, attributed_person, attributed_url
                         FROM knowledge_notes
                         WHERE attributed_person = 'Simon Brown'")
                q-delta (xt/q node
                         [(str "SELECT _id, summary, _system_from
                                FROM knowledge_notes FOR ALL VALID_TIME
                                WHERE _system_from > TIMESTAMP '" sys-t1 "'")])]
            (assert! (= "https://c4model.com" (:attributed-url (first q-attr)))
                     (str "Attribution URL mismatch: " q-attr))
            (assert! (>= (count q-delta) 2)
                     (str "Catch-Me-Up delta expected >=2 changes since T1: " q-delta))
            (println "3. Attribution UR-07 & Catch-Me-Up PASS:"
                     (count q-attr) "attributed match," (count q-delta) "delta rows since T1")))

        ;; --- Test 3: EventStore port contract parity (ADR-008) ---
        (let [store (->XtdbEventStore node (atom 0))
              rejected? (try
                          (append-event! store {:type :ConversationStarted :owner_id "alice"} {})
                          false
                          (catch clojure.lang.ExceptionInfo _ true))]
          (assert! rejected? "Invalid event must be rejected")
          (assert! (empty? (read-events store "alice" {})) "Alice must have 0 events after rejection")
          (append-event! store
                         {:type :ConversationStarted :conversation_id "c1" :owner_id "alice" :title "XTDB"}
                         {:aggregate-type "conversation" :aggregate-id "c1"})
          (append-event! store
                         {:type :ModalityTransformed :conversation_id "c1" :owner_id "alice"
                          :modality "diagram" :source_ref "canvas-1"}
                         {:aggregate-type "canvas" :aggregate-id "canvas-1"})
          (append-event! store
                         {:type :ConversationStarted :conversation_id "cb" :owner_id "bob" :title "Bob"}
                         {:aggregate-type "conversation" :aggregate-id "cb"})
          (assert! (= [:ConversationStarted :ModalityTransformed]
                      (mapv :type (read-events store "alice" {})))
                   "Alice events mismatch")
          (assert! (= 1 (count (read-events store "bob" {}))) "Bob isolation mismatch")
          (assert! (= ["canvas-1"]
                      (mapv :aggregate_id (read-events store "alice" {:aggregate-id "canvas-1"})))
                   "Aggregate filter mismatch")
          (assert! (= {:replayed 3} (rebuild-projections! store)) "Replay count mismatch")
          (println "4. EventStore Port Contract (ADR-008) PASS: 3 events, strict owner isolation & Malli gate"))

        ;; --- Latency benchmark (50 bi-temporal queries) ---
        (let [times (vec (for [_ (range 50)]
                           (let [qt0 (System/nanoTime)]
                             (xt/q node
                              "SELECT _id, summary FROM knowledge_notes
                               FOR VALID_TIME AS OF TIMESTAMP '2026-02-01T00:00:00Z'
                               WHERE _id = 'note-arch-1'")
                             (ms-since qt0))))
              sorted (sort times)
              p50 (nth sorted 25)
              p95 (nth sorted 47)]
          (println (format "5. Bi-temporal query latency (50 runs): p50=%.2f ms, p95=%.2f ms" p50 p95)))

        (.close node))

      ;; --- Test 4: Disk footprint & cold restart persistence ---
      (let [disk-kb (/ (dir-size-bytes tmp-dir) 1024.0)
            rt0 (System/nanoTime)
            node2 (start-local-node base-path)
            restart-ms (ms-since rt0)]
        (try
          ;; XTDB v2 replays local log asynchronously after start-node; wait for catch-up
          (let [ct0 (System/nanoTime)]
            (loop [tries 0]
              (let [evts (xt/q node2 "SELECT _id FROM domain_events")]
                (if (or (= 3 (count evts)) (>= tries 100))
                  (let [catchup-ms (ms-since ct0)
                        q-after (xt/q node2 "SELECT _id, summary FROM knowledge_notes WHERE _id = 'note-arch-1'")]
                    (assert! (= "Use Modular Monolith + Grain" (:summary (first q-after)))
                             (str "Post-restart state mismatch: " q-after))
                    (assert! (= 3 (count evts)) (str "Post-restart events mismatch: " evts))
                    (println (format "6. Cold restart PASS: boot=%.1f ms, log-catchup=%.1f ms | Disk: %.1f KB | %s | State 100%% intact"
                                     restart-ms catchup-ms disk-kb (mem-summary))))
                  (do (Thread/sleep 10)
                      (recur (inc tries)))))))
          (finally
            (.close node2))))
      (println "=== SPIKE T11: ALL CHECKS PASSED ===")
      (finally
        (delete-tree! tmp-dir)
        (shutdown-agents)))))
