(ns kipina.voice
  (:require [kipina.db :as db] [clojure.string :as str] [cheshire.core :as json] [clojure.java.io :as io])
  (:import [java.util UUID] [java.net URI] [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]))
(def allowed ["read" "grep" "find" "ls"])
(defonce tokens (atom #{}))
(defn contexts [] (into {} (keep (fn [entry] (let [[k v] (str/split entry #"=" 2)] (when (and k v) [k v]))) (str/split (or (System/getenv "KIPINA_VOICE_CONTEXTS") "") #","))))
(defn start! [owner conversation context]
  (let [id (str (UUID/randomUUID)) token (str (UUID/randomUUID))]
    (db/exec! "INSERT INTO voice_sessions(id,owner,conversation_id,context_id,state,offer_token) VALUES(?,?,?,?,?,?)" id owner conversation context "listening" token)
    (swap! tokens conj token)
    {:id id :voiceSessionId id :conversationId conversation :contextId context :state "listening" :offerToken token :allowedTools allowed}))
(defn session [id owner] (first (db/query "SELECT id,owner,conversation_id,context_id,state,stop_reason FROM voice_sessions WHERE id=? AND owner=?" id owner)))
(defn private-overrides? [p] (some #(contains? p %) [:repoRoot :repo_root :cwd :tools]))
(defn files-for [context transcript]
  (if-let [root (get (contexts) context)]
    (let [needle (first (remove str/blank? (str/split (str/lower-case transcript) #"[^a-z0-9]+")))
          files (->> (file-seq (io/file root)) (filter #(.isFile %)) (filter #(try (str/includes? (str/lower-case (slurp %)) (or needle "")) (catch Exception _ false))) (take 3) (mapv #(-> (.toPath (io/file root)) (.relativize (.toPath %)) str)))]
      (if (seq files) files (->> (file-seq (io/file root)) (filter #(.isFile %)) (take 3) (mapv #(str (.getName %)))))) []))
(defn spoken! [vs transcript]
  (let [id (:id vs) conversation (:conversation_id vs) text (str/trim (or transcript ""))]
    (db/exec! "INSERT INTO turns(conversation_id,role,content,modality) VALUES(?,?,?,?)" conversation "owner" text "voice")
    (let [files (files-for (:context_id vs) text) reply (if (seq files) (str "I found relevant information in " (str/join ", " files) ".") (str "I recorded your message: " (subs text 0 (min 450 (count text)))))]
      (db/exec! "INSERT INTO turns(conversation_id,role,content,modality) VALUES(?,?,?,?)" conversation "assistant" reply "voice")
      {:voiceSessionId id :conversationId conversation :transcript text :reply reply :filesUsed files :allowedTools allowed})))
(defn stop! [vs reason]
  (db/exec! "UPDATE voice_sessions SET state='stopped',stop_reason=? WHERE id=?" reason (:id vs))
  {:ok true :voiceSessionId (:id vs) :state "stopped"})
(defn consume-token! [token]
  (let [found (atom false)] (swap! tokens (fn [set] (if (contains? set token) (do (reset! found true) (disj set token)) set))) @found))
(defn proxy! [path payload]
  (let [base (or (not-empty (System/getenv "KIPINA_VOICE_SIDECAR_URL")) "http://127.0.0.1:18940")
        url (str (str/replace base #"/+$" "") path)
        token (System/getenv "KIPINA_VOICE_SIDECAR_TOKEN")
        builder (-> (HttpRequest/newBuilder (URI/create url)) (.header "Content-Type" "application/json") (.POST (HttpRequest$BodyPublishers/ofString (json/generate-string payload))))]
    (when (and token (not (str/blank? token))) (.header builder "X-Voice-Sidecar-Token" token))
    (let [response (.send (HttpClient/newHttpClient) (.build builder) (HttpResponse$BodyHandlers/ofString))]
      (json/parse-string (.body response) true))))
