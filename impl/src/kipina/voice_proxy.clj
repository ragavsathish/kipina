(ns kipina.voice-proxy
  (:require [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.io ByteArrayOutputStream InputStream]
           [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.time Duration]))

(def ^:private max-audio-bytes (+ (* 4 1024 1024) 65536))
(def ^:private max-tts-chars 2000)

(defn- json-resp [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string value)})

(defn- sidecar-url [path]
  (let [base (or (not-empty (System/getenv "KIPINA_VOICE_SIDECAR_URL"))
                 "http://127.0.0.1:18940")]
    (str (str/replace base #"/+$" "") path)))

(defn- sidecar-request [path content-type body-bytes]
  (let [token (System/getenv "KIPINA_VOICE_SIDECAR_TOKEN")
        builder (-> (HttpRequest/newBuilder (URI/create (sidecar-url path)))
                    (.timeout (Duration/ofSeconds 60))
                    (.header "Content-Type" content-type)
                    (.POST (HttpRequest$BodyPublishers/ofByteArray body-bytes)))]
    (when (and token (not (str/blank? token)))
      (.header builder "X-Voice-Sidecar-Token" token))
    (.build builder)))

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
                   (.connectTimeout (Duration/ofSeconds 5))
                   (.build))]
    (.send client req (HttpResponse$BodyHandlers/ofByteArray))))

(defn- passthrough-error [status body-bytes fallback-msg provider]
  (if (#{400 413} status)
    {:status status
     :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
     :body (String. ^bytes body-bytes "UTF-8")}
    (json-resp 503 {:error fallback-msg :provider provider})))

(defn transcribe [req]
  (let [raw (read-bounded (:body req) max-audio-bytes)
        ct (or (get-in req [:headers "content-type"]) "audio/wav")
        unavailable "Parakeet transcription broker is unavailable; no fallback is configured."]
    (cond
      (= raw :too-large) (json-resp 413 {:error "Audio payload exceeds 4 MiB limit."})
      (zero? (alength ^bytes raw)) (json-resp 400 {:error "Audio payload is required."})
      :else
      (try
        (let [res (send-bytes (sidecar-request "/api/transcribe" ct raw))
              st (.statusCode res)
              b (.body res)]
          (if (= 200 st)
            {:status 200
             :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
             :body (String. ^bytes b "UTF-8")}
            (passthrough-error st b unavailable "parakeet")))
        (catch Exception _
          (json-resp 503 {:error unavailable :provider "parakeet"}))))))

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
              res (send-bytes (sidecar-request "/api/speech" "application/json" body))
              st (.statusCode res)
              b (.body res)]
          (if (= 200 st)
            {:status 200
             :headers {"Content-Type" "audio/wav" "Cache-Control" "no-store"}
             :body b}
            (passthrough-error st b unavailable "kokoro")))
        (catch Exception _
          (json-resp 503 {:error unavailable :provider "kokoro"}))))))
