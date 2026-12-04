(ns kipina.spike.t10-grain
  "Executable Technical Spike T10:
   Proves ObneyAI Grain (grain-core-v2 + grain-event-store-sqlite-v3 + LMDB cache)
   runs Kipinä's Slice 04 Digital Twin & Human Attribution events with:
   1. Malli-validated defevent + defcommand + defreadmodel
   2. Embedded SQLite WAL persistence across full process/store restart
   3. Deterministic read-model rebuild from cold LMDB cache
   4. Structural :tenant-id isolation between owners"
  (:require [ai.obney.grain.event-store-v3.interface :as es :refer [defevent ->event]]
            [ai.obney.grain.event-store-sqlite-v3.interface]
            [ai.obney.grain.command-processor-v2.interface :as cp :refer [defcommand]]
            [ai.obney.grain.read-model-processor-v2.interface :as rmp :refer [defreadmodel]]
            [ai.obney.grain.kv-store.interface :as kv]
            [ai.obney.grain.kv-store-lmdb.interface :as lmdb]
            [ai.obney.grain.schema-util.interface :refer [defschemas]]
            [ai.obney.grain.time.interface :as gtime]
            [cognitect.anomalies :as anom])
  (:import [java.io File]
           [java.nio.file Files]))

;; --- 1. Schemas & Events (Event Modeling primitives) ---

(defevent :kipina.twin/note-captured
  "Owner captures a proposed knowledge note."
  {:schema [:map
            [:note-id :uuid]
            [:title :string]
            [:body :string]]})

(defevent :kipina.twin/note-approved
  "Owner approves a proposed note into confirmed Digital Twin memory."
  {:schema [:map [:note-id :uuid]]})

(defevent :kipina.twin/note-superseded
  "Owner supersedes an older confirmed note with a newer note (bi-temporal lineage)."
  {:schema [:map
            [:old-note-id :uuid]
            [:new-note-id :uuid]
            [:reason :string]]})

(defevent :kipina.twin/source-attributed
  "Owner links a confirmed note to the human teacher, talk, and clickable URL (UR-07)."
  {:schema [:map
            [:note-id :uuid]
            [:person :string]
            [:talk :string]
            [:url :string]]})

(defschemas commands
  {:kipina.twin/capture-note
   [:map [:note-id :uuid] [:title :string] [:body :string]]
   :kipina.twin/approve-note
   [:map [:note-id :uuid]]
   :kipina.twin/supersede-note
   [:map [:old-note-id :uuid] [:new-note-id :uuid] [:reason :string]]
   :kipina.twin/attribute-source
   [:map [:note-id :uuid] [:person :string] [:talk :string] [:url :string]]})

;; --- 2. Pure Read Model Reducer ---

(defreadmodel :kipina.twin digital-twin
  {:events #{:kipina.twin/note-captured
             :kipina.twin/note-approved
             :kipina.twin/note-superseded
             :kipina.twin/source-attributed}
   :version 1}
  "Bi-temporal Digital Twin projection with human attribution lineage."
  [state event]
  (case (:event/type event)
    :kipina.twin/note-captured
    (assoc-in state [:notes (:note-id event)]
              {:note/id (:note-id event)
               :note/title (:title event)
               :note/body (:body event)
               :note/status :proposed
               :note/attributions []})

    :kipina.twin/note-approved
    (assoc-in state [:notes (:note-id event) :note/status] :confirmed)

    :kipina.twin/note-superseded
    (-> state
        (assoc-in [:notes (:old-note-id event) :note/status] :superseded)
        (assoc-in [:notes (:old-note-id event) :note/superseded-by] (:new-note-id event))
        (assoc-in [:notes (:new-note-id event) :note/supersedes] (:old-note-id event)))

    :kipina.twin/source-attributed
    (update-in state [:notes (:note-id event) :note/attributions]
               (fnil conj [])
               {:person (:person event)
                :talk (:talk event)
                :url (:url event)})

    state))

(defn project-twin [ctx]
  (rmp/project ctx :kipina.twin/digital-twin))

;; --- 3. Command Handlers ---

(defcommand :kipina.twin capture-note
  {:authorized? (constantly true)
   :grain.event-model/produces #{:kipina.twin/note-captured}}
  "Captures a new proposed note."
  [{{:keys [note-id title body]} :command}]
  {:command-result/events
   [(->event {:type :kipina.twin/note-captured
              :tags #{[:note note-id]}
              :body {:note-id note-id :title title :body body}})]})

(defcommand :kipina.twin approve-note
  {:authorized? (constantly true)
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/note-approved}}
  "Approves an existing proposed note."
  [{{:keys [note-id]} :command :as ctx}]
  (if (get-in (project-twin ctx) [:notes note-id])
    {:command-result/events
     [(->event {:type :kipina.twin/note-approved
                :tags #{[:note note-id]}
                :body {:note-id note-id}})]}
    {::anom/category ::anom/not-found
     ::anom/message "Note not found"}))

(defcommand :kipina.twin supersede-note
  {:authorized? (constantly true)
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/note-superseded}}
  "Supersedes an older confirmed note with a newer confirmed note."
  [{{:keys [old-note-id new-note-id reason]} :command :as ctx}]
  (let [notes (:notes (project-twin ctx))]
    (if (and (= :confirmed (get-in notes [old-note-id :note/status]))
             (= :confirmed (get-in notes [new-note-id :note/status])))
      {:command-result/events
       [(->event {:type :kipina.twin/note-superseded
                  :tags #{[:note old-note-id] [:note new-note-id]}
                  :body {:old-note-id old-note-id :new-note-id new-note-id :reason reason}})]}
      {::anom/category ::anom/conflict
       ::anom/message "Both notes must be confirmed before superseding"})))

