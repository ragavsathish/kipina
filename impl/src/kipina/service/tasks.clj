(ns kipina.service.tasks
  "Durable Task Delegation Bounded Context (C3 Component: service/tasks).
   Enforces atomic SQLite UNIQUE(owner_id, request_id) idempotency, single active route replacement,
   terminal task protection, traces, and path-safe owner-only artifacts."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.db :as db]
            [kipina.decider :as decider]
            [kipina.grain :as grain]
            [next.jdbc :as jdbc]))

(defn- format-task [t]
  {:id (:id t)
   :ownerId (:owner_id t)
   :requestId (:request_id t)
   :workspace (:workspace t)
   :instruction (:instruction t)
   :status (:status t)
   :routed (= 1 (:routed t))
   :summary (:summary t)
   :createdAt (:created_at t)
   :updatedAt (:updated_at t)})

(defn list-tasks [ds owner-id]
  (let [rows (db/query ds ["SELECT * FROM tasks WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC" owner-id])]
    (mapv format-task rows)))

(defn get-task [ds owner-id task-id]
  (when-let [t (db/query-one ds ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
    (let [progress (db/query ds ["SELECT message, created_at FROM task_progress WHERE task_id = ? AND owner_id = ? ORDER BY seq ASC" task-id owner-id])
          traces (db/query ds ["SELECT summary, created_at FROM task_traces WHERE task_id = ? AND owner_id = ? ORDER BY seq ASC" task-id owner-id])
          artifacts (db/query ds ["SELECT id, name, content_type, created_at FROM task_artifacts WHERE task_id = ? AND owner_id = ? ORDER BY name ASC" task-id owner-id])]
      (assoc (format-task t)
             :progress (mapv (fn [p] {:message (:message p) :createdAt (:created_at p)}) progress)
             :traces (mapv (fn [tr] {:summary (:summary tr) :createdAt (:created_at tr)}) traces)
             :artifacts (mapv (fn [a] {:id (:id a) :name (:name a) :contentType (:content_type a) :createdAt (:created_at a)}) artifacts)))))

(defn admit-task! [ds owner-id {:keys [requestId request_id workspace instruction]}]
  (let [req-id (str/trim (str (or requestId request_id "")))
        ws (str/trim (str (or workspace "")))
        instr (str/trim (str (or instruction "")))]
    (grain/validate-command! {:type :AdmitTask
                              :owner_id owner-id
                              :request_id req-id
                              :workspace ws
                              :instruction instr})
    (cond
      (not (decider/eligible-workspace? ws))
      {:ok false
       :status 422
       :code "IneligibleWorkspace"
       :error "IneligibleWorkspace"
       :message (str "Workspace " ws " is not eligible for task admission.")}

      (or (str/blank? req-id) (str/blank? instr))
      {:ok false
       :status 400
       :code "InvalidTaskInput"
       :error "InvalidTaskInput"
       :message "Provide a nonempty Request ID, Workspace, and Instruction."}

      :else
      (let [canon-key (json/generate-string [ws instr])]
        (db/with-write-tx ds
          (fn [conn]
            (let [existing (db/query-one-tx conn
                                            ["SELECT * FROM tasks WHERE owner_id = ? AND request_id = ?"
                                             owner-id req-id])]
              (cond
                (nil? existing)
                (let [tid (str "task-" (subs (str (random-uuid)) 0 8))]
                  (db/append-event-in-tx! conn
                                          {:type :TaskAdmitted
                                           :task_id tid
                                           :owner_id owner-id
                                           :request_id req-id
                                           :workspace ws
                                           :instruction instr}
                                          {:aggregate-type :task :aggregate-id tid})
                  (let [t (db/query-one-tx conn ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" tid owner-id])
                        all-tasks (db/query-tx conn ["SELECT * FROM tasks WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC" owner-id])]
                    {:ok true
                     :status 201
                     :reused false
                     :taskId tid
                     :workspace ws
                     :task (format-task t)
                     :tasks (mapv format-task all-tasks)
                     :message (str "Accepted task " tid " for workspace " ws ".")}))

                (= (:canonical_key existing) canon-key)
                (let [tid (:id existing)]
                  (db/append-event-in-tx! conn
                                          {:type :TaskReused
                                           :task_id tid
                                           :owner_id owner-id
                                           :request_id req-id}
                                          {:aggregate-type :task :aggregate-id tid})
                  (let [all-tasks (db/query-tx conn ["SELECT * FROM tasks WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC" owner-id])]
                    {:ok true
                     :status 200
                     :reused true
                     :taskId tid
                     :workspace ws
                     :task (format-task existing)
                     :tasks (mapv format-task all-tasks)
                     :message (str "Accepted task " tid " for workspace " ws ".")}))

                :else
                (do
                  (db/append-event-in-tx! conn
                                          {:type :TaskConflictRefused
                                           :owner_id owner-id
                                           :request_id req-id
                                           :message (str "Conflicting request ID " req-id)}
                                          {:aggregate-type :task :aggregate-id (:id existing)})
                  {:ok false
                   :status 409
                   :code "ConflictingRequestId"
                   :error "ConflictingRequestId"
                   :offers ["AdmitTask"]
                   :message (str "Request ID " req-id " was already used with different input. Submit a fresh request ID for new work.")})))))))))

(defn attach-routing! [ds owner-id task-id]
  (db/with-write-tx ds
    (fn [conn]
      (let [task (db/query-one-tx conn ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
        (if (nil? task)
          {:ok false :status 404 :code "UnknownTask"
           :message (str "Task " task-id " was not found for this owner.")}
          (let [prev (db/query-one-tx conn ["SELECT id FROM tasks WHERE owner_id = ? AND routed = 1 AND id != ?" owner-id task-id])]
            (when prev
              (db/append-event-in-tx! conn {:type :TaskRoutingDetached :owner_id owner-id :task_id (:id prev)}
                                      {:aggregate-type :task :aggregate-id (:id prev)}))
            (db/append-event-in-tx! conn {:type :TaskRoutingAttached :owner_id owner-id :task_id task-id}
                                    {:aggregate-type :task :aggregate-id task-id})
            {:ok true :status 200 :taskId task-id :routed true}))))))

(defn detach-routing! [ds owner-id task-id]
  (let [task (db/query-one ds ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
    (if (nil? task)
      {:ok false :status 404 :code "UnknownTask"
       :message (str "Task " task-id " was not found for this owner.")}
      (do
        (db/commit-events! ds [{:type :TaskRoutingDetached :owner_id owner-id :task_id task-id}]
                           {:aggregate-type :task :aggregate-id task-id})
        {:ok true :status 200 :taskId task-id :routed false}))))

(defn record-progress! [ds owner-id task-id {:keys [message complete summary]}]
  (let [task (db/query-one ds ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
    (if (nil? task)
      {:ok false :status 404 :code "UnknownTask"
       :message (str "Task " task-id " was not found for this owner.")}
      (let [evts (cond-> []
                   (not (str/blank? (str message)))
                   (conj {:type :TaskProgressRecorded :owner_id owner-id :task_id task-id :message (str message)})
                   (true? complete)
                   (conj {:type :TaskCompleted :owner_id owner-id :task_id task-id :summary (or summary message "Completed")}))]
        (db/commit-events! ds evts {:aggregate-type :task :aggregate-id task-id})
        {:ok true :status 200 :task (get-task ds owner-id task-id)}))))

(defn cancel-task! [ds owner-id task-id]
  (let [task (db/query-one ds ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
    (cond
      (nil? task)
      {:ok false :status 404 :code "UnknownTask"
       :message (str "Task " task-id " was not found for this owner.")}

      (contains? #{"completed" "failed" "canceled"} (:status task))
      {:ok false :status 409 :code "TaskAlreadyTerminal"
       :message (str "Task " task-id " is already " (:status task) " and cannot be canceled.")}

      :else
      (do
        (db/commit-events! ds [{:type :TaskCanceled :owner_id owner-id :task_id task-id}]
                           {:aggregate-type :task :aggregate-id task-id})
        {:ok true :status 200 :task (get-task ds owner-id task-id)}))))

(defn record-trace! [ds owner-id task-id {:keys [summary]}]
  (let [task (db/query-one ds ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
    (cond
      (nil? task)
      {:ok false :status 404 :code "UnknownTask"
       :message (str "Task " task-id " was not found for this owner.")}

      (str/blank? (str summary))
      {:ok false :status 400 :code "InvalidTrace" :message "Trace summary cannot be empty."}

      :else
      (do
        (db/commit-events! ds [{:type :AgentActionTraceRecorded :owner_id owner-id :task_id task-id :summary (str/trim (str summary))}]
                           {:aggregate-type :task :aggregate-id task-id})
        {:ok true :status 201 :task (get-task ds owner-id task-id)}))))

(defn safe-artifact-name? [name]
  (and (not (str/blank? (str name)))
       (boolean (re-matches #"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$" (str name)))
       (not (str/includes? (str name) ".."))))

(defn save-artifact! [ds owner-id task-id {:keys [name contentType body]}]
  (let [task (db/query-one ds ["SELECT * FROM tasks WHERE id = ? AND owner_id = ?" task-id owner-id])]
    (cond
      (nil? task)
      {:ok false :status 404 :code "UnknownTask" :message (str "Task " task-id " was not found for this owner.")}

      (not (safe-artifact-name? name))
      {:ok false :status 400 :code "UnsafeArtifactPath" :message "Invalid artifact filename."}

      :else
      (do
        (db/with-write-tx ds
          (fn [conn]
            (jdbc/execute! conn
                           ["INSERT OR REPLACE INTO task_artifacts(id, task_id, owner_id, name, content_type, body, created_at)
                             VALUES (?, ?, ?, ?, ?, ?, ?)"
                            (str "art-" (random-uuid)) task-id owner-id name
                            (or contentType "text/plain; charset=utf-8") (str body) (db/now-iso)])))
        {:ok true :status 201 :name name}))))

(defn read-artifact [ds owner-id task-id artifact-name]
  (cond
    (not (safe-artifact-name? artifact-name))
    {:ok false :status 400 :code "UnsafeArtifactPath" :message "Artifact path traversal rejected."}

    :else
    (if-let [row (db/query-one ds ["SELECT a.* FROM task_artifacts a JOIN tasks t ON a.task_id = t.id
                                    WHERE a.task_id = ? AND a.name = ? AND t.owner_id = ?"
                                   task-id artifact-name owner-id])]
      {:ok true :status 200 :contentType (:content_type row) :body (:body row) :name (:name row)}
      {:ok false :status 404 :code "UnknownArtifact" :message "Artifact was not found for this owner."})))
