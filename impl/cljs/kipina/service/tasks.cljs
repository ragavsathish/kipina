(ns kipina.service.tasks
  "Bounded Context #4: Durable Task Delegation.
   Backs durable task lifecycle with @earendil-works/pi-durable 1.5.1
   (defineTask, defineEntry, Harness, openNodeSqliteStorage with prefix 'pi_durable_')
   and delegates execution to ACP stdio agents via kipina.acp when KIPINA_ACP_CMD is set."
  (:require ["@earendil-works/chord/context" :refer [BACKGROUND_CONTEXT]]
            ["@earendil-works/pi-ai" :refer [createModels]]
            ["@earendil-works/pi-durable" :refer [Harness createRegistry defineExtension defineTask defineEntry]]
            ["@earendil-works/pi-durable/storage/sqlite/node" :refer [openNodeSqliteStorage]]
            [kipina.acp :as acp]
            [kipina.store :as store]
            [kipina.service.conversation :as conv]))

(def AUDIT_ENTRY_KIND "kipina.durable.audit.v1")
(def AuditEntry (defineEntry AUDIT_ENTRY_KIND))

(def DEFAULT_ELIGIBLE_WORKSPACES #{"main" "kipina" "default" "workspace" "loyly"})

(defn eligible-workspace? [ws]
  (let [clean (.trim (str (or ws "")))
        env-raw (.trim (str (or (.-KIPINA_ELIGIBLE_WORKSPACES js/process.env) "")))]
    (if (= clean "")
      false
      (if (not= env-raw "")
        (let [allowed (set (.filter (.map (.split env-raw ",") (fn [x] (.trim x))) (fn [x] (not= x ""))))]
          (contains? allowed clean))
        (contains? DEFAULT_ELIGIBLE_WORKSPACES clean)))))

(defn safe-artifact-name? [name]
  (let [s (.trim (str (or name "")))]
    (and (not= s "")
         (not (.includes s ".."))
         (not (.includes s "/"))
         (not (.includes s "\\")))))

(defn row->progress [r]
  {:progressId (.-id r)
   :taskId (.-task_id r)
   :seq (.-seq r)
   :summary (.-summary r)
   :percent (.-percent r)
   :narrated (= (.-narrated r) 1)
   :createdAt (.-created_at r)})

(defn row->trace [r]
  {:traceId (.-id r)
   :taskId (.-task_id r)
   :seq (.-seq r)
   :action (.-action r)
   :summary (.-summary r)
   :url (.-url r)
   :screenshotRef (.-screenshot_ref r)
   :createdAt (.-created_at r)})

(defn row->artifact-meta [r]
  {:artifactId (.-id r)
   :taskId (.-task_id r)
   :name (.-name r)
   :contentType (.-content_type r)
   :createdAt (.-created_at r)})

(defn hydrate-task [db owner-id r]
  (let [tid (.-id r)
        prog-rows (.all (.prepare db "SELECT * FROM task_progress WHERE task_id = ? AND owner_id = ? ORDER BY seq ASC") tid owner-id)
        trace-rows (.all (.prepare db "SELECT * FROM task_traces WHERE task_id = ? AND owner_id = ? ORDER BY seq ASC") tid owner-id)
        art-rows (.all (.prepare db "SELECT id, task_id, owner_id, name, content_type, created_at FROM task_artifacts WHERE task_id = ? AND owner_id = ? ORDER BY created_at ASC") tid owner-id)
        route-row (.get (.prepare db "SELECT conversation_id FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id tid)]
    {:taskId tid
     :id tid
     :ownerId (.-owner_id r)
     :requestId (.-request_id r)
     :workspace (.-workspace r)
     :instruction (.-instruction r)
     :status (.-status r)
     :phase (.-phase r)
     :piConvId (.-pi_conv_id r)
     :piTaskId (.-pi_task_id r)
     :restarts (or (.-restarts r) 0)
     :result (when (.-result_json r) (store/parse-json-safe (.-result_json r) nil))
     :progress (.map prog-rows row->progress)
     :traces (.map trace-rows row->trace)
     :artifacts (.map art-rows row->artifact-meta)
     :routedConversationId (when route-row (.-conversation_id route-row))
     :createdAt (.-created_at r)
     :updatedAt (.-updated_at r)}))

(defn list-tasks [store owner-id]
  (let [db (.-db store)
        rows (.all (.prepare db "SELECT * FROM tasks WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC") owner-id)]
    (.map rows (fn [r] (hydrate-task db owner-id r)))))

(defn get-task [store owner-id task-id]
  (let [db (.-db store)
        tid (.trim (str (or task-id "")))
        row (when (not= tid "")
              (.get (.prepare db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (when row
      (hydrate-task db owner-id row))))

(defn get-active-route [store owner-id]
  (.get (.prepare (.-db store) "SELECT * FROM task_routes WHERE owner_id = ?") owner-id))

(defn admit-task [store owner-id request-id workspace instruction]
  (let [clean-req (.trim (str (or request-id "")))
        clean-ws (.trim (str (or workspace "")))
        clean-instr (.trim (str (or instruction "")))]
    (cond
      (not (eligible-workspace? clean-ws))
      {:ok false
       :status 400
       :error "IneligibleWorkspace"
       :message (str "Workspace " clean-ws " is not eligible for task admission.")}

      (or (= clean-req "") (= clean-instr ""))
      {:ok false
       :status 400
       :error "InvalidTaskInput"
       :message "Provide a nonempty requestId and instruction."}

      :else
      ((.-withTx store)
       (fn [tx-db]
         (let [resolve-existing (fn [existing]
                                  (if (and (= (.-workspace existing) clean-ws)
                                           (= (.-instruction existing) clean-instr))
                                    (do
                                      ((.-appendEvent store) owner-id "task" (.-id existing) "TaskReused"
                                                             #js {:taskId (.-id existing) :requestId clean-req})
                                      {:ok true
                                       :status 200
                                       :taskId (.-id existing)
                                       :reused true
                                       :task (hydrate-task tx-db owner-id existing)
                                       :message (str "Accepted task " (.-id existing) " for workspace " clean-ws ".")})
                                    (let [msg (str "Request ID " clean-req " was already used with different input. Submit a fresh request ID for new work.")]
                                      ((.-appendEvent store) owner-id "task" (.-id existing) "TaskConflictRefused"
                                                             #js {:requestId clean-req :workspace clean-ws :instruction clean-instr :message msg})
                                      {:ok false
                                       :status 409
                                       :error "ConflictingRequestId"
                                       :message msg})))
               existing (.get (.prepare tx-db "SELECT * FROM tasks WHERE owner_id = ? AND request_id = ?") owner-id clean-req)]
           (if existing
             (resolve-existing existing)
             (let [task-id (store/new-id "task")
                   ts (store/now-iso)]
               (try
                 (.run (.prepare tx-db "INSERT INTO tasks (id, owner_id, request_id, workspace, instruction, status, pi_conv_id, pi_task_id, phase, restarts, result_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'accepted', NULL, NULL, NULL, 0, NULL, ?, ?)")
                       task-id owner-id clean-req clean-ws clean-instr ts ts)
                 ((.-appendEvent store) owner-id "task" task-id "TaskAdmitted"
                                        #js {:taskId task-id
                                             :requestId clean-req
                                             :workspace clean-ws
                                             :instruction clean-instr
                                             :status "accepted"
                                             :piConvId nil
                                             :piTaskId nil
                                             :phase nil})
                 (let [created (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") task-id owner-id)]
                   {:ok true
                    :status 201
                    :taskId task-id
                    :reused false
                    :task (hydrate-task tx-db owner-id created)
                    :message (str "Accepted task " task-id " for workspace " clean-ws ".")})
                 (catch :default err
                   (let [raced (.get (.prepare tx-db "SELECT * FROM tasks WHERE owner_id = ? AND request_id = ?") owner-id clean-req)]
                     (if raced
                       (resolve-existing raced)
                       (throw err)))))))))))))

(defn attach-route [store owner-id task-id conversation-id]
  (let [tid (.trim (str (or task-id "")))
        cid (.trim (str (or conversation-id "")))
        task-row (when (not= tid "")
                   (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not task-row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (or (= cid "") (not (conv/get-conversation store owner-id cid)))
      {:ok false
       :status 404
       :error "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}

      :else
      ((.-withTx store)
       (fn [tx-db]
         (let [ts (store/now-iso)
               prior (.get (.prepare tx-db "SELECT * FROM task_routes WHERE owner_id = ?") owner-id)
               prev-tid (when prior (.-task_id prior))]
           (when (and prev-tid (not= prev-tid tid))
             ((.-appendEvent store) owner-id "task" prev-tid "TaskRoutingDetached"
                                    #js {:taskId prev-tid :replacedByTaskId tid}))
           (.run (.prepare tx-db "INSERT OR REPLACE INTO task_routes (owner_id, task_id, conversation_id, updated_at) VALUES (?, ?, ?, ?)")
                 owner-id tid cid ts)
           ((.-appendEvent store) owner-id "task" tid "TaskRoutingAttached"
                                  #js {:taskId tid :conversationId cid :previousTaskId prev-tid})
           {:ok true
            :status 200
            :taskId tid
            :conversationId cid
            :previousTaskId prev-tid
            :message (str "Attached task " tid " to conversation " cid ".")}))))))

(defn detach-route [store owner-id task-id]
  (let [tid (.trim (str (or task-id "")))
        task-row (when (not= tid "")
                   (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (if-not task-row
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}
      ((.-withTx store)
       (fn [tx-db]
         (let [existing (.get (.prepare tx-db "SELECT * FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id tid)]
           (when existing
             (.run (.prepare tx-db "DELETE FROM task_routes WHERE owner_id = ? AND task_id = ?") owner-id tid)
             ((.-appendEvent store) owner-id "task" tid "TaskRoutingDetached"
                                    #js {:taskId tid}))
           {:ok true
            :status 200
            :taskId tid
            :detached (boolean existing)
            :message (str "Detached route from task " tid ".")}))))))

(defn record-progress [store owner-id task-id summary percent status]
  (let [tid (.trim (str (or task-id "")))
        clean-sum (.trim (str (or summary "")))
        raw-status (.trim (.toLowerCase (str (or status ""))))
        next-status (if (= raw-status "") "running" raw-status)
        pct (when (not (nil? percent))
              (let [n (js/Number percent)]
                (when (js/Number.isFinite n)
                  (js/Math.max 0 (js/Math.min 100 (js/Math.round n))))))
        task-row (when (not= tid "")
                   (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not task-row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (= clean-sum "")
      {:ok false
       :status 400
       :error "EmptyProgress"
       :message "Provide a nonempty progress summary."}

      (or (= (.-status task-row) "completed") (= (.-status task-row) "canceled"))
      {:ok false
       :status 409
       :error "TaskAlreadyTerminal"
       :message (str "Task " tid " is already " (.-status task-row) ".")}

      :else
      ((.-withTx store)
       (fn [tx-db]
         (let [ts (store/now-iso)
               max-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_progress WHERE task_id = ? AND owner_id = ?") tid owner-id)
               next-seq (inc (.-m max-row))
               prog-id (store/new-id "prog")]
           (.run (.prepare tx-db "INSERT INTO task_progress (id, task_id, owner_id, seq, summary, percent, narrated, created_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)")
                 prog-id tid owner-id next-seq clean-sum pct ts)
           (.run (.prepare tx-db "UPDATE tasks SET status = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 next-status ts tid owner-id)
           ((.-appendEvent store) owner-id "task" tid "TaskProgressRecorded"
                                  #js {:progressId prog-id
                                       :seq next-seq
                                       :summary clean-sum
                                       :percent pct
                                       :status next-status})
           (when (= next-status "completed")
             ((.-appendEvent store) owner-id "task" tid "TaskCompleted"
                                    #js {:phase (or (.-phase task-row) "artifact")}))
           (let [updated (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id)]
             {:ok true
              :status 201
              :taskId tid
              :progressId prog-id
              :progress {:progressId prog-id :taskId tid :seq next-seq :summary clean-sum :percent pct :narrated false :createdAt ts}
              :task (hydrate-task tx-db owner-id updated)
              :message (str "Recorded progress on task " tid ".")})))))))

(defn record-trace [store owner-id task-id action summary url screenshot-ref]
  (let [tid (.trim (str (or task-id "")))
        clean-act (let [a (.trim (str (or action "")))]
                    (if (= a "") "browser.step" a))
        clean-sum (.trim (str (or summary "")))
        clean-url (when (and url (not= (.trim (str url)) "")) (.trim (str url)))
        clean-shot (when (and screenshot-ref (not= (.trim (str screenshot-ref)) "")) (.trim (str screenshot-ref)))
        task-row (when (not= tid "")
                   (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not task-row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (= clean-sum "")
      {:ok false
       :status 400
       :error "EmptyTrace"
       :message "Provide a nonempty trace summary."}

      :else
      ((.-withTx store)
       (fn [tx-db]
         (let [ts (store/now-iso)
               max-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_traces WHERE task_id = ? AND owner_id = ?") tid owner-id)
               next-seq (inc (.-m max-row))
               trace-id (store/new-id "trace")]
           (.run (.prepare tx-db "INSERT INTO task_traces (id, task_id, owner_id, seq, action, summary, url, screenshot_ref, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                 trace-id tid owner-id next-seq clean-act clean-sum clean-url clean-shot ts)
           ((.-appendEvent store) owner-id "task" tid "AgentActionTraceRecorded"
                                  #js {:traceId trace-id
                                       :seq next-seq
                                       :action clean-act
                                       :summary clean-sum
                                       :url clean-url
                                       :screenshotRef clean-shot})
           {:ok true
            :status 201
            :taskId tid
            :traceId trace-id
            :trace {:traceId trace-id :taskId tid :seq next-seq :action clean-act :summary clean-sum :url clean-url :screenshotRef clean-shot :createdAt ts}
            :message (str "Recorded trace on task " tid ".")}))))))

(defn- record-trace-dedup! [store owner-id task-id action summary]
  (let [existing (.get (.prepare (.-db store) "SELECT id FROM task_traces WHERE task_id = ? AND owner_id = ? AND action = ? AND summary = ?")
                       task-id owner-id action summary)]
    (when-not existing
      (record-trace store owner-id task-id action summary nil nil))))

(defn store-artifact [store owner-id task-id name content content-type]
  (let [tid (.trim (str (or task-id "")))
        clean-name (.trim (str (or name "")))
        clean-ct (let [c (.trim (str (or content-type "")))]
                   (if (= c "") "text/plain; charset=utf-8" c))
        clean-content (str (or content ""))
        task-row (when (not= tid "")
                   (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not task-row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (not (safe-artifact-name? clean-name))
      {:ok false
       :status 400
       :error "InvalidArtifactName"
       :message "Artifact name must be a safe filename without path traversal."}

      :else
      ((.-withTx store)
       (fn [tx-db]
         (let [ts (store/now-iso)
               existing (.get (.prepare tx-db "SELECT id FROM task_artifacts WHERE task_id = ? AND owner_id = ? AND name = ?") tid owner-id clean-name)
               art-id (if existing (.-id existing) (store/new-id "art"))]
           (.run (.prepare tx-db "INSERT OR REPLACE INTO task_artifacts (id, task_id, owner_id, name, content_type, content, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
                 art-id tid owner-id clean-name clean-ct clean-content ts)
           ((.-appendEvent store) owner-id "task" tid "TaskArtifactStored"
                                  #js {:artifactId art-id
                                       :name clean-name
                                       :contentType clean-ct
                                       :content clean-content})
           {:ok true
            :status 201
            :taskId tid
            :artifactId art-id
            :name clean-name
            :contentType clean-ct
            :message (str "Stored artifact " clean-name " for task " tid ".")}))))))

(defn get-artifact [store owner-id task-id name]
  (let [tid (.trim (str (or task-id "")))
        clean-name (.trim (str (or name "")))
        task-row (when (not= tid "")
                   (.get (.prepare (.-db store) "SELECT id FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not task-row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (not (safe-artifact-name? clean-name))
      {:ok false
       :status 400
       :error "InvalidArtifactName"
       :message "Artifact name must be a safe filename without path traversal."}

      :else
      (let [art (.get (.prepare (.-db store) "SELECT * FROM task_artifacts WHERE task_id = ? AND owner_id = ? AND name = ?") tid owner-id clean-name)]
        (if-not art
          {:ok false
           :status 404
           :error "UnknownArtifact"
           :message (str "Artifact " clean-name " was not found for task " tid ".")}
          {:ok true
           :status 200
           :artifactId (.-id art)
           :taskId tid
           :name (.-name art)
           :contentType (.-content_type art)
           :content (.-content art)})))))

(defn- sleep-abortable [ms signal]
  (if (or (nil? ms) (<= ms 0))
    (js/Promise.resolve nil)
    (js/Promise.
     (fn [resolve reject]
       (if (and signal (.-aborted signal))
         (reject (js/Error. "Task aborted"))
         (let [timer-id (atom nil)
               on-abort (fn []
                          (when @timer-id (js/clearTimeout @timer-id))
                          (reject (js/Error. "Task aborted")))]
           (when signal
             (.addEventListener signal "abort" on-abort #js {:once true}))
           (reset! timer-id
                   (js/setTimeout
                    (fn []
                      (when signal
                        (.removeEventListener signal "abort" on-abort))
                      (resolve nil))
                    ms))))))))

(defn- sync-task-projection! [store owner-id task-id phase status restarts result-obj]
  ((.-withTx store)
   (fn [tx-db]
     (let [ts (store/now-iso)
           cur (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") task-id owner-id)]
       (when cur
         (let [next-restarts (js/Math.max (or (.-restarts cur) 0) (or restarts 0))
               res-json (if result-obj (js/JSON.stringify result-obj) (.-result_json cur))]
           (.run (.prepare tx-db "UPDATE tasks SET status = ?, phase = ?, restarts = ?, result_json = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 status phase next-restarts res-json ts task-id owner-id)))))))

(defn- record-phase-progress! [store owner-id task-id phase summary percent next-phase next-restarts]
  ((.-withTx store)
   (fn [tx-db]
     (let [ts (store/now-iso)
           cur (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") task-id owner-id)]
       (when (and cur (not= (.-status cur) "completed") (not= (.-status cur) "canceled"))
         (let [max-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_progress WHERE task_id = ? AND owner_id = ?") task-id owner-id)
               next-seq (inc (.-m max-row))
               prog-id (store/new-id "prog")
               msg (str phase ": " summary)
               best-restarts (js/Math.max (or (.-restarts cur) 0) (or next-restarts 0))]
           (.run (.prepare tx-db "INSERT INTO task_progress (id, task_id, owner_id, seq, summary, percent, narrated, created_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?)")
                 prog-id task-id owner-id next-seq msg percent ts)
           (.run (.prepare tx-db "UPDATE tasks SET status = 'running', phase = ?, restarts = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 next-phase best-restarts ts task-id owner-id)
           ((.-appendEvent store) owner-id "task" task-id "TaskProgressRecorded"
                                  #js {:progressId prog-id
                                       :seq next-seq
                                       :summary msg
                                       :percent percent
                                       :status "running"})))))))

(defn- finalize-task-projection! [store owner-id task-id report-obj restarts]
  ((.-withTx store)
   (fn [tx-db]
     (let [ts (store/now-iso)
           cur (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") task-id owner-id)]
       (when (and cur (not= (.-status cur) "canceled"))
         (let [max-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM task_progress WHERE task_id = ? AND owner_id = ?") task-id owner-id)
               next-seq (inc (.-m max-row))
               prog-id (store/new-id "prog")
               best-restarts (js/Math.max (or (.-restarts cur) 0) (or restarts 0))]
           (.run (.prepare tx-db "INSERT INTO task_progress (id, task_id, owner_id, seq, summary, percent, narrated, created_at) VALUES (?, ?, ?, ?, 'artifact: execution-report.json', 100, 0, ?)")
                 prog-id task-id owner-id next-seq ts)
           (.run (.prepare tx-db "UPDATE tasks SET status = 'completed', phase = 'artifact', restarts = ?, result_json = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                 best-restarts (js/JSON.stringify report-obj) ts task-id owner-id)
           ((.-appendEvent store) owner-id "task" task-id "TaskProgressRecorded"
                                  #js {:progressId prog-id
                                       :seq next-seq
                                       :summary "artifact: execution-report.json"
                                       :percent 100
                                       :status "completed"})
           ((.-appendEvent store) owner-id "task" task-id "TaskCompleted"
                                  #js {:phase "artifact" :result report-obj})))))))

(defn- define-kipina-task [store]
  (defineTask
   #js {:name "kipina.durable.task"
        :version 1
        :initial (fn [input]
                   #js {:phase "plan"
                        :taskId (.-taskId input)
                        :ownerId (.-ownerId input)
                        :priorRestarts 0})
        :phases
        #js {:plan
             (^:async fn [task runtime ctx]
               (let [inp (.-input task)
                     cp (.-checkpoint (.-state task))
                     tid (.-taskId inp)
                     oid (.-ownerId inp)
                     ws (.-workspace inp)
                     instr (.-instruction inp)
                     cur-restarts (+ (or (.-priorRestarts cp) 0) (or (.-restarts task) 0))
                     plan-summary (str "Planned bounded work for workspace '" ws "': " instr)]
                 (js-await
                  (.commit runtime
                           (^:async fn [tx current]
                             (let [r (+ (or (.-priorRestarts cp) 0) (or (.-restarts current) 0))
                                   audit-data #js {:kind AUDIT_ENTRY_KIND
                                                   :phase "plan"
                                                   :taskId tid
                                                   :ownerId oid
                                                   :workspace ws
                                                   :instruction instr
                                                   :summary plan-summary
                                                   :restarts r
                                                   :ts (store/now-iso)}]
                               (js-await (.appendEntry tx AuditEntry (.-conversationId runtime) #js {:data audit-data}))
                               #js {:status "running"
                                    :checkpoint #js {:phase "execute"
                                                     :taskId tid
                                                     :ownerId oid
                                                     :planSummary plan-summary
                                                     :priorRestarts r}}))
                           ctx))
                 (record-phase-progress! store oid tid "plan" plan-summary 33 "execute" cur-restarts)))

             :execute
             (^:async fn [task runtime ctx]
               (let [inp (.-input task)
                     cp (.-checkpoint (.-state task))
                     tid (.-taskId inp)
                     oid (.-ownerId inp)
                     ws (.-workspace inp)
                     instr (.-instruction inp)
                     task-restarts (or (.-restarts task) 0)
                     cur-restarts (+ (or (.-priorRestarts cp) 0) task-restarts)
                     env-delay-raw (.-KIPINA_TASK_PHASE_DELAY_MS js/process.env)
                     has-env-delay? (and (not (nil? env-delay-raw)) (not= (.trim (str env-delay-raw)) ""))
                     env-delay (if has-env-delay? (js/Number env-delay-raw) 0)
                     delay-ms (if (> task-restarts 0)
                                (if (js/Number.isFinite env-delay) env-delay 0)
                                (js/Math.max (if (js/Number.isFinite env-delay) env-delay 0)
                                             (or (.-stepDelayMs inp) 0)))]
                 (sync-task-projection! store oid tid "execute" "running" cur-restarts nil)
                 (when (> delay-ms 0)
                   (js-await (sleep-abortable delay-ms (.-signal runtime))))
                 (when (.-aborted (.-signal runtime))
                   (throw (js/Error. "Task aborted")))
                 (let [acp-res (when (acp/acp-configured?)
                                 (js-await
                                  (acp/run-acp-task
                                   #js {:instruction instr
                                        :workspace ws
                                        :taskId tid
                                        :signal (.-signal runtime)
                                        :onTrace (fn [tr]
                                                   (record-trace-dedup! store oid tid (.-action tr) (.-summary tr)))})))
                       acp-agent (when acp-res (.-agentName acp-res))
                       exec-summary (if acp-res
                                      (.-executionSummary acp-res)
                                      (str "[offline] Executed task " tid " in workspace '" ws "': " instr))]
                   (js-await
                    (.commit runtime
                             (^:async fn [tx current]
                               (let [r (+ (or (.-priorRestarts cp) 0) (or (.-restarts current) 0))
                                     audit-data #js {:kind AUDIT_ENTRY_KIND
                                                     :phase "execute"
                                                     :taskId tid
                                                     :ownerId oid
                                                     :workspace ws
                                                     :executionSummary exec-summary
                                                     :restarts r
                                                     :ts (store/now-iso)}
                                     next-cp #js {:phase "artifact"
                                                  :taskId tid
                                                  :ownerId oid
                                                  :planSummary (.-planSummary cp)
                                                  :executionSummary exec-summary
                                                  :priorRestarts r}]
                                 (when acp-agent
                                   (aset audit-data "acpAgent" acp-agent)
                                   (aset next-cp "acpAgent" acp-agent))
                                 (js-await (.appendEntry tx AuditEntry (.-conversationId runtime) #js {:data audit-data}))
                                 #js {:status "running"
                                      :checkpoint next-cp}))
                             ctx))
                   (record-phase-progress! store oid tid "execute" exec-summary 70 "artifact" cur-restarts))))

             :artifact
             (^:async fn [task runtime ctx]
               (let [inp (.-input task)
                     cp (.-checkpoint (.-state task))
                     tid (.-taskId inp)
                     oid (.-ownerId inp)
                     ws (.-workspace inp)
                     instr (.-instruction inp)
                     cur-restarts (+ (or (.-priorRestarts cp) 0) (or (.-restarts task) 0))
                     completed-at (store/now-iso)
                     report-obj #js {:taskId tid
                                     :ownerId oid
                                     :requestId (.-requestId inp)
                                     :workspace ws
                                     :instruction instr
                                     :status "completed"
                                     :phases #js ["plan" "execute" "artifact"]
                                     :planSummary (.-planSummary cp)
                                     :executionSummary (.-executionSummary cp)
                                     :acpAgent (or (.-acpAgent cp) nil)
                                     :restarts cur-restarts
                                     :completedAt completed-at}]
                 (store-artifact store oid tid "execution-report.json"
                                 (js/JSON.stringify report-obj nil 2)
                                 "application/json; charset=utf-8")
                 (js-await
                  (.commit runtime
                           (^:async fn [tx current]
                             (let [r (+ (or (.-priorRestarts cp) 0) (or (.-restarts current) 0))
                                   audit-data #js {:kind AUDIT_ENTRY_KIND
                                                   :phase "artifact"
                                                   :taskId tid
                                                   :ownerId oid
                                                   :workspace ws
                                                   :artifact "execution-report.json"
                                                   :restarts r
                                                   :ts (store/now-iso)}]
                               (when (.-acpAgent cp)
                                 (aset audit-data "acpAgent" (.-acpAgent cp)))
                               (js-await (.appendEntry tx AuditEntry (.-conversationId runtime) #js {:data audit-data}))
                               #js {:status "terminal"
                                    :outcome #js {:status "completed"
                                                  :result report-obj}}))
                           ctx))
                 (finalize-task-projection! store oid tid report-obj cur-restarts)))}
        :abort
        (^:async fn [_task runtime ctx]
          (js-await
           (.commit runtime
                    (^:async fn [_tx _current]
                      #js {:status "terminal"
                           :outcome #js {:status "aborted"
                                         :reason "owner-canceled"}})
                    ctx)))}))

(defn ^:async open-durable-runtime [store]
  (let [db-path (or (.-dbPath store) ":memory:")
        storage (js-await (openNodeSqliteStorage db-path #js {:prefix "pi_durable_"}))
        models (createModels)
        registry (createRegistry)
        task-def (define-kipina-task store)
        ext (defineExtension #js {:name "kipina.durable.tasks" :tasks #js [task-def]})
        _ (.install registry ext)
        harness (js-await (Harness.open storage
                                        #js {:models models
                                             :registry registry
                                             :onReport (fn [rep]
                                                         (when (and rep (not= (.-kind rep) "task_interrupted"))
                                                           (js/console.warn "[kipina/durable]" (.-kind rep) (or (.-error rep) ""))))}
                                        BACKGROUND_CONTEXT))
        ro-harness (when (not= db-path ":memory:")
                     (let [ro-storage (js-await (openNodeSqliteStorage db-path #js {:prefix "pi_durable_"}))]
                       (js-await (Harness.open ro-storage
                                               #js {:models models
                                                    :registry registry
                                                    :readOnly true}
                                               BACKGROUND_CONTEXT))))
        in-flight (js/Map.)]
    ;; Reconcile any surviving SQLite task projections before resuming scheduler
    (let [active-rows (.all (.prepare (.-db store) "SELECT * FROM tasks WHERE pi_task_id IS NOT NULL AND status NOT IN ('completed', 'canceled')"))]
      (doseq [row active-rows]
        (let [pi-task (js-await (.getTask harness (.-pi_task_id row) BACKGROUND_CONTEXT))]
          (when pi-task
            (let [st (.-state pi-task)
                  pi-restarts (or (.-restarts pi-task) 0)]
              (cond
                (= (.-status st) "terminal")
                (let [out (.-outcome st)]
                  (if (and out (= (.-status out) "completed"))
                    (do
                      (when (and (.-result out)
                                 (not (.get (.prepare (.-db store) "SELECT id FROM task_artifacts WHERE task_id = ? AND name = 'execution-report.json'") (.-id row))))
                        (store-artifact store (.-owner_id row) (.-id row) "execution-report.json"
                                        (js/JSON.stringify (.-result out) nil 2)
                                        "application/json; charset=utf-8"))
                      (finalize-task-projection! store (.-owner_id row) (.-id row) (.-result out) (.-restarts row)))
                    (sync-task-projection! store (.-owner_id row) (.-id row) (or (.-phase row) "execute") "canceled" (.-restarts row) nil)))

                (> pi-restarts 0)
                (let [cp (.-checkpoint st)
                      next-restarts (+ (or (.-restarts row) 0) 1)
                      phase (or (when cp (.-phase cp)) (.-phase row) "execute")]
                  (sync-task-projection! store (.-owner_id row) (.-id row) phase "running" next-restarts nil))))))))
    (.resume harness)
    #js {:harness harness
         :roHarness ro-harness
         :storage storage
         :registry registry
         :taskDef task-def
         :inFlight in-flight
         :close (^:async fn []
                  (try
                    (js-await (.close harness BACKGROUND_CONTEXT))
                    (catch :default _e nil))
                  (when ro-harness
                    (try
                      (js-await (.close ro-harness BACKGROUND_CONTEXT))
                      (catch :default _e nil))))}))

(defn- fetch-audit-entries [harness pi-conv-id]
  (^:async fn []
    (let [conv (js-await (.conversation harness pi-conv-id BACKGROUND_CONTEXT))]
      (if-not conv
        #js []
        (let [out #js []]
          (loop [cursor js/undefined]
            (let [page (js-await (.entries conv #js {:order "ascending"} 200 cursor BACKGROUND_CONTEXT))
                  items (or (.-items page) #js [])]
              (doseq [item items]
                (.push out item))
              (if (.-next page)
                (recur (.-next page))
                out))))))))

(defn ^:async run-task [store durable owner-id task-id opts]
  (let [tid (.trim (str (or task-id "")))
        options (or opts #js {})
        row (when (not= tid "")
              (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (= (.-status row) "canceled")
      {:ok false
       :status 409
       :error "TaskAlreadyTerminal"
       :message (str "Task " tid " is already canceled.")}

      (= (.-status row) "completed")
      {:ok true
       :status 200
       :taskId tid
       :reused true
       :task (hydrate-task (.-db store) owner-id row)
       :message (str "Task " tid " completed.")}

      :else
      (let [harness (.-harness durable)
            task-def (.-taskDef durable)
            in-flight (.-inFlight durable)]
        (if (.has in-flight tid)
          (js-await (.get in-flight tid))
          (let [run-p
                ((^:async fn []
                   (try
                     (let [cur-row (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id)
                           ids (if (and (.-pi_conv_id cur-row) (.-pi_task_id cur-row))
                                 #js {:piConvId (.-pi_conv_id cur-row) :piTaskId (.-pi_task_id cur-row)}
                                 (let [step-delay (when (not (nil? (.-stepDelayMs options)))
                                                    (let [n (js/Number (.-stepDelayMs options))]
                                                      (when (and (js/Number.isFinite n) (>= n 0)) n)))
                                       task-input #js {:taskId tid
                                                       :ownerId owner-id
                                                       :requestId (.-request_id cur-row)
                                                       :workspace (.-workspace cur-row)
                                                       :instruction (.-instruction cur-row)}
                                       _ (when (not (nil? step-delay))
                                           (aset task-input "stepDelayMs" step-delay))
                                       created (js-await
                                                (.commit harness
                                                         (^:async fn [tx]
                                                           (let [c (js-await (.createConversation tx #js {:ownership #js {:kind "ownerless"}}))
                                                                 cid (.-id c)
                                                                 ptid (js-await (.createTask tx task-def task-input
                                                                                             #js {:ownership #js {:kind "conversation"}
                                                                                                  :conversationId cid}))]
                                                             #js {:piConvId cid :piTaskId ptid}))
                                                         BACKGROUND_CONTEXT))
                                       ts (store/now-iso)]
                                   (.run (.prepare (.-db store) "UPDATE tasks SET pi_conv_id = ?, pi_task_id = ?, status = 'running', phase = 'plan', updated_at = ? WHERE id = ? AND owner_id = ?")
                                         (.-piConvId created) (.-piTaskId created) ts tid owner-id)
                                   created))
                           pi-task-id (.-piTaskId ids)
                           settled (js-await (.waitForTask harness pi-task-id BACKGROUND_CONTEXT))
                           outcome (.-outcome (.-state settled))
                           out-status (when outcome (.-status outcome))]
                       (cond
                         (= out-status "completed")
                         (let [res-obj (.-result outcome)
                               fresh-row (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id)]
                           (when (and fresh-row (not= (.-status fresh-row) "completed"))
                             (when (and res-obj
                                        (not (.get (.prepare (.-db store) "SELECT id FROM task_artifacts WHERE task_id = ? AND name = 'execution-report.json'") tid)))
                               (store-artifact store owner-id tid "execution-report.json"
                                               (js/JSON.stringify res-obj nil 2)
                                               "application/json; charset=utf-8"))
                             (finalize-task-projection! store owner-id tid res-obj (.-restarts fresh-row)))
                           {:ok true
                            :status 200
                            :taskId tid
                            :piConvId (.-piConvId ids)
                            :piTaskId pi-task-id
                            :result res-obj
                            :task (get-task store owner-id tid)
                            :message (str "Completed durable task " tid ".")})

                         (= out-status "aborted")
                         {:ok false
                          :status 409
                          :error "TaskAlreadyTerminal"
                          :message (str "Task " tid " was canceled.")}

                         :else
                         (let [err-msg (or (and outcome (.-error outcome) (.-message (.-error outcome)))
                                           (and outcome (.-reason outcome))
                                           "Durable task failed")]
                           {:ok false
                             :status 500
                             :error "TaskFailed"
                             :message err-msg})))
                     (finally
                       (.delete in-flight tid)))))]
            (.set in-flight tid run-p)
            (js-await run-p)))))))

(defn ^:async read-task-audit [store durable owner-id task-id]
  (let [tid (.trim (str (or task-id "")))
        row (when (not= tid "")
              (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (if-not row
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}
      (let [pi-conv-id (.-pi_conv_id row)
            pi-task-id (.-pi_task_id row)]
        (if (nil? pi-conv-id)
          {:ok true
           :status 200
           :readOnly true
           :taskId tid
           :taskStatus (.-status row)
           :phases []
           :entries []
           :restarts (or (.-restarts row) 0)}
          (let [ro-harness (or (.-roHarness durable) (.-harness durable))
                all-entries (js-await ((fetch-audit-entries ro-harness pi-conv-id)))
                audit-entries (.filter all-entries (fn [e] (.is AuditEntry e)))
                phases (.map audit-entries (fn [e] (.-phase (.-data e))))
                pi-task (when pi-task-id
                          (js-await (.getTask ro-harness pi-task-id BACKGROUND_CONTEXT)))
                max-entry-restarts (.reduce audit-entries
                                            (fn [acc e]
                                              (js/Math.max acc (or (and (.-data e) (.-restarts (.-data e))) 0)))
                                            0)
                restarts (js/Math.max (or (.-restarts row) 0)
                                      (or (when pi-task (.-restarts pi-task)) 0)
                                      max-entry-restarts)
                formatted (.map audit-entries
                                (fn [e]
                                  {:id (.-id e)
                                   :kind (.-kind e)
                                   :data (.-data e)}))]
            {:ok true
             :status 200
             :readOnly true
             :taskId tid
             :taskStatus (.-status row)
             :piConvId pi-conv-id
             :piTaskId pi-task-id
             :phases phases
             :restarts restarts
             :entries formatted}))))))

(defn ^:async cancel-task [store durable owner-id task-id]
  (let [tid (.trim (str (or task-id "")))
        row (when (not= tid "")
              (.get (.prepare (.-db store) "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id))]
    (cond
      (not row)
      {:ok false
       :status 404
       :error "UnknownTask"
       :message (str "Task " tid " was not found for this owner.")}

      (or (= (.-status row) "completed") (= (.-status row) "canceled"))
      {:ok false
       :status 409
       :error "TaskAlreadyTerminal"
       :message (str "Task " tid " is already " (.-status row) " and cannot be canceled.")}

      :else
      (do
        (when (and durable (.-pi_task_id row))
          (try
            (js-await (.abortTask (.-harness durable) (.-pi_task_id row) BACKGROUND_CONTEXT))
            (js-await (.waitForTask (.-harness durable) (.-pi_task_id row) BACKGROUND_CONTEXT))
            (catch :default _e nil)))
        ((.-withTx store)
         (fn [tx-db]
           (let [ts (store/now-iso)
                 cur (.get (.prepare tx-db "SELECT * FROM tasks WHERE id = ? AND owner_id = ?") tid owner-id)]
             (cond
               (not cur)
               {:ok false :status 404 :error "UnknownTask" :message (str "Task " tid " was not found for this owner.")}

               (or (= (.-status cur) "completed") (= (.-status cur) "canceled"))
               {:ok false :status 409 :error "TaskAlreadyTerminal" :message (str "Task " tid " is already " (.-status cur) " and cannot be canceled.")}

               :else
               (do
                 (.run (.prepare tx-db "UPDATE tasks SET status = 'canceled', updated_at = ? WHERE id = ? AND owner_id = ?")
                       ts tid owner-id)
                 ((.-appendEvent store) owner-id "task" tid "TaskCanceled"
                                        #js {:taskId tid :reason "owner-canceled"})
                 {:ok true
                  :status 200
                  :taskId tid
                  :task (get-task store owner-id tid)
                  :message (str "Canceled task " tid ".")})))))))))
