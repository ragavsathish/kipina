(ns kipina.server (:require [org.httpkit.server :as http] [cheshire.core :as j] [clojure.string :as str] [kipina.auth :as auth] [kipina.db :as db] [kipina.tasks :as tasks] [kipina.ui :as ui] [kipina.voice-ui :as voice-ui] [kipina.voice-routes :as voice-routes]) (:import [java.util UUID]))
(defn response [status value] {:status status :headers {"Content-Type" "application/json"} :body (j/generate-string value)})
(defn body [r] (if (:body r) (j/parse-string (slurp (:body r)) true) {}))
(defn owned [owner table id] (first (db/query (str "SELECT * FROM " table " WHERE id=? AND owner=?") id owner)))
(defn turns [id] (db/query "SELECT role,content FROM turns WHERE conversation_id=? ORDER BY id" id))
(defn conversation [r owner p]
  (let [uri (:uri r) method (:request-method r)]
    (cond
      (and (= method :post) (= uri "/api/conversations"))
      (let [id (str (UUID/randomUUID))] (db/exec! "INSERT INTO conversations(id,owner,title) VALUES(?,?,?)" id owner (or (:title p) "Conversation")) (response 201 {:id id :title (:title p) :turns []}))
      (= uri "/api/workspace") (response 200 {:conversations (mapv #(assoc % :turns (turns (:id %))) (db/query "SELECT * FROM conversations WHERE owner=? ORDER BY rowid" owner)) :tasks (db/query "SELECT * FROM tasks WHERE owner=? ORDER BY rowid" owner)})
      (re-matches #"/api/conversations/([^/]+)/turns" uri)
      (let [[_ id] (re-matches #"/api/conversations/([^/]+)/turns" uri) msg (str/trim (or (:message p) (:content p) ""))]
        (cond (nil? (owned owner "conversations" id)) (response 404 {:error "Conversation not found" :offers ["StartConversation"]})
              (empty? msg) (response 400 {:error "Enter a nonempty message before sending."})
              :else (do (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)" id "owner" msg)
                        (db/exec! "INSERT INTO turns(conversation_id,role,content) VALUES(?,?,?)" id "assistant" (str "I recorded your message: " (subs msg 0 (min 450 (count msg)))))
                        (response 200 {:id id :turns (turns id) :message (str "Recorded turn in conversation " id ".")}))))
      (re-matches #"/api/conversations/[^/]+" uri)
      (let [id (last (str/split uri #"/")) c (owned owner "conversations" id)] (if c (response 200 (assoc c :turns (turns id))) (response 404 {:error "Not found"})))
      :else nil)))
(defn task-route [r owner p]
  (let [uri (:uri r) method (:request-method r)]
    (cond
      (= uri "/api/tasks") (let [x (tasks/admit! owner p)] (response (:status x) (:body x)))
      (re-matches #"/api/tasks/[^/]+/audit" uri) (let [id (nth (str/split uri #"/") 3) t (owned owner "tasks" id)] (if t (response 200 {:audit (db/query "SELECT phase,data FROM audit WHERE task_id=? ORDER BY id" id)}) (response 404 {:error "Not found"})))
      (re-matches #"/api/tasks/[^/]+/cancel" uri) (let [id (nth (str/split uri #"/") 3) t (owned owner "tasks" id)] (if t (let [x (tasks/cancel! t)] (response (:status x) (:body x))) (response 404 {:error "Not found"})))
      (re-matches #"/api/tasks/[^/]+" uri) (let [id (last (str/split uri #"/")) t (owned owner "tasks" id)] (if t (response 200 t) (response 404 {:error "Not found"})))
      :else nil)))

(defn- static-route [uri]
 (case uri "/health" (response 200 {:ok true}) "/" {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body (ui/page)} "/voice" {:status 200 :headers {"Content-Type" "text/html; charset=utf-8"} :body (voice-ui/page)} "/voice/deck-widget.js" {:status 200 :headers {"Content-Type" "application/javascript"} :body (voice-ui/widget)} nil))
(defn- api-route [r owner]
 (let [p (body r) uri (:uri r)]
  (or (when (and (= uri "/api/voice/offer") (= :post (:request-method r))) (voice-routes/offer r p))
      (conversation r owner p) (voice-routes/handle r owner p) (task-route r owner p) (response 404 {:error "Not found"}))))
(defn route [r]
 (let [uri (:uri r)]
  (or (static-route uri)
      (when (and (= uri "/api/voice/offer") (= :post (:request-method r))) (voice-routes/offer r (body r)))
      (if-let [owner (auth/owner r)] (api-route r owner)
       (if (str/starts-with? uri "/api/") (response 401 {:error "Unauthenticated"}) (response 404 {:error "Not found"}))))))
(defn start! [port] (http/run-server route {:port port}))
