(ns kipina.service.tasks
  (:require [kipina.acp :as acp]
            [kipina.store :as store]
            [kipina.service.conversation :as conv]
            ["@earendil-works/pi-durable" :refer [Harness defineTask defineEntry createRegistry defineExtension]]
            ["@earendil-works/pi-durable/storage/sqlite/node" :refer [openNodeSqliteStorage]]
            ["@earendil-works/chord/context" :refer [BACKGROUND_CONTEXT]]
            ["@earendil-works/pi-ai" :refer [createModels]]))

(def DISALLOWED_WORKSPACES #{"ineligible" "forbidden" "blocked" "invalid" "unknown" "restricted"})

(def AuditEntry (defineEntry "kipina.durable.audit.v1"))

(defn eligible-workspace? [ws]
  (let [trimmed (.trim (str (or ws "")))]
    (and (not= trimmed "")
         (not (.includes trimmed ".."))
         (not (contains? DISALLOWED_WORKSPACES (.toLowerCase trimmed)))
         (.test (js/RegExp. "^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$") trimmed))))

(defn safe-artifact-name? [name]
  (let [s (str (or name ""))]
    (and (not= (.trim s) "")
         (not (.includes s "/"))
         (not (.includes s "\\"))
         (not (.includes s ".."))
         (not (.includes s "\u0000"))
         (.test (js/RegExp. "^[a-zA-Z0-9._-]{1,128}$") s))))

(defn abortable-sleep [ms signal]
  (if (or (nil? ms) (<= ms 0))
    (js/Promise.resolve true)
    (js/Promise.
     (fn [resolve _reject]
       (if (and signal (.-aborted signal))
         (resolve false)
         (let [timer-ref (atom nil)
               on-abort (fn []
                          (when @timer-ref (js/clearTimeout @timer-ref))
                          (resolve false))]
           (when signal
             (.addEventListener signal "abort" on-abort #js {:once true}))
           (reset! timer-ref
                   (js/setTimeout
                    (fn []
                      (when signal
                        (.removeEventListener signal "abort" on-abort))
                      (resolve true))
                    ms))))))))

(defn sync-phase-to-store! [store owner-id task-id phase extra]
  (let [ex (or extra #js {})
        ts (store/now-iso)]
    ((.-withTx store)
     (fn [tx-db]
       (let [cur (.get (.prepare tx-db "SELECT status FROM tasks WHERE id = ? AND owner_id = ?") task-id owner-id)]
         (when (and cur (not= (.-status cur) "canceled") (not= (.-status cur) "completed"))
           (let [next-status (if (= phase "completed") "completed" "running")
                 phase-val (if (= phase "completed") "artifact" phase)]
             (.run (.prepare tx-db "UPDATE tasks SET status = ?, phase = ?, restarts = MAX(COALESCE(restarts, 0), COALESCE(?, 0)), result_json = COALESCE(?, result_json), updated_at = ? WHERE id = ? AND owner_id = ?")
                   next-status phase-val
                   (if (nil? (.-restarts ex)) 0 (.-restarts ex))
                   (if (.-result ex) (js/JSON.stringify (.-result ex)) nil)
                   ts task-id owner-id)
             (when (.-progressSummary ex)
               (let [seq-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_progress WHERE task_id = ?") task-id)
                     seq (inc (.-m seq-row))
                     pid (store/new-id "prog")]
                 (.run (.prepare tx-db "INSERT INTO task_progress (id, task_id, owner_id, seq, summary, percent, narrated, created_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)")
                       pid task-id owner-id seq (.-progressSummary ex) (.-percent ex) ts)
                 ((.-appendEvent store) owner-id "tasks" task-id "TaskProgressRecorded"
                                        #js {:progressId pid :seq seq :summary (.-progressSummary ex) :percent (.-percent ex) :status next-status})))
             (when (= phase "completed")
               (let [art-name "execution-report.json"
                     art-id (store/new-id "art")
                     art-content (js/JSON.stringify (or (.-result ex) #js {:taskId task-id :status "completed"}) nil 2)]
                 (.run (.prepare tx-db "INSERT OR REPLACE INTO task_artifacts (id, task_id, owner_id, name, content_type, content, created_at) VALUES (?, ?, ?, ?, 'application/json', ?, ?)")
                       art-id task-id owner-id art-name art-content ts)
                 ((.-appendEvent store) owner-id "tasks" task-id "TaskArtifactStored"
                                        #js {:artifactId art-id :name art-name :contentType "application/json" :content art-content})
                 ((.-appendEvent store) owner-id "tasks" task-id "TaskCompleted"
                                        #js {:phase "artifact" :result (.-result ex)}))))))))))

(defn make-kipina-task [store]
  (defineTask
   #js {:name "kipina.task.v1"
        :version 1
        :initial (fn [input]
                   #js {:phase "plan"
                        :taskId (.-taskId input)
                        :ownerId (.-ownerId input)
                        :workspace (.-workspace input)
                        :instruction (.-instruction input)
                        :stepDelayMs (or (.-stepDelayMs input) 0)
                        :completedPhases #js []})
        :phases
        #js {"plan"
             (^:async fn [task runtime context]
               (let [cp (.-checkpoint (.-state task))
                     tid (.-taskId cp)
                     oid (.-ownerId cp)
                     restarts (or (.-restarts task) 0)]
                 (js-await
                  (.commit runtime
                           (^:async fn [tx current]
                             (let [ccp (.-checkpoint (.-state current))
                                   ts (store/now-iso)
                                   audit-data #js {:phase "plan"
                                                   :taskId (.-taskId ccp)
                                                   :ownerId (.-ownerId ccp)
                                                   :workspace (.-workspace ccp)
                                                   :instruction (.-instruction ccp)
                                                   :status "completed"
                                                   :restarts (or (.-restarts current) 0)
                                                   :at ts}]
                               (js-await (.appendEntry tx AuditEntry (.-conversationId current) #js {:data audit-data}))
                               #js {:status "running"
                                    :checkpoint #js {:phase "execute"
                                                     :taskId (.-taskId ccp)
                                                     :ownerId (.-ownerId ccp)
                                                     :workspace (.-workspace ccp)
                                                     :instruction (.-instruction ccp)
                                                     :stepDelayMs (or (.-stepDelayMs ccp) 0)
                                                     :planSummary (str "Planned bounded work for workspace " (.-workspace ccp))
                                                     :completedPhases #js ["plan"]}}))
                           context))
                 (sync-phase-to-store! store oid tid "execute"
                                       #js {:restarts restarts
                                            :progressSummary "Plan phase committed"
                                            :percent 33})))

             "execute"
             (^:async fn [task runtime context]
               (let [cp (.-checkpoint (.-state task))
                     tid (.-taskId cp)
                     oid (.-ownerId cp)
                     restarts (or (.-restarts task) 0)
                     env-delay (js/Number (or (.-KIPINA_TASK_PHASE_DELAY_MS js/process.env) 0))
                     delay-ms (max (or (.-stepDelayMs cp) 0) (if (js/Number.isFinite env-delay) env-delay 0))
                     proceed? (if (> delay-ms 0)
                                (js-await (abortable-sleep delay-ms (.-signal runtime)))
                                (not (and (.-signal runtime) (.-aborted (.-signal runtime)))))]
                 (when proceed?
                   (let [acp-cmd (acp/configured-cmd)
                         acp-res (when acp-cmd
                                   (js-await (acp/run-acp-prompt acp-cmd (js/process.cwd) (.-instruction cp) 15000)))
                         exec-summary (if (and acp-res (:ok acp-res))
                                        (:summary acp-res)
                                        (str "Executed: " (.-instruction cp)))]
                     (when (and acp-res (:traces acp-res) (> (.-length (:traces acp-res)) 0))
                       ((.-withTx store)
                        (fn [tx-db]
                          (let [ts (store/now-iso)
                                seq-atom (atom (.-m (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_traces WHERE task_id = ? AND owner_id = ?") tid oid)))]
                            (doseq [tr (:traces acp-res)]
                              (let [next-seq (swap! seq-atom inc)]
                                (.run (.prepare tx-db "INSERT INTO task_traces (id, task_id, owner_id, seq, action, summary, url, screenshot_ref, created_at) VALUES (?, ?, ?, ?, ?, ?, NULL, NULL, ?)")
                                      (store/new-id "trace") tid oid next-seq "acp" tr ts)))))))
                     (js-await
                      (.commit runtime
                               (^:async fn [tx current]
                                 (let [ccp (.-checkpoint (.-state current))
                                       ts (store/now-iso)
                                       audit-data #js {:phase "execute"
                                                       :taskId (.-taskId ccp)
                                                       :ownerId (.-ownerId ccp)
                                                       :workspace (.-workspace ccp)
                                                       :instruction (.-instruction ccp)
                                                       :status "completed"
                                                       :acpAgent (when (and acp-res (:ok acp-res)) (:agent acp-res))
                                                       :restarts (or (.-restarts current) 0)
                                                       :at ts}]
                                   (js-await (.appendEntry tx AuditEntry (.-conversationId current) #js {:data audit-data}))
                                   #js {:status "running"
                                        :checkpoint #js {:phase "artifact"
                                                         :taskId (.-taskId ccp)
                                                         :ownerId (.-ownerId ccp)
                                                         :workspace (.-workspace ccp)
                                                         :instruction (.-instruction ccp)
                                                         :stepDelayMs (or (.-stepDelayMs ccp) 0)
                                                         :planSummary (.-planSummary ccp)
                                                         :executionSummary exec-summary
                                                         :completedPhases #js ["plan" "execute"]}}))
                               context))
                     (sync-phase-to-store! store oid tid "artifact"
                                           #js {:restarts restarts
                                                :progressSummary (if (and acp-res (:ok acp-res))
                                                                   (str "ACP execute committed (" (:agent acp-res) "): " exec-summary)
                                                                   "Execute phase committed")
                                                :percent 67})))))

             "artifact"
             (^:async fn [task runtime context]
               (let [cp (.-checkpoint (.-state task))
                     tid (.-taskId cp)
                     oid (.-ownerId cp)
                     restarts (or (.-restarts task) 0)
                     result-obj #js {:taskId tid
                                     :workspace (.-workspace cp)
                                     :instruction (.-instruction cp)
                                     :phases #js ["plan" "execute" "artifact"]
                                     :restarts restarts
                                     :executionSummary (or (.-executionSummary cp) "")
                                     :summary (str "Completed durable task " tid " for workspace " (.-workspace cp))}]
                 (js-await
                  (.commit runtime
                           (^:async fn [tx current]
                             (let [ccp (.-checkpoint (.-state current))
                                   ts (store/now-iso)
                                   audit-data #js {:phase "artifact"
                                                   :taskId (.-taskId ccp)
                                                   :ownerId (.-ownerId ccp)
                                                   :workspace (.-workspace ccp)
                                                   :instruction (.-instruction ccp)
                                                   :status "completed"
                                                   :restarts (or (.-restarts current) 0)
                                                   :at ts}]
                               (js-await (.appendEntry tx AuditEntry (.-conversationId current) #js {:data audit-data}))
                               #js {:status "terminal"
                                    :outcome #js {:status "completed"
                                                  :result result-obj}}))
                           context))
                 (sync-phase-to-store! store oid tid "completed"
                                       #js {:restarts restarts
                                            :result result-obj
                                            :progressSummary "Artifact phase committed"
                                            :percent 100})))}

        :abort
        (^:async fn [task runtime context]
          (let [cp (.-checkpoint (.-state task))]
            (js-await
             (.commit runtime
                      (^:async fn [tx current]
                        (let [ccp (.-checkpoint (.-state current))]
                          (js-await (.appendEntry tx AuditEntry (.-conversationId current)
                                                  #js {:data #js {:phase "abort"
                                                                  :taskId (.-taskId ccp)
                                                                  :status "aborted"
                                                                  :at (store/now-iso)}}))
                          #js {:status "terminal"
                               :outcome #js {:status "aborted" :reason "canceled"}}))
                      context))))}))

(defn ^:async open-durable-runtime [store]
  (let [db-path (.-dbPath store)
        registry (createRegistry)
        task-def (make-kipina-task store)
        _ (.install registry (defineExtension #js {:name "kipina-durable"
                                                   :tasks #js [task-def]}))
        models (createModels)
        storage (js-await (openNodeSqliteStorage db-path #js {:prefix "pi_durable_"}))
        harness (js-await (.open Harness storage
                                 #js {:models models
                                      :registry registry
                                      :onReport (fn [report]
                                                  (when (not= (.-kind report) "task_interrupted")
                                                    (js/console.warn "[kipina/pi-durable]" (.-kind report) (.-error report))))}
                                 BACKGROUND_CONTEXT))]
    (.observeCommits harness
                     #js {:advance (fn [pub _ctx]
                                     (doseq [ch (or (.-changes pub) #js [])]
                                       (when (= (.-type ch) "task")
                                         (let [rec (.-value ch)
                                               inp (.-input rec)
                                               st (.-state rec)]
                                           (when (and (= (.-kind rec) "kipina.task.v1")
                                                      inp (.-taskId inp) (.-ownerId inp)
                                                      (= (.-status st) "terminal")
                                                      (= (.-status (.-outcome st)) "completed"))
                                             (sync-phase-to-store! store (.-ownerId inp) (.-taskId inp) "completed"
                                                                   #js {:restarts (or (.-restarts rec) 0)
                                                                        :result (.-result (.-outcome st))
                                                                        :progressSummary "Artifact phase committed"
                                                                        :percent 100}))))))
                          :end (fn [_end] nil)})
    (let [inspection (js-await (.inspect harness BACKGROUND_CONTEXT))
          live-tasks (or (.-tasks inspection) #js [])
          should-resume? (.some live-tasks
                                (fn [ti]
                                  (let [rec (.-record ti)
                                        st (.-state rec)
                                        cp (.-checkpoint st)]
                                    (and (not (.-abortRequested rec))
                                         (or (> (or (.-restarts rec) 0) 0)
                                             (and cp (not= (.-phase cp) "plan")))))))]
      (when should-resume?
        (doseq [ti live-tasks]
          (let [rec (.-record ti)
                inp (.-input rec)]
            (when (and inp (.-taskId inp) (.-ownerId inp))
              (.run (.prepare (.-db store) "UPDATE tasks SET status = 'running', restarts = ? WHERE id = ? AND owner_id = ? AND status NOT IN ('completed', 'canceled')")
                    (or (.-restarts rec) 0) (.-taskId inp) (.-ownerId inp)))))
        (.resume harness)))
    {:storage storage
     :harness harness
     :registry registry
     :models models
     :taskDef task-def
     :dbPath db-path
     :close (^:async fn []
              (try (js-await (.close harness BACKGROUND_CONTEXT)) (catch :default _e nil)))}))

(defn row->task [db owner-id r]
  (let [route (.get (.prepare db "SELECT conversation_id FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id (.-id r))
        progress (.all (.prepare db "SELECT id, seq, summary, percent, narrated, created_at FROM task_progress WHERE task_id = ? AND owner_id = ? ORDER BY seq ASC") (.-id r) owner-id)
        traces (.all (.prepare db "SELECT id, seq, action, summary, url, screenshot_ref, created_at FROM task_traces WHERE task_id = ? AND owner_id = ? ORDER BY seq ASC") (.-id r) owner-id)
        artifacts (.all (.prepare db "SELECT id, name, content_type, created_at FROM task_artifacts WHERE task_id = ? AND owner_id = ? ORDER BY created_at ASC") (.-id r) owner-id)]
    {:taskId (.-id r)
     :id (.-id r)
     :ownerId (.-owner_id r)
     :requestId (.-request_id r)
     :workspace (.-workspace r)
     :instruction (.-instruction r)
     :status (.-status r)
     :piConvId (.-pi_conv_id r)
     :piTaskId (.-pi_task_id r)
     :phase (.-phase r)
     :restarts (.-restarts r)
     :result (when (.-result_json r) (store/parse-json-safe (.-result_json r) nil))
     :routedConversationId (when route (.-conversation_id route))
     :progress (.map progress (fn [p] {:progressId (.-id p) :seq (.-seq p) :summary (.-summary p) :percent (.-percent p) :narrated (= (.-narrated p) 1) :createdAt (.-created_at p)}))
     :traces (.map traces (fn [t] {:traceId (.-id t) :seq (.-seq t) :action (.-action t) :summary (.-summary t) :url (.-url t) :screenshotRef (.-screenshot_ref t) :createdAt (.-created_at t)}))
     :artifacts (.map artifacts (fn [a] {:artifactId (.-id a) :name (.-name a) :contentType (.-content_type a) :createdAt (.-created_at a)}))
     :createdAt (.-created_at r)
     :updatedAt (.-updated_at r)}))

(defn list-tasks [store owner-id]
  (let [db (.-db store)
        rows (.all (.prepare db "SELECT * FROM tasks WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC") owner-id)]
    (.map rows (fn [r] (row->task db owner-id r)))))

(defn get-task [store owner-id task-id]
  (let [tid (.trim (str (or task-id "")))
        db (.-db store)
        row (when (not= tid "")
              (.get (.prepare db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (when row (row->task db owner-id row))))

(defn get-active-route [store owner-id]
  (.get (.prepare (.-db store) "SELECT task_id, conversation_id, updated_at FROM task_routes WHERE owner_id = ?") owner-id))

(defn admit-task [store owner-id request-id workspace instruction]
  (let [rid (.trim (str (or request-id "")))
        ws (.trim (str (or workspace "")))
        instr (.trim (str (or instruction "")))]
    (cond
      (= rid "")
      {:ok false
       :status 400
       :error "EmptyRequestId"
       :message "Provide a nonempty request ID for task admission."}

      (not (eligible-workspace? ws))
      {:ok false
       :status 400
       :error "IneligibleWorkspace"
       :message (str "Workspace " ws " is not eligible for task admission.")}

      (= instr "")
      {:ok false
       :status 400
       :error "EmptyInstruction"
       :message "Provide a nonempty instruction for task admission."}

      :else
      ((.-withTx store)
       (fn [tx-db]
         (let [existing (.get (.prepare tx-db "SELECT * FROM tasks WHERE owner_id = ? AND request_id = ?") owner-id rid)]
           (if existing
             (if (and (= (.-workspace existing) ws) (= (.-instruction existing) instr))
               (do
                 ((.-appendEvent store) owner-id "tasks" (.-id existing) "TaskReused"
                                        #js {:taskId (.-id existing) :requestId rid})
                 {:ok true
                  :status 200
                  :reused true
                  :taskId (.-id existing)
                  :requestId rid
                  :workspace ws
                  :instruction instr
                  :task (row->task tx-db owner-id existing)
                  :message (str "Accepted task " (.-id existing) " for workspace " ws ".")})
               (do
                 ((.-appendEvent store) owner-id "tasks" (.-id existing) "TaskConflictRefused"
                                        #js {:requestId rid :workspace ws :instruction instr})
                 {:ok false
                  :status 409
                  :error "ConflictingRequestId"
                  :message (str "Request ID " rid " was already used with different input. Submit a fresh request ID for new work.")}))
             (let [task-id (store/new-id "task")
                   ts (store/now-iso)]
               (.run (.prepare tx-db "INSERT INTO tasks (id, owner_id, request_id, workspace, instruction, status, phase, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'accepted', 'plan', ?, ?)")
                     task-id owner-id rid ws instr ts ts)
               ((.-appendEvent store) owner-id "tasks" task-id "TaskAdmitted"
                                      #js {:taskId task-id :requestId rid :workspace ws :instruction instr :status "accepted" :phase "plan"})
               (let [created (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") task-id owner-id)]
                 {:ok true
                  :status 201
                  :reused false
                  :taskId task-id
                  :requestId rid
                  :workspace ws
                  :instruction instr
                  :task (row->task tx-db owner-id created)
                  :message (str "Accepted task " task-id " for workspace " ws ".")})))))))))

(defn ^:async read-task-audit [store durable owner-id task-id]
  (let [task (get-task store owner-id task-id)]
    (if-not task
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " task-id " was not found for this owner.")}
      (let [pi-conv-id (:piConvId task)
            pi-task-id (:piTaskId task)]
        (if (nil? pi-conv-id)
          {:ok true
           :status 200
           :readOnly true
           :taskId task-id
           :piConvId nil
           :piTaskId nil
           :taskStatus (:status task)
           :checkpoint nil
           :restarts 0
           :phases []
           :entries []
           :message "Read-only durable audit replay."}
          (let [db-path (.-dbPath store)
                use-readonly-open? (and db-path (not= db-path ":memory:"))
                ro-harness-ref (atom nil)]
            (try
              (let [h (if use-readonly-open?
                        (let [ro-storage (js-await (openNodeSqliteStorage db-path #js {:prefix "pi_durable_"}))
                              ro-h (js-await (.open Harness ro-storage
                                                    #js {:models (.-models durable)
                                                         :registry (.-registry durable)
                                                         :readOnly true}
                                                    BACKGROUND_CONTEXT))]
                          (reset! ro-harness-ref ro-h)
                          ro-h)
                        (.-harness durable))
                    conv (js-await (.conversation h pi-conv-id BACKGROUND_CONTEXT))
                    entries-page (when conv
                                   (js-await (.entries conv #js {:order "ascending"} 200 js/undefined BACKGROUND_CONTEXT)))
                    raw-items (or (and entries-page (.-items entries-page)) #js [])
                    audit-entries (-> raw-items
                                      (.filter (fn [e] (.is AuditEntry e)))
                                      (.map (fn [e] #js {:entryId (.-id e)
                                                         :kind (.-kind e)
                                                         :byTaskId (.-byTaskId e)
                                                         :data (.-data e)})))
                    phases (.map audit-entries (fn [e] (.-phase (.-data e))))
                    pi-task (when pi-task-id (js-await (.getTask h pi-task-id BACKGROUND_CONTEXT)))]
                {:ok true
                 :status 200
                 :readOnly true
                 :taskId task-id
                 :piConvId pi-conv-id
                 :piTaskId pi-task-id
                 :taskStatus (:status task)
                 :durableStatus (when pi-task (.-status (.-state pi-task)))
                 :checkpoint (when pi-task (.-checkpoint (.-state pi-task)))
                 :restarts (js/Math.max (or (:restarts task) 0) (or (and pi-task (.-restarts pi-task)) 0))
                 :phases phases
                 :entries audit-entries
                 :message "Read-only durable audit replay."})
              (finally
                (when @ro-harness-ref
                  (try (js-await (.close @ro-harness-ref BACKGROUND_CONTEXT)) (catch :default _e nil)))))))))))

(defn ^:async run-task [store durable owner-id task-id opts]
  (let [tid (.trim (str (or task-id "")))
        options (or opts #js {})
        task (get-task store owner-id tid)]
    (cond
      (not task)
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}

      (= (:status task) "canceled")
      {:ok false :status 409 :error "TaskAlreadyTerminal" :message (str "Task " tid " is canceled and cannot be run.")}

      (= (:status task) "completed")
      (let [audit (js-await (read-task-audit store durable owner-id tid))]
        {:ok true :status 200 :task task :audit audit :alreadyCompleted true :message (str "Task " tid " already completed.")})

      :else
      (let [harness (.-harness durable)
            task-def (.-taskDef durable)
            step-delay (or (.-stepDelayMs options) (.-phaseDelayMs options) (.-delayMs options) 0)
            pi-conv-id (or (:piConvId task)
                           (let [c (js-await (.createConversation harness #js {:ownership #js {:kind "ownerless"}} BACKGROUND_CONTEXT))]
                             (.-id c)))
            pi-task-id (or (:piTaskId task)
                           (js-await
                            (.commit harness
                                     (^:async fn [tx]
                                       (js-await (.createTask tx task-def
                                                              #js {:taskId tid
                                                                   :ownerId owner-id
                                                                   :workspace (:workspace task)
                                                                   :instruction (:instruction task)
                                                                   :stepDelayMs step-delay}
                                                              #js {:ownership #js {:kind "conversation"}
                                                                   :conversationId pi-conv-id})))
                                     BACKGROUND_CONTEXT)))]
        (.run (.prepare (.-db store) "UPDATE tasks SET pi_conv_id = ?, pi_task_id = ?, status = 'running', updated_at = ? WHERE id = ? AND owner_id = ?")
              pi-conv-id pi-task-id (store/now-iso) tid owner-id)
        (.resume harness)
        (when-not (= (.-async options) true)
          (let [settled (js-await (.waitForTask harness pi-task-id BACKGROUND_CONTEXT))]
            (when (and settled (.-state settled) (= (.-status (.-state settled)) "terminal")
                       (= (.-status (.-outcome (.-state settled))) "completed"))
              (sync-phase-to-store! store owner-id tid "completed"
                                    #js {:restarts (or (.-restarts settled) 0)
                                         :result (.-result (.-outcome (.-state settled)))
                                         :progressSummary "Artifact phase committed"
                                         :percent 100}))))
        (let [updated (get-task store owner-id tid)
              audit (js-await (read-task-audit store durable owner-id tid))]
          {:ok true
           :status (if (= (.-async options) true) 202 200)
           :taskId tid
           :piConvId pi-conv-id
           :piTaskId pi-task-id
           :task updated
           :audit audit
           :message (if (= (.-async options) true)
                      (str "Started durable task " tid ".")
                      (str "Completed durable task " tid "."))})))))

(defn attach-route [store owner-id task-id conversation-id]
  (let [tid (.trim (str (or task-id "")))
        cid-raw (.trim (str (or conversation-id "")))
        task (get-task store owner-id tid)]
    (if-not task
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}
      (let [target-cid (if (not= cid-raw "")
                         cid-raw
                         (let [latest (.get (.prepare (.-db store) "SELECT id FROM conversations WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC LIMIT 1") owner-id)]
                           (when latest (.-id latest))))]
        (if (or (nil? target-cid) (not (conv/get-conversation store owner-id target-cid)))
          {:ok false :status 404 :error "UnknownConversation" :message (str "Conversation " (or target-cid "") " was not found for this owner.")}
          ((.-withTx store)
           (fn [tx-db]
             (let [ts (store/now-iso)
                   prev (.get (.prepare tx-db "SELECT task_id, conversation_id FROM task_routes WHERE owner_id = ?") owner-id)]
               (when (and prev (not= (.-task_id prev) tid))
                 ((.-appendEvent store) owner-id "tasks" (.-task_id prev) "TaskRoutingDetached"
                                        #js {:taskId (.-task_id prev) :conversationId (.-conversation_id prev) :replacedBy tid}))
               (.run (.prepare tx-db "INSERT OR REPLACE INTO task_routes (owner_id, task_id, conversation_id, updated_at) VALUES (?, ?, ?, ?)")
                     owner-id tid target-cid ts)
               ((.-appendEvent store) owner-id "tasks" tid "TaskRoutingAttached"
                                      #js {:taskId tid :conversationId target-cid})
               {:ok true
                :status 200
                :taskId tid
                :conversationId target-cid
                :previousTaskId (when prev (.-task_id prev))
                :message (str "Routed task " tid " to conversation " target-cid ".")}))))))))

(defn detach-route [store owner-id task-id]
  (let [tid (.trim (str (or task-id "")))
        task (get-task store owner-id tid)]
    (if-not task
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}
      ((.-withTx store)
       (fn [tx-db]
         (let [existing (.get (.prepare tx-db "SELECT task_id, conversation_id FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id tid)]
           (when existing
             (.run (.prepare tx-db "DELETE FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id tid)
             ((.-appendEvent store) owner-id "tasks" tid "TaskRoutingDetached"
                                    #js {:taskId tid :conversationId (.-conversation_id existing)}))
           {:ok true
            :status 200
            :taskId tid
            :detached (boolean existing)
            :message (str "Detached route for task " tid ".")}))))))

(defn record-progress [store owner-id task-id summary percent status]
  (let [tid (.trim (str (or task-id "")))
        sum (.trim (str (or summary "")))
        task (get-task store owner-id tid)]
    (cond
      (not task)
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}

      (or (= (:status task) "completed") (= (:status task) "canceled"))
      {:ok false :status 409 :error "TaskAlreadyTerminal" :message (str "Task " tid " is already " (:status task) ".")}

      (= sum "")
      {:ok false :status 400 :error "EmptyProgress" :message "Provide a nonempty progress summary."}

      :else
      (let [next-status (if (= (.trim (str (or status ""))) "completed") "completed" "running")
            pid (store/new-id "prog")
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (let [seq-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_progress WHERE task_id = ?") tid)
                 seq (inc (.-m seq-row))]
             (.run (.prepare tx-db "INSERT INTO task_progress (id, task_id, owner_id, seq, summary, percent, narrated, created_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)")
                   pid tid owner-id seq sum percent ts)
             (.run (.prepare tx-db "UPDATE tasks SET status = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                   next-status ts tid owner-id)
             ((.-appendEvent store) owner-id "tasks" tid "TaskProgressRecorded"
                                    #js {:progressId pid :seq seq :summary sum :percent percent :status next-status})
             (when (= next-status "completed")
               ((.-appendEvent store) owner-id "tasks" tid "TaskCompleted"
                                      #js {:phase "manual" :result #js {:summary sum}})))))
        {:ok true :status 201 :taskId tid :progressId pid :task (get-task store owner-id tid) :message (str "Recorded progress for task " tid ".")}))))

(defn record-trace [store owner-id task-id action summary url screenshot-ref]
  (let [tid (.trim (str (or task-id "")))
        act (let [a (.trim (str (or action "")))] (if (= a "") "browser.step" a))
        sum (.trim (str (or summary "")))
        task (get-task store owner-id tid)]
    (cond
      (not task)
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}

      (= sum "")
      {:ok false :status 400 :error "EmptyTrace" :message "Provide a nonempty trace summary."}

      :else
      (let [tr-id (store/new-id "trace")
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (let [seq-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_traces WHERE task_id = ?") tid)
                 seq (inc (.-m seq-row))]
             (.run (.prepare tx-db "INSERT INTO task_traces (id, task_id, owner_id, seq, action, summary, url, screenshot_ref, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                   tr-id tid owner-id seq act sum url screenshot-ref ts)
             ((.-appendEvent store) owner-id "tasks" tid "AgentActionTraceRecorded"
                                    #js {:traceId tr-id :seq seq :action act :summary sum :url url :screenshotRef screenshot-ref}))))
        {:ok true :status 201 :taskId tid :traceId tr-id :task (get-task store owner-id tid) :message (str "Recorded action trace for task " tid ".")}))))

(defn store-artifact [store owner-id task-id name content content-type]
  (let [tid (.trim (str (or task-id "")))
        nm (str (or name ""))
        cnt (str (or content ""))
        ctype (let [ct (.trim (str (or content-type "")))] (if (= ct "") "text/plain; charset=utf-8" ct))
        task (get-task store owner-id tid)]
    (cond
      (not task)
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}

      (not (safe-artifact-name? nm))
      {:ok false :status 400 :error "InvalidArtifactName" :message "Artifact name must be a safe filename without path traversal."}

      :else
      (let [art-id (store/new-id "art")
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT OR REPLACE INTO task_artifacts (id, task_id, owner_id, name, content_type, content, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                 art-id tid owner-id nm ctype cnt ts)
           ((.-appendEvent store) owner-id "tasks" tid "TaskArtifactStored"
                                  #js {:artifactId art-id :name nm :contentType ctype :content cnt})))
        {:ok true :status 201 :taskId tid :artifactId art-id :name nm :contentType ctype :message (str "Stored artifact " nm " for task " tid ".")}))))

(defn get-artifact [store owner-id task-id name]
  (let [tid (.trim (str (or task-id "")))
        nm (str (or name ""))]
    (if-not (safe-artifact-name? nm)
      {:ok false :status 400 :error "InvalidArtifactName" :message "Artifact name must be a safe filename without path traversal."}
      (let [task (get-task store owner-id tid)]
        (if-not task
          {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}
          (let [row (.get (.prepare (.-db store) "SELECT * FROM task_artifacts WHERE task_id = ? AND owner_id = ? AND name = ?") tid owner-id nm)]
            (if-not row
              {:ok false :status 404 :error "UnknownArtifact" :message (str "Artifact " nm " was not found for task " tid ".")}
              {:ok true
               :status 200
               :taskId tid
               :name (.-name row)
               :contentType (.-content_type row)
               :content (.-content row)
               :createdAt (.-created_at row)})))))))

(defn ^:async cancel-task [store durable owner-id task-id]
  (let [tid (.trim (str (or task-id "")))
        task (get-task store owner-id tid)]
    (cond
      (not task)
      {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}

      (or (= (:status task) "completed") (= (:status task) "canceled"))
      {:ok false :status 409 :error "TaskAlreadyTerminal" :message (str "Task " tid " is already " (:status task) " and cannot be canceled.")}

      :else
      (do
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "UPDATE tasks SET status = 'canceled', updated_at = ? WHERE id = ? AND owner_id = ?")
                 (store/now-iso) tid owner-id)
           (.run (.prepare tx-db "DELETE FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id tid)
           ((.-appendEvent store) owner-id "tasks" tid "TaskCanceled"
                                  #js {:taskId tid :reason "owner-canceled"})))
        (when (and durable (:piTaskId task))
          (try
            (js-await (.abortTask (.-harness durable) (:piTaskId task) BACKGROUND_CONTEXT))
            (catch :default _e nil)))
        {:ok true
         :status 200
         :taskId tid
         :statusName "canceled"
         :task (get-task store owner-id tid)
         :message (str "Canceled task " tid ".")}))))
