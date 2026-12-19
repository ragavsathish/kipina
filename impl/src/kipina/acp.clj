(ns kipina.acp (:refer-clojure :exclude [run!]) (:require [cheshire.core :as j] [kipina.db :as db] [clojure.string :as str]) (:import [java.io BufferedReader InputStreamReader OutputStreamWriter]))
(defn kill! [p]
  (when (and p (.isAlive p))
    (let [it (.iterator (.descendants p))] (while (.hasNext it) (.destroyForcibly (.next it))))
    (.destroyForcibly p)
    (.waitFor p 500 java.util.concurrent.TimeUnit/MILLISECONDS)
    (let [it (.iterator (.descendants p))] (while (.hasNext it) (.destroyForcibly (.next it))))))
(defn- send! [w seqn method params]
  (let [id (swap! seqn inc)]
    (.write w (str (j/generate-string {:jsonrpc "2.0" :id id :method method :params params}) "\n"))
    (.flush w)
    id))
(defn- read-msg [r]
  (when-let [line (.readLine r)] (j/parse-string line true)))
(defn- start-session! [w r seqn instruction]
  (send! w seqn "initialize" {:protocolVersion 1})
  (let [agent (or (get-in (read-msg r) [:result :agentInfo :name]) "ACP")]
  (send! w seqn "session/new" {:cwd "."})
  (let [session (:sessionId (:result (read-msg r)))]
    (send! w seqn "session/prompt" {:sessionId session :prompt instruction}))
  (.close w)
  agent))
(defn- check-error! [msg]
  (when (and (:id msg) (:error msg)) (throw (ex-info "ACP failed" {}))))
(defn- consume-updates! [r task-id agent]
  (loop []
    (when-let [msg (read-msg r)]
      (if (= "session/update" (:method msg))
        (do (db/audit! task-id "trace" {:agent agent :update (get-in msg [:params :update])}) (recur))
        (check-error! msg)))))
(defn- start-process! [cmd state]
  (locking (:lock @state)
    (when-not (:cancelled? @state)
      (let [proc (.start (ProcessBuilder. (into-array String ["sh" "-c" cmd])))]
        (swap! state assoc :proc proc)
        proc))))
(defn- run-protocol! [task-id instruction proc]
  (let [writer (OutputStreamWriter. (.getOutputStream proc))
        reader (BufferedReader. (InputStreamReader. (.getInputStream proc)))
        seqn (atom 0)
        agent (start-session! writer reader seqn instruction)]
    (consume-updates! reader task-id agent)
    (let [exit (.waitFor proc)]
      (when-not (zero? exit)
        (throw (ex-info "ACP process exited non-zero" {:exit exit})))
      {:agent agent})))
(defn- run-command! [task-id instruction cmd state]
  (if-let [proc (start-process! cmd state)]
    (run-protocol! task-id instruction proc)
    (throw (InterruptedException. "Task cancelled"))))
(defn run! [task-id instruction proc-ref]
  (if-let [cmd (let [v (System/getenv "KIPINA_ACP_CMD")] (when-not (str/blank? v) v))]
    (run-command! task-id instruction cmd proc-ref)
    (do (db/audit! task-id "trace" {:agent "simulated-offline" :tool "workspace-inspection"}) {:agent "offline"})))
