(ns kipina.voice-routes (:require [kipina.voice :as voice] [kipina.voice-proxy :as voice-proxy] [kipina.auth :as auth] [kipina.db :as db] [cheshire.core :as json] [clojure.string :as str]))
(defn response [status value] {:status status :headers {"Content-Type" "application/json"} :body (json/generate-string value)})
(defn body [r] (if (:body r) (json/parse-string (slurp (:body r)) true) {}))
(defn- owned [owner table id] (first (db/query (str "SELECT * FROM " table " WHERE id=? AND owner=?") id owner)))
(defn- start-session [owner id p]
 (let [context (:contextId p)]
  (cond (voice/private-overrides? p) (response 400 {:error "Caller filesystem and tool overrides are not allowed"})
        (nil? (owned owner "conversations" id)) (response 404 {:error "Conversation not found"})
        (and context (nil? (get (voice/contexts) context))) (response 400 {:error "Voice context is not registered"})
        :else (response 201 (voice/start! owner id context)))))
(defn- read-session [owner id]
 (if-let [s (voice/session id owner)] (response 200 (assoc s :conversationId (:conversation_id s) :contextId (:context_id s) :allowedTools voice/allowed)) (response 404 {:error "Voice session not found"})))
(defn- spoken [s p]
 (cond (= "stopped" (:state s)) (response 409 {:error "Voice session is stopped. Start a new voice session to continue." :offers ["StartVoiceSession"]})
       (str/blank? (:transcript p)) (response 400 {:error "Speak or enter a nonempty transcript before sending."})
       :else (response 201 (voice/spoken! s (:transcript p)))))
(defn- barge [s]
 (if (= "stopped" (:state s)) (response 409 {:error "Voice session is stopped"})
  (do (try (voice/proxy! "/api/barge-in" {:voiceSessionId (:id s)}) (catch Exception _ nil))
      (db/exec! "UPDATE voice_sessions SET state='listening' WHERE id=?" (:id s))
      (response 200 {:ok true :state "listening" :ttsCancelled true}))))
(defn- update-session [owner id action p]
 (if-let [s (voice/session id owner)]
  (case action "turns" (spoken s p) "stop" (response 200 (voice/stop! s (:reason p))) "barge-in" (barge s) (response 404 {:error "Not found"}))
  (response 404 {:error "Voice session not found"})))
(defn handle [r owner p]
 (let [uri (:uri r) method (:request-method r)
       start (re-matches #"/api/conversations/([^/]+)/voice" uri)
       session (re-matches #"/api/voice/([^/]+)(?:/(turns|stop|barge-in))?" uri)]
  (cond (and start (= method :post)) (start-session owner (second start) p)
        (and session (= method :get) (nil? (nth session 2))) (read-session owner (second session))
        (and session (= method :post)) (update-session owner (second session) (nth session 2) p)
        :else nil)))
(defn offer [r p]
 (let [token (get-in r [:headers "x-voice-token"]) owner (auth/owner r)
       authorized (or (and owner (voice/session (:voiceSessionId p) owner)) (voice/consume-token! token))]
  (if-not authorized (response 401 {:error "Unauthenticated"})
   (try (response 200 (voice/proxy! "/api/offer" (select-keys p [:type :sdp :voiceSessionId])))
        (catch Exception _ (response 502 {:error "Voice sidecar unavailable"}))))))
(defn transcribe [r] (voice-proxy/transcribe r))
(defn speech [p] (voice-proxy/speech p))
(defn unauthenticated? [uri] (or (re-matches #"/api/(?:conversations/.*/voice|voice/.*)" uri) (str/starts-with? uri "/api/voice/")))