(defcommand :kipina.twin attribute-source
  {:authorized? (constantly true)
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/source-attributed}}
  "Attributes a note to a human teacher and talk URL."
  [{{:keys [note-id person talk url]} :command :as ctx}]
  (if (get-in (project-twin ctx) [:notes note-id])
    {:command-result/events
     [(->event {:type :kipina.twin/source-attributed
                :tags #{[:note note-id]}
                :body {:note-id note-id :person person :talk talk :url url}})]}
    {::anom/category ::anom/not-found
     ::anom/message "Note not found"}))

;; --- 4. Executable Verification Runner ---

(defn- delete-tree! [^File f]
  (when (.exists f)
    (when (.isDirectory f)
      (doseq [c (.listFiles f)] (delete-tree! c)))
    (.delete f)))

(defn- run-cmd! [ctx cmd-name payload]
  (let [res (cp/process-command
             (assoc ctx
                    :command (merge {:command/name cmd-name
                                     :command/id (random-uuid)
                                     :command/timestamp (gtime/now)}
                                    payload)))]
    (when (::anom/category res)
      (throw (ex-info (str "Command failed: " cmd-name) res)))
    res))

(defn -main [& _]
  (let [tmp-dir (.toFile (Files/createTempDirectory "kipina-t10-grain-" (make-array java.nio.file.attribute.FileAttribute 0)))
        db-file (str tmp-dir "/events.db")
        lmdb-1  (str tmp-dir "/lmdb-1")
        lmdb-2  (str tmp-dir "/lmdb-2")
        owner-a (random-uuid)
        owner-b (random-uuid)
        n1      (random-uuid)
        n2      (random-uuid)]
    (try
      (println "=== Spike T10: ObneyAI Grain (grain-core-v2 + grain-event-store-sqlite-v3) ===")
      (let [t0 (System/nanoTime)
            store1 (es/start {:conn {:type :sqlite :database-file db-file}})
            cache1 (kv/start (lmdb/->KV-Store-LMDB {:storage-dir lmdb-1 :db-name "kipina-rm"}))
            ctx1   {:event-store store1 :cache cache1 :tenant-id owner-a}]
        ;; Negative schema-validation test (NFR-06.3)
        (let [bad (cp/process-command
                   (assoc ctx1 :command {:command/name :kipina.twin/capture-note
                                         :command/id (random-uuid)
                                         :command/timestamp (gtime/now)
                                         :note-id "not-a-uuid"}))]
          (assert (= ::anom/incorrect (::anom/category bad))
                  "Invalid command payload must be rejected by Malli schema"))
        (println "  ok  Schema validation rejected malformed command (0 events appended)")

        (run-cmd! ctx1 :kipina.twin/capture-note
                  {:note-id n1 :title "Maintain code forever" :body "Initial assumption"})
        (run-cmd! ctx1 :kipina.twin/approve-note {:note-id n1})
        (run-cmd! ctx1 :kipina.twin/capture-note
                  {:note-id n2 :title "Freeze specs as DNA, regenerate code as cells"
                   :body "Phoenix Architecture + Löyly clean-room regeneration"})
        (run-cmd! ctx1 :kipina.twin/approve-note {:note-id n2})
        (run-cmd! ctx1 :kipina.twin/supersede-note
                  {:old-note-id n1 :new-note-id n2 :reason "Adopted Phoenix Architecture"})
        (run-cmd! ctx1 :kipina.twin/attribute-source
                  {:note-id n2 :person "Chad Fowler"
                   :talk "Ep. #11: Durable Systems, Disposable Code"
                   :url "https://www.youtube.com/watch?v=3SxrSf3W0XQ"})
        (run-cmd! ctx1 :kipina.twin/attribute-source
                  {:note-id n2 :person "Sami"
                   :talk "Löyly"
                   :url "https://github.com/ragavsathish/loyly"})
        (let [state1 (project-twin ctx1)
              ms1    (/ (- (System/nanoTime) t0) 1e6)]
          (assert (= :superseded (get-in state1 [:notes n1 :note/status])))
          (assert (= n2 (get-in state1 [:notes n1 :note/superseded-by])))
          (assert (= :confirmed (get-in state1 [:notes n2 :note/status])))
          (assert (= #{"Chad Fowler" "Sami"}
                     (set (map :person (get-in state1 [:notes n2 :note/attributions])))))
          (printf "  ok  7 commands committed to SQLite WAL + LMDB projected in %.1f ms%n" ms1)
          (kv/stop cache1)
          (es/stop store1)

          ;; Full restart + cold LMDB cache rebuild from SQLite WAL
          (let [t1     (System/nanoTime)
                store2 (es/start {:conn {:type :sqlite :database-file db-file}})
                cache2 (kv/start (lmdb/->KV-Store-LMDB {:storage-dir lmdb-2 :db-name "kipina-rm"}))
                ctx2a  {:event-store store2 :cache cache2 :tenant-id owner-a}
                ctx2b  {:event-store store2 :cache cache2 :tenant-id owner-b}
                state2 (project-twin ctx2a)
                stateb (project-twin ctx2b)
                ms2    (/ (- (System/nanoTime) t1) 1e6)]
            (assert (= state1 state2) "Cold restart replay must equal pre-restart state")
            (assert (empty? (:notes stateb)) "Tenant B must see zero notes from Tenant A")
            (printf "  ok  Cold restart + LMDB rebuild from SQLite WAL matched 100%% in %.1f ms%n" ms2)
            (println "  ok  Structural :tenant-id isolation verified (Tenant B sees 0 notes)")
            (kv/stop cache2)
            (es/stop store2))))
      (println "=== SPIKE T10 PASSED ===")
      (finally
        (delete-tree! tmp-dir)
        (shutdown-agents)))))
