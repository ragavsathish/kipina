(ns kipina.voice-proxy
  (:require [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.io ByteArrayOutputStream InputStream]
           [java.net URI URLDecoder]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.time Duration]))

(def ^:private max-audio-bytes (+ (* 4 1024 1024) 65536))
(def ^:private max-tts-chars 2000)
(def supported-filters #{"voxlock" "rnnoise"})
(def supported-filter-list ["voxlock" "rnnoise"])
(def default-filter "voxlock")

(defn- json-resp [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string value)})

(defn- raw-json-resp [status body-bytes]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (String. ^bytes body-bytes "UTF-8")})

(def ^:dynamic *sidecar-url* nil)
(def ^:dynamic *sidecar-token* nil)

(defn- env-sidecar-url []
  (or *sidecar-url* (System/getenv "KIPINA_VOICE_SIDECAR_URL")))

(defn- env-sidecar-token []
  (or *sidecar-token* (System/getenv "KIPINA_VOICE_SIDECAR_TOKEN")))

(defn- sidecar-configured? []
  (not (str/blank? (env-sidecar-url))))

(defn sidecar-base-url []
  (let [base (or (not-empty (env-sidecar-url))
                 "http://127.0.0.1:18940")]
    (str/replace base #"/+$" "")))

(defn sidecar-token []
  (not-empty (env-sidecar-token)))

(defn- sidecar-url [path]
  (str (sidecar-base-url) path))

(defn- apply-auth-header [builder]
  (let [token (env-sidecar-token)]
    (when (and token (not (str/blank? token)))
      (.header builder "X-Voice-Sidecar-Token" token))
    builder))

(defn- sidecar-get-request [path]
  (let [builder (-> (HttpRequest/newBuilder (URI/create (sidecar-url path)))
                    (.timeout (Duration/ofSeconds 5))
                    (.GET))]
    (.build (apply-auth-header builder))))

(defn- sidecar-post-request [path content-type body-bytes extra-headers]
  (let [builder (-> (HttpRequest/newBuilder (URI/create (sidecar-url path)))
                    (.timeout (Duration/ofSeconds 60))
                    (.header "Content-Type" content-type)
                    (.POST (HttpRequest$BodyPublishers/ofByteArray body-bytes)))]
    (doseq [[k v] extra-headers
            :when (and k v (not (str/blank? (str v))))]
      (.header builder (str k) (str v)))
    (.build (apply-auth-header builder))))

(defn- read-loop [^InputStream stream limit]
  (let [buf (byte-array 8192)
        out (ByteArrayOutputStream.)]
    (loop [total 0]
      (let [n (.read stream buf)]
        (cond
          (neg? n) (.toByteArray out)
          (> (+ total n) limit) :too-large
          :else (do (.write out buf 0 n) (recur (+ total n))))))))

(defn- read-bounded [stream limit]
  (if stream (read-loop stream limit) (byte-array 0)))

(defn- send-bytes [req]
  (let [client (-> (HttpClient/newBuilder)
                   (.version HttpClient$Version/HTTP_1_1)
                   (.connectTimeout (Duration/ofSeconds 5))
                   (.build))]
    (.send client req (HttpResponse$BodyHandlers/ofByteArray))))

(defn- unavailable-features []
  (json-resp 503 {:error "Voice sidecar is unavailable."
                  :audioFilter {:name default-filter
                                :ready false
                                :supported supported-filter-list}}))

(defn- sanitize-readiness [readiness]
  (when (map? readiness)
    (reduce (fn [acc k]
              (if (contains? readiness k)
                (assoc acc k (boolean (get readiness k)))
                acc))
            {}
            [:voxlock :rnnoise])))

(defn- safe-reason-text? [v]
  (and (string? v)
       (not (str/blank? v))
       (not (str/includes? v "/"))
       (not (str/includes? v "\\"))))

(defn- clean-reason [v]
  (when (safe-reason-text? v)
    (subs v 0 (min 160 (count v)))))

(defn- sanitize-reasons [reasons]
  (when (map? reasons)
    (reduce (fn [acc k]
              (if-let [clean (clean-reason (get reasons k))]
                (assoc acc k clean)
                acc))
            {}
            [:voxlock :rnnoise])))

(defn- sanitize-features [parsed]
  (let [af (:audioFilter parsed)
        safe-readiness (sanitize-readiness (:readiness af))
        safe-reasons (sanitize-reasons (:reasons af))]
    {:audioLocalOnly (boolean (get parsed :audioLocalOnly true))
     :sttProvider (or (:sttProvider parsed) "parakeet")
     :whisperFallbackEnabled (boolean (get parsed :whisperFallbackEnabled false))
     :audioFilter (cond-> {:name (or (:name af) default-filter)
                           :ready (boolean (:ready af))
                           :supported (if (sequential? (:supported af))
                                        (vec (filter supported-filters (:supported af)))
                                        supported-filter-list)}
                    safe-readiness (assoc :readiness safe-readiness)
                    safe-reasons (assoc :reasons safe-reasons))}))

(defn features []
  (try
    (let [res (send-bytes (sidecar-get-request "/api/features"))
          st (.statusCode res)]
      (if (= 200 st)
        (let [parsed (json/parse-string (String. ^bytes (.body res) "UTF-8") true)]
          (json-resp 200 (sanitize-features parsed)))
        (unavailable-features)))
    (catch Exception _
      (unavailable-features))))

(defn- normalize-filter [value]
  (some-> value str str/trim str/lower-case not-empty))

(defn- unsupported-filter-error [filter-name]
  {:ok false
   :status 400
   :error (str "Input filter " filter-name " is not supported; choose voxlock or rnnoise.")})

(defn- filter-ready? [audio-filter target]
  (let [explicit (get-in audio-filter [:readiness (keyword target)])]
    (cond
      (some? explicit) (boolean explicit)
      (= target (:name audio-filter)) (boolean (:ready audio-filter))
      :else true)))

(defn- ready-alternatives [audio-filter exclude]
  (if (map? audio-filter)
    (vec (for [f supported-filter-list
               :when (and (not= f exclude)
                          (filter-ready? audio-filter f))]
           f))
    []))

(defn- unready-filter-error
  ([filter-name] (unready-filter-error filter-name nil))
  ([filter-name audio-filter]
   (let [reason (or (clean-reason (get-in audio-filter [:reasons (keyword filter-name)]))
                    (if audio-filter "filter runtime unavailable" "voice sidecar unavailable"))
         alts (ready-alternatives audio-filter filter-name)
         alt-hint (if (seq alts)
                    (str "Retry with ready filter " (str/join " or " alts))
                    "Check host filter installation")]
     {:ok false
      :status 503
      :error (str "Selected input filter " filter-name " is not ready (" reason "). "
                  alt-hint " or configure a valid 3-second mono 16kHz voice sample/model "
                  "and inspect GET /api/voice/features.")
      :reason reason
      :readyAlternatives alts
      :offers ["StartVoiceSession" "ReadVoiceDiagnostics"]})))

(defn- check-sidecar-readiness [requested]
  (let [res (features)]
    (if (not= 200 (:status res))
      (unready-filter-error (or requested default-filter))
      (let [af (:audioFilter (json/parse-string (:body res) true))
            target (or requested (normalize-filter (:name af)) default-filter)]
        (cond
          (not (contains? supported-filters target)) (unsupported-filter-error target)
          (not (filter-ready? af target)) (unready-filter-error target af)
          :else {:ok true :filter target})))))

(defn validate-input-filter
  ([requested] (validate-input-filter requested (sidecar-configured?)))
  ([requested check-sidecar?]
   (let [clean (normalize-filter requested)]
     (cond
       (and clean (not (contains? supported-filters clean))) (unsupported-filter-error clean)
       check-sidecar? (check-sidecar-readiness clean)
       :else {:ok true :filter (or clean default-filter)}))))

(defn header-ci [headers target-lower]
  (some (fn [[k v]]
          (when (= target-lower (str/lower-case (name k)))
            v))
        headers))

(defn query-param [req param-name]
  (or (get-in req [:query-params param-name])
      (get-in req [:query-params (keyword param-name)])
      (some (fn [part]
              (let [[k v] (str/split part #"=" 2)]
                (when (and k (= param-name (URLDecoder/decode k "UTF-8")))
                  (URLDecoder/decode (or v "") "UTF-8"))))
            (str/split (or (:query-string req) "") #"&"))))

(defn- requested-transcribe-filter [req]
  (normalize-filter
   (or (header-ci (:headers req) "x-voice-input-filter")
       (query-param req "inputFilter"))))

(defn requested-voice-session-id [req]
  (some-> (or (header-ci (:headers req) "x-voice-session-id")
              (query-param req "voiceSessionId"))
          str
          str/trim
          not-empty))

(defn- parse-json-object [body-bytes]
  (try
    (let [parsed (json/parse-string (String. ^bytes body-bytes "UTF-8") true)]
      (when (map? parsed) parsed))
    (catch Exception _ nil)))

(defn- sanitize-error-body [parsed]
  (cond-> parsed
    (contains? parsed :reason)
    (assoc :reason (or (clean-reason (:reason parsed)) "filter runtime unavailable"))))

(defn- passthrough-error [status body-bytes fallback-msg provider]
  (if-let [parsed (and (#{400 413 503} status)
                       (pos? (alength ^bytes body-bytes))
                       (parse-json-object body-bytes))]
    (json-resp status (sanitize-error-body parsed))
    (json-resp 503 {:error fallback-msg :provider provider})))

(defn- forward-transcribe [raw ct filter-name unavailable]
  (try
    (let [extra (when filter-name {"X-Voice-Input-Filter" filter-name})
          res (send-bytes (sidecar-post-request "/api/transcribe" ct raw extra))
          st (.statusCode res)
          b (.body res)]
      (if (= 200 st)
        (raw-json-resp 200 b)
        (passthrough-error st b unavailable "parakeet")))
    (catch Exception _
      (json-resp 503 {:error unavailable :provider "parakeet"}))))

(defn transcribe [req]
  (let [filter-name (requested-transcribe-filter req)
        raw (read-bounded (:body req) max-audio-bytes)
        ct (or (header-ci (:headers req) "content-type") "audio/wav")
        unavailable "Parakeet transcription broker is unavailable; no fallback is configured."]
    (cond
      (and filter-name (not (contains? supported-filters filter-name)))
      (json-resp 400 {:error (:error (unsupported-filter-error filter-name)) :provider "parakeet"})
      (= raw :too-large) (json-resp 413 {:error "Audio payload exceeds 4 MiB limit."})
      (zero? (alength ^bytes raw)) (json-resp 400 {:error "Audio payload is required."})
      :else (forward-transcribe raw ct filter-name unavailable))))

(defn speech [payload]
  (let [text (str/trim (str (or (:input payload) "")))
        unavailable "Kokoro speech broker is unavailable."]
    (cond
      (str/blank? text) (json-resp 400 {:error "Speech input is required."})
      (> (count text) max-tts-chars) (json-resp 400 {:error "Speech input exceeds 2000 characters."})
      :else
      (try
        (let [body (.getBytes (json/generate-string
                               {:input text
                                :voice (or (:voice payload) "alloy")
                                :speed (or (:speed payload) 1.0)}) "UTF-8")
              res (send-bytes (sidecar-post-request "/api/speech" "application/json" body nil))
              st (.statusCode res)
              b (.body res)]
          (if (= 200 st)
            {:status 200
             :headers {"Content-Type" "audio/wav" "Cache-Control" "no-store"}
             :body b}
            (passthrough-error st b unavailable "kokoro")))
        (catch Exception _
          (json-resp 503 {:error unavailable :provider "kokoro"}))))))
