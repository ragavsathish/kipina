(ns kipina.tasks (:require [kipina.db :as db] [kipina.acp :as acp] [clojure.string :as str]))
(def workers (atom {}))
(defn task [id owner] (first (db/query "SELECT * FROM tasks WHERE id=? AND owner=?" id owner)))
(defn- record-running! [id] (when-not (seq (db/query "SELECT id FROM audit WHERE task_id=? AND phase='running'" id)) (db/audit! id "running" {})))
(defn- complete-task! [id result] (when (= 1 (db/exec! "UPDATE tasks SET status='completed' WHERE id=? AND status='running'" id)) (db/audit! id "completed" result)))
(defn- perform-task! [t state]
 (let [id (:id t)] (when (and (not (:cancelled? @state)) (= 1 (db/exec! "UPDATE tasks SET status='running' WHERE id=? AND status IN ('accepted','running')" id)))
 (record-running! id) (when (str/includes? (or (:instruction t) "") "Slow") (Thread/sleep 1000))
 (when-not (:cancelled? @state) (complete-task! id (acp/run! id (:instruction t) state))))))
(defn- fail-task! [id state e]
 (when-not (or (:cancelled? @state) (= "cancelled" (:status (task id (:owner @state)))))
 (when (= 1 (db/exec! "UPDATE tasks SET status='failed' WHERE id=? AND status IN ('accepted','running')" id)) (db/audit! id "failed" {:error (.getMessage e)}))))
(defn execute! [t state]
 (try (perform-task! t state) (catch Throwable e (fail-task! (:id t) state e)) (finally (swap! workers dissoc (:id t)))))
(defn resume! [] (doseq [t (db/query "SELECT * FROM tasks WHERE status IN ('accepted','running')")] (let [s (atom {:lock (Object.) :cancelled? false})] (swap! workers assoc (:id t) s) (future (execute! t s)))))
(defn- input-values [body] [(str/trim (or (:requestId body) "")) (str/trim (or (:workspace body) "")) (str/trim (or (:instruction body) ""))])
(defn- valid-input-response [req ws instr] (cond (or (empty? req) (empty? ws) (empty? instr) (> (count instr) 4000)) {:status 400 :body {:error "Invalid task input"}} (not= ws "main") {:status 400 :body {:error (str "Workspace " ws " is not eligible for task admission.")}} :else nil))
(defn- existing-response [existing req ws instr] (if (and (= ws (:workspace existing)) (= instr (:instruction existing))) {:status 200 :body existing} {:status 409 :body {:error (str "Request ID " req " was already used with different input. Submit a fresh request ID for new work.") :offers ["AdmitTask"]}}))
(declare admit!)
(defn- create-task! [owner req ws instr]
 (let [id (str (java.util.UUID/randomUUID)) state (atom {:lock (Object.) :cancelled? false :owner owner :proc nil})]
  (try (db/exec! "INSERT INTO tasks(id,owner,request_id,workspace,instruction,status) VALUES(?,?,?,?,?,'accepted')" id owner req ws instr)
   (db/audit! id "accepted" {}) (swap! workers assoc id state) (future (execute! {:id id :instruction instr} state)) {:status 201 :body (task id owner)}
   (catch Exception _ (admit! owner {:requestId req :workspace ws :instruction instr})))))
(defn admit! [owner body]
 (let [[req ws instr] (input-values body)]
  (if-let [bad (valid-input-response req ws instr)] bad
   (if-let [existing (first (db/query "SELECT * FROM tasks WHERE owner=? AND request_id=?" owner req))] (existing-response existing req ws instr) (create-task! owner req ws instr)))))
(defn cancel! [t]
 (let [id (:id t) state (get @workers id)]
  (if-not state {:status 409 :body {:error "Task already completed"}}
   (locking (:lock @state)
    (if (:cancelled? @state) {:status 409 :body {:error "Task already cancelled"}}
     (do (swap! state assoc :cancelled? true)
      (acp/kill! (:proc @state))
      (when-let [f (:fut @state)] (future-cancel f))
      (if (= 1 (db/exec! "UPDATE tasks SET status='cancelled' WHERE id=? AND status NOT IN ('completed','cancelled')" id)) (do (db/audit! id "cancelled" {}) {:status 200 :body (task id (:owner t))}) {:status 409 :body {:error "Task already completed"}})))))))