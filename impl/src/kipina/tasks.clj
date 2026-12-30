(ns kipina.tasks
  (:require [clojure.string :as str]
            [kipina.acp :as acp]
            [kipina.db :as db])
  (:import [java.util UUID]))

(def workers (atom {}))

(defn task [id owner]
  (first (db/query "SELECT * FROM tasks WHERE id=? AND owner=?" id owner)))

(defn- record-running! [id]
  (when-not (seq (db/query "SELECT id FROM audit WHERE task_id=? AND phase='running'" id))
    (db/audit! id "running" {})))

(defn- mark-running! [id state]
  (locking (:lock @state)
    (when (and (not (:cancelled? @state))
               (= 1 (db/exec! "UPDATE tasks SET status='running' WHERE id=? AND status IN ('accepted','running')" id)))
      (record-running! id)
      true)))

(defn- complete-task! [id state result]
  (locking (:lock @state)
    (when-not (:cancelled? @state)
      (when (= 1 (db/exec! "UPDATE tasks SET status='completed' WHERE id=? AND status='running'" id))
        (db/audit! id "completed" result)))))

(defn- perform-task! [t state]
  (let [id (:id t)]
    (when (mark-running! id state)
      (when-not (:cancelled? @state)
        (let [result (acp/run! id (:instruction t) state)]
          (complete-task! id state result))))))

(defn- safe-failure-message [err]
  (let [msg (some-> err .getMessage str/trim)]
    (if (or (str/blank? msg) (re-find #"(?i)(sqlite|exception|stack|[/\\])" msg))
      "Task execution failed."
      msg)))

(defn- fail-task! [id state err]
  (locking (:lock @state)
    (when-not (or (:cancelled? @state)
                  (= "cancelled" (:status (task id (:owner @state)))))
      (when (= 1 (db/exec! "UPDATE tasks SET status='failed' WHERE id=? AND status IN ('accepted','running')" id))
        (db/audit! id "failed" {:error (safe-failure-message err)})))))

(defn execute! [t state]
  (try
    (perform-task! t state)
    (catch Throwable err
      (fail-task! (:id t) state err))
    (finally
      (swap! workers dissoc (:id t)))))

(defn resume! []
  (doseq [t (db/query "SELECT * FROM tasks WHERE status IN ('accepted','running')")]
    (let [state (atom {:lock (Object.) :cancelled? false :owner (:owner t) :proc nil})]
      (swap! workers assoc (:id t) state)
      (future (execute! t state)))))

(defn- input-values [body]
  [(str/trim (or (:requestId body) ""))
   (str/trim (or (:workspace body) ""))
   (str/trim (or (:instruction body) ""))])

(defn- valid-input-response [req ws instr]
  (cond
    (or (empty? req) (empty? ws) (empty? instr) (> (count instr) 4000))
    {:status 400 :body {:error "Invalid task input. Provide a nonempty requestId, workspace (\"main\"), and instruction up to 4000 characters."}}
    (not= ws "main")
    {:status 400 :body {:error (str "Workspace " ws " is not eligible for task admission. Use workspace \"main\".")}}
    :else nil))

(defn- existing-response [existing req ws instr]
  (if (and (= ws (:workspace existing)) (= instr (:instruction existing)))
    {:status 200 :body existing}
    {:status 409
     :body {:error (str "Request ID " req " was already used with different input. Submit a fresh request ID for new work.")
            :offers ["AdmitTask"]}}))

(declare admit!)

(defn- create-task! [owner req ws instr]
  (let [id (str (UUID/randomUUID))
        state (atom {:lock (Object.) :cancelled? false :owner owner :proc nil})]
    (try
      (db/exec! "INSERT INTO tasks(id,owner,request_id,workspace,instruction,status) VALUES(?,?,?,?,?,'accepted')"
                id owner req ws instr)
      (db/audit! id "accepted" {})
      (let [created (task id owner)]
        (swap! workers assoc id state)
        (future (execute! {:id id :instruction instr} state))
        {:status 201 :body created})
      (catch Exception _
        (admit! owner {:requestId req :workspace ws :instruction instr})))))

(defn admit! [owner body]
  (let [[req ws instr] (input-values body)]
    (if-let [bad (valid-input-response req ws instr)]
      bad
      (if-let [existing (first (db/query "SELECT * FROM tasks WHERE owner=? AND request_id=?" owner req))]
        (existing-response existing req ws instr)
        (create-task! owner req ws instr)))))

(def ^:private terminal-cancel-messages
  {"cancelled" "Task was already cancelled and cannot be cancelled again."
   "failed" "Task has already failed and cannot be cancelled."})

(defn- apply-cancel! [t state]
  (let [id (:id t)]
    (locking (:lock @state)
      (if (:cancelled? @state)
        {:status 409 :body {:error "Task was already cancelled and cannot be cancelled again."}}
        (do
          (swap! state assoc :cancelled? true)
          (acp/kill! (:proc @state))
          (if (= 1 (db/exec! "UPDATE tasks SET status='cancelled' WHERE id=? AND status NOT IN ('completed','cancelled')" id))
            (do
              (db/audit! id "cancelled" {})
              {:status 200 :body (task id (:owner t))})
            {:status 409 :body {:error "Task has already completed and cannot be cancelled."}}))))))

(defn cancel! [t]
  (if-let [state (get @workers (:id t))]
    (apply-cancel! t state)
    {:status 409
     :body {:error (get terminal-cancel-messages (:status t) "Task has already completed and cannot be cancelled.")}}))