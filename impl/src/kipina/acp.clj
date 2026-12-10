(ns kipina.acp (:require [cheshire.core :as j] [kipina.db :as db]) (:import [java.io BufferedReader InputStreamReader OutputStreamWriter]))
(defn kill! [p]
  (when (and p (.isAlive p))
    (let [it (.iterator (.descendants p))] (while (.hasNext it) (.destroyForcibly (.next it))))
    (.destroyForcibly p)))
(defn- send! [w seqn method params]
  (let [id (swap! seqn inc)]
    (.write w (str (j/generate-string {:jsonrpc "2.0" :id id :method method :params params}) "\n"))
    (.flush w)
    id))
(defn- read-msg [r]
  (when-let [line (.readLine r)] (j/parse-string line true)))
(defn- start-session! [w r seqn instruction]
  (send! w seqn "initialize" {:protocolVersion 1})
  (read-msg r)
  (send! w seqn "session/new" {:cwd "."})
  (let [session (:sessionId (:result (read-msg r)))]
    (send! w seqn "session/prompt" {:sessionId session :prompt instruction}))
  (.close w))
(defn- check-error! [msg]
  (when (and (:id msg) (:error msg)) (throw (ex-info "ACP failed" {}))))
(defn- consume-updates! [r task-id]
  (loop []
    (when-let [msg (read-msg r)]
      (if (= "session/update" (:method msg))
        (do (db/audit! task-id "trace" {:agent "ACP" :update (get-in msg [:params :update])}) (recur))
        (check-error! msg)))))
(defn- run-command! [task-id instruction cmd proc-ref]
  (let [p (.start (ProcessBuilder. (into-array String ["sh" "-c" cmd])))]
    (reset! proc-ref p)
    (let [w (OutputStreamWriter. (.getOutputStream p))
          r (BufferedReader. (InputStreamReader. (.getInputStream p)))
          seqn (atom 0)]
      (start-session! w r seqn instruction)
      (consume-updates! r task-id)
      (.waitFor p)
      {:agent "ACP"})))
(defn run! [task-id instruction proc-ref]
  (if-let [cmd (System/getenv "KIPINA_ACP_CMD")]
    (run-command! task-id instruction cmd proc-ref)
    (do (db/audit! task-id "trace" {:agent "simulated-offline" :tool "workspace-inspection"}) {:agent "offline"})))
