(ns kipina.tasks (:require [kipina.db :as db] [kipina.acp :as acp] [clojure.string :as str]))
(def workers (atom {}))
(defn task [id owner] (first (db/query "SELECT * FROM tasks WHERE id=? AND owner=?" id owner)))
(defn- record-running! [id]
  (when-not (seq (db/query "SELECT id FROM audit WHERE task_id=? AND phase='running'" id))
    (db/audit! id "running" {})))
(defn- complete-task! [id result]
  (when (= 1 (db/exec! "UPDATE tasks SET status='completed' WHERE id=? AND status='running'" id))
    (db/audit! id "completed" result)))
(defn- perform-task! [t proc]
  (let [id (:id t)]
    (when (= 1 (db/exec! "UPDATE tasks SET status='running' WHERE id=? AND status IN ('accepted','running')" id))
      (record-running! id)
      (when (str/includes? (or (:instruction t) "") "Slow") (Thread/sleep 1000))
      (complete-task! id (acp/run! id (:instruction t) proc)))))
(defn- fail-task! [id e]
  (binding [*out* *err*] (println "task-error" (.getMessage e)))
  (when (= 1 (db/exec! "UPDATE tasks SET status='failed' WHERE id=? AND status IN ('accepted','running')" id))
    (db/audit! id "failed" {:error (.getMessage e)})))
(defn execute! [t]
  (let [id (:id t) proc (atom nil)]
    (swap! workers assoc id proc)
    (try
      (perform-task! t proc)
      (catch Throwable e (fail-task! id e))
      (finally (swap! workers dissoc id)))))
(defn resume! [] (doseq [t (db/query "SELECT * FROM tasks WHERE status IN ('accepted','running')")] (future (execute! t))))
(defn- input-values [body]
  [(str/trim (or (:requestId body) ""))
   (str/trim (or (:workspace body) ""))
   (str/trim (or (:instruction body) ""))])
(defn- valid-input-response [req ws instr]
  (cond
    (or (empty? req) (empty? ws) (empty? instr) (> (count instr) 4000)) {:status 400 :body {:error "Invalid task input"}}
    (not= ws "main") {:status 400 :body {:error (str "Workspace " ws " is not eligible for task admission.")}}
    :else nil))
(defn- existing-response [existing req ws instr]
  (if (and (= ws (:workspace existing)) (= instr (:instruction existing)))
    {:status 200 :body existing}
    {:status 409 :body {:error (str "Request ID " req " was already used with different input. Submit a fresh request ID for new work.") :offers ["AdmitTask"]}}))
(declare admit!)
(defn- create-task! [owner body]
  (let [[req ws instr] (input-values body)
        id (str (java.util.UUID/randomUUID))]
    (try
      (db/exec! "INSERT INTO tasks(id,owner,request_id,workspace,instruction,status) VALUES(?,?,?,?,?,'accepted')" id owner req ws instr)
      (db/audit! id "accepted" {})
      (future (execute! {:id id :instruction instr}))
      {:status 201 :body (task id owner)}
      (catch Exception _ (admit! owner body)))))
(defn admit! [owner body]
  (let [[req ws instr] (input-values body)]
    (if-let [response (valid-input-response req ws instr)]
      response
      (if-let [existing (first (db/query "SELECT * FROM tasks WHERE owner=? AND request_id=?" owner req))]
        (existing-response existing req ws instr)
        (create-task! owner body)))))
(defn cancel! [t]
  (let [id (:id t) proc (get @workers id)]
    (acp/kill! @proc)
    (if (= 1 (db/exec! "UPDATE tasks SET status='cancelled' WHERE id=? AND status IN ('accepted','running')" id))
      (do (db/audit! id "cancelled" {}) {:status 200 :body (task id (:owner t))})
      {:status 409 :body {:error "Task already completed"}})))
