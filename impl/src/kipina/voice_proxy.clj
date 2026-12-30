(ns kipina.voice-proxy
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.http :as http])
  (:import [java.net.http HttpRequest$BodyPublishers]
           [java.nio.charset StandardCharsets]))

(def ^:private max-audio-bytes (+ (* 4 1024 1024) 65536))
(def ^:private max-tts-chars 2000)
(def supported-filters #{"voxlock" "rnnoise"})
(def supported-filter-list ["voxlock" "rnnoise"])
(def default-filter "voxlock")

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

(defn- auth-headers [extra]
  (cond-> (or extra {})
    (http/blank->nil (env-sidecar-token))
    (assoc "X-Voice-Sidecar-Token" (env-sidecar-token))))

(defn- sidecar-get [path]
  (http/send-bytes!
   (http/build-request {:method "GET"
                        :url (sidecar-url path)
                        :headers (auth-headers nil)
                        :body-publisher (HttpRequest$BodyPublishers/noBody)
                        :timeout-secs 5})))

(defn- sidecar-post [path content-type body-bytes extra-headers]
  (let [hdrs (auth-headers (assoc (or extra-headers {}) "Content-Type" content-type))]
    (http/send-bytes!
     (http/build-request {:method "POST"
                          :url (sidecar-url path)
                          :headers hdrs
                          :body-publisher (HttpRequest$BodyPublishers/ofByteArray body-bytes)
                          :timeout-secs 60}))))

(defn- unavailable-features []
  (http/json-response 503 {:error "Voice audio service is unavailable. Check that the local voice service is running and inspect GET /api/voice/features."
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
    (let [res (sidecar-get "/api/features")]
      (if (= 200 (.statusCode res))
        (http/json-response 200 (sanitize-features (or (http/parse-json-bytes (.body res)) {})))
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
                    (if audio-filter "filter runtime unavailable" "voice audio service unavailable"))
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
      (let [af (:audioFilter (http/parse-json-map (:body res)))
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

(defn- requested-transcribe-filter [req]
  (normalize-filter
   (or (http/header-ci (:headers req) "x-voice-input-filter")
       (http/query-param req "inputFilter"))))

(defn requested-voice-session-id [req]
  (http/blank->nil
   (or (http/header-ci (:headers req) "x-voice-session-id")
       (http/query-param req "voiceSessionId"))))

(defn- sanitize-error-body [parsed]
  (cond-> parsed
    (contains? parsed :reason)
    (assoc :reason (or (clean-reason (:reason parsed)) "filter runtime unavailable"))))

(defn- passthrough-error [status body-bytes fallback-msg provider]
  (if-let [parsed (and (#{400 413 503} status)
                       (http/parse-json-bytes body-bytes))]
    (http/json-response status (sanitize-error-body parsed))
    (http/json-response 503 {:error fallback-msg :provider provider})))

(defn- forward-transcribe [raw ct filter-name unavailable]
  (try
    (let [extra (when filter-name {"X-Voice-Input-Filter" filter-name})
          res (sidecar-post "/api/transcribe" ct raw extra)
          st (.statusCode res)
          b (.body res)]
      (if (= 200 st)
        (http/raw-json-response 200 b)
        (passthrough-error st b unavailable "parakeet")))
    (catch Exception _
      (http/json-response 503 {:error unavailable :provider "parakeet"}))))

(defn transcribe [req]
  (let [filter-name (requested-transcribe-filter req)
        raw (http/read-body-bytes req max-audio-bytes)
        ct (or (http/header-ci (:headers req) "content-type") "audio/wav")
        unavailable "Parakeet transcription service is unavailable; no fallback is configured. Check that the local voice service is running and inspect GET /api/voice/features."]
    (cond
      (and filter-name (not (contains? supported-filters filter-name)))
      (http/json-response 400 {:error (:error (unsupported-filter-error filter-name)) :provider "parakeet"})
      (= raw :too-large) (http/json-response 413 {:error "Audio payload exceeds 4 MiB limit."})
      (zero? (alength ^bytes raw)) (http/json-response 400 {:error "Audio payload is required."})
      :else (forward-transcribe raw ct filter-name unavailable))))

(defn speech [payload]
  (let [text (str/trim (str (or (:input payload) "")))
        unavailable "Kokoro speech service is unavailable. Check that the local voice service is running and inspect GET /api/voice/features."]
    (cond
      (str/blank? text) (http/json-response 400 {:error "Speech input is required."})
      (> (count text) max-tts-chars) (http/json-response 400 {:error "Speech input exceeds 2000 characters."})
      :else
      (try
        (let [body (.getBytes (json/generate-string
                               {:input text
                                :voice (or (:voice payload) "alloy")
                                :speed (or (:speed payload) 1.0)}) StandardCharsets/UTF_8)
              res (sidecar-post "/api/speech" "application/json" body nil)
              st (.statusCode res)
              b (.body res)]
          (if (= 200 st)
            {:status 200
             :headers {"Content-Type" "audio/wav" "Cache-Control" "no-store"}
             :body b}
            (passthrough-error st b unavailable "kokoro")))
        (catch Exception _
          (http/json-response 503 {:error unavailable :provider "kokoro"}))))))
