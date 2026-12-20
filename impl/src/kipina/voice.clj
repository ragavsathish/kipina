(ns kipina.voice
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kipina.agent :as agent]
            [kipina.db :as db]
            [kipina.mattermost :as mattermost])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.util UUID]))

(def allowed ["read" "grep" "find" "ls"])
(def default-filter "voxlock")
(def max-diagnostics 5)
(defonce tokens (atom #{}))
(defonce session-metrics (atom {}))

(defn contexts []
  (into {}
        (keep (fn [entry]
                (let [[k v] (str/split entry #"=" 2)]
                  (when (and (not (str/blank? k)) (not (str/blank? v)))
                    [k v])))
              (str/split (or (System/getenv "KIPINA_VOICE_CONTEXTS") "") #","))))

(defn start!
  ([owner conversation context]
   (start! owner conversation context default-filter))
  ([owner conversation context input-filter]
   (let [id (str (UUID/randomUUID))
         token (str (UUID/randomUUID))
         chosen (or (not-empty input-filter) default-filter)
         started-at (System/currentTimeMillis)]
     (db/exec!
      "INSERT INTO voice_sessions(id,owner,conversation_id,context_id,input_filter,started_at_ms,state,offer_token) VALUES(?,?,?,?,?,?,?,?)"
      id owner conversation context chosen started-at "listening" token)
     (swap! tokens conj token)
     {:id id
      :voiceSessionId id
      :conversationId conversation
      :contextId context
      :inputFilter chosen
      :state "listening"
      :offerToken token
      :allowedTools allowed})))

(defn session [id owner]
  (first (db/query
          "SELECT id,owner,conversation_id,context_id,input_filter,started_at_ms,state,stop_reason FROM voice_sessions WHERE id=? AND owner=?"
          id owner)))

(defn session-input-filter [id token]
  (let [row (or (when (not (str/blank? id))
                  (first (db/query "SELECT input_filter FROM voice_sessions WHERE id=?" id)))
                (when (not (str/blank? token))
                  (first (db/query "SELECT input_filter FROM voice_sessions WHERE offer_token=?" token))))]
    (or (not-empty (:input_filter row)) default-filter)))

(defn private-overrides? [p]
  (some #(contains? p %) [:repoRoot :repo_root :cwd :tools]))

(defn- matches-needle? [file needle]
  (try
    (str/includes? (str/lower-case (slurp file)) (or needle ""))
    (catch Exception _ false)))

(defn files-for [context transcript]
  (if-let [root (get (contexts) context)]
    (let [root-file (io/file root)
          needle (first (remove str/blank? (str/split (str/lower-case transcript) #"[^a-z0-9]+")))
          all-files (filter #(.isFile %) (file-seq root-file))
          matched (->> all-files
                       (filter #(matches-needle? % needle))
                       (take 3)
                       (mapv #(str (.relativize (.toPath root-file) (.toPath %)))))]
      (if (seq matched)
        matched
        (->> all-files (take 3) (mapv #(str (.getName %))))))
    []))

(def ^:private max-history-turns 16)

(defn- persist-voice-turns! [conversation text reply]
  (db/exec! "INSERT INTO turns(conversation_id,role,content,modality) VALUES(?,?,?,?)"
            conversation "owner" text "voice")
  (db/exec! "INSERT INTO turns(conversation_id,role,content,modality) VALUES(?,?,?,?)"
            conversation "assistant" reply "voice"))

(defn- mirror-turn! [result]
  (mattermost/mirror-voice-turn! result)
  result)

(defn- offline-spoken! [vs text]
  (let [id (:id vs)
        conversation (:conversation_id vs)
        files (files-for (:context_id vs) text)
        reply (if (seq files)
                (str "I found relevant information in " (str/join ", " files) ".")
                (str "I recorded your message: " (subs text 0 (min 450 (count text)))))]
    (persist-voice-turns! conversation text reply)
    (mirror-turn!
     {:voiceSessionId id
      :conversationId conversation
      :transcript text
      :reply reply
      :filesUsed files
      :allowedTools allowed})))

(defn- agent-spoken! [vs text]
  (let [id (:id vs)
        conversation (:conversation_id vs)
        context-id (:context_id vs)
        history (db/recent-turns conversation max-history-turns)
        res (agent/reply! {:conversationId conversation
                           :modality "voice"
                           :history history
                           :message text
                           :contextId context-id})]
    (if-not (:ok res)
      res
      (let [files (if (seq (:filesUsed res))
                    (:filesUsed res)
                    (files-for context-id text))]
        (persist-voice-turns! conversation text (:reply res))
        (mirror-turn!
         {:voiceSessionId id
          :conversationId conversation
          :transcript text
          :reply (:reply res)
          :provider (:provider res)
          :model (:model res)
          :filesUsed files
          :allowedTools allowed})))))

(defn spoken! [vs transcript]
  (let [text (str/trim (or transcript ""))]
    (if (agent/configured?)
      (agent-spoken! vs text)
      (offline-spoken! vs text))))

(defn- safe-optional-nonneg-int [value]
  (when (and (number? value) (Double/isFinite (double value)) (not (neg? (double value))))
    (long (Math/floor (double value)))))

(defn- safe-nonneg-int [value]
  (or (safe-optional-nonneg-int value) 0))

(defn- safe-optional-double [value]
  (when (and (number? value) (Double/isFinite (double value)))
    (double value)))

(defn- sanitize-metrics [metrics]
  (when (map? metrics)
    (let [latency (safe-optional-double (:latencyMs metrics))
          suppression (safe-optional-double (:suppressionDb metrics))
          dropped (safe-optional-nonneg-int (:droppedChunks metrics))]
      (cond-> {}
        (some? latency) (assoc :latencyMs latency)
        (some? suppression) (assoc :suppressionDb suppression)
        (some? dropped) (assoc :droppedChunks dropped)))))

(defn record-session-metrics! [voice-session-id metrics]
  (when (not (str/blank? voice-session-id))
    (when-let [clean (not-empty (sanitize-metrics metrics))]
      (swap! session-metrics assoc voice-session-id clean))))

(defn active-session-id [owner]
  (when (not (str/blank? owner))
    (:id (first (db/query
                 "SELECT id FROM voice_sessions WHERE owner=? AND state='listening' ORDER BY started_at_ms DESC, rowid DESC LIMIT 1"
                 owner)))))

(defn resolve-metrics-session-id [owner requested-id]
  (cond
    (and (not (str/blank? requested-id)) (not (str/blank? owner)))
    (when-let [s (session requested-id owner)]
      (when (= "listening" (:state s))
        (:id s)))

    (not (str/blank? owner))
    (active-session-id owner)

    :else nil))

(defn- evict-old-diagnostics! [owner]
  (db/exec!
   "DELETE FROM audio_diagnostics WHERE owner=? AND id NOT IN (SELECT id FROM audio_diagnostics WHERE owner=? ORDER BY created_at DESC, rowid DESC LIMIT ?)"
   owner owner max-diagnostics))

(defn record-diagnostic! [vs duration-ms metrics]
  (let [owner (:owner vs)
        diag-id (str (UUID/randomUUID))
        chosen (or (not-empty (:input_filter vs)) default-filter)
        dropped (safe-nonneg-int (:droppedChunks metrics))
        latency (safe-optional-double (:latencyMs metrics))
        suppression (safe-optional-double (:suppressionDb metrics))
        now-ms (System/currentTimeMillis)]
    (db/exec!
     "INSERT INTO audio_diagnostics(id,owner,voice_session_id,input_filter,duration_ms,dropped_chunks,latency_ms,suppression_db,created_at) VALUES(?,?,?,?,?,?,?,?,?)"
     diag-id owner (:id vs) chosen duration-ms dropped latency suppression now-ms)
    (evict-old-diagnostics! owner)))

(defn- format-diagnostic [row]
  {:id (:id row)
   :voiceSessionId (:voice_session_id row)
   :inputFilter (:input_filter row)
   :durationMs (:duration_ms row)
   :droppedChunks (:dropped_chunks row)
   :latencyMs (:latency_ms row)
   :suppressionDb (:suppression_db row)
   :createdAt (:created_at row)})

(defn list-diagnostics [owner]
  (mapv format-diagnostic
        (db/query
         "SELECT id,voice_session_id,input_filter,duration_ms,dropped_chunks,latency_ms,suppression_db,created_at FROM audio_diagnostics WHERE owner=? ORDER BY created_at DESC, rowid DESC LIMIT ?"
         owner max-diagnostics)))

(defn stop!
  ([vs reason] (stop! vs reason nil))
  ([vs reason metrics]
   (let [id (:id vs)
         now-ms (System/currentTimeMillis)
         started (long (or (:started_at_ms vs) now-ms))
         duration-ms (max 0 (- now-ms started))
         chosen (or (not-empty (:input_filter vs)) default-filter)
         merged (merge (get @session-metrics id) (sanitize-metrics metrics))]
     (db/exec! "UPDATE voice_sessions SET state='stopped',stop_reason=? WHERE id=?"
               reason id)
     (record-diagnostic! vs duration-ms merged)
     (swap! session-metrics dissoc id)
     {:ok true
      :voiceSessionId id
      :state "stopped"
      :inputFilter chosen
      :durationMs duration-ms})))

(defn consume-token! [token]
  (when (and token (not (str/blank? token)))
    (let [found (atom false)]
      (swap! tokens (fn [current]
                      (if (contains? current token)
                        (do (reset! found true) (disj current token))
                        current)))
      @found)))

(defn proxy-response! [path payload]
  (let [base (or (not-empty (System/getenv "KIPINA_VOICE_SIDECAR_URL"))
                 "http://127.0.0.1:18940")
        url (str (str/replace base #"/+$" "") path)
        token (System/getenv "KIPINA_VOICE_SIDECAR_TOKEN")
        builder (-> (HttpRequest/newBuilder (URI/create url))
                    (.header "Content-Type" "application/json")
                    (.POST (HttpRequest$BodyPublishers/ofString (json/generate-string payload))))]
    (when (and token (not (str/blank? token)))
      (.header builder "X-Voice-Sidecar-Token" token))
    (let [client (-> (HttpClient/newBuilder)
                     (.version HttpClient$Version/HTTP_1_1)
                     (.build))
          res (.send client (.build builder) (HttpResponse$BodyHandlers/ofString))]
      {:status (.statusCode res)
       :body (json/parse-string (.body res) true)})))

(defn proxy! [path payload]
  (:body (proxy-response! path payload)))
