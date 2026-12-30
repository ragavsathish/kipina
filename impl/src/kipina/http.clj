(ns kipina.http
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [ring.util.codec :as codec])
  (:import [java.io ByteArrayOutputStream InputStream]
           [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.time Duration]
           [javax.crypto Mac]
           [javax.crypto.spec SecretKeySpec]))

(def ^:private connect-timeout-secs 5)

(defonce ^HttpClient client
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.connectTimeout (Duration/ofSeconds connect-timeout-secs))
      (.build)))

(defn blank->nil [value]
  (some-> value str str/trim not-empty))

(defn json-response [status value]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string value)})

(defn raw-json-response [status ^bytes body-bytes]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (String. body-bytes StandardCharsets/UTF_8)})

(defn header-ci [headers target-lower]
  (some (fn [[k v]]
          (when (= target-lower (str/lower-case (name k)))
            (blank->nil v)))
        headers))

(defn- safe-url-decode [text]
  (try
    (or (codec/form-decode-str (or text "")) "")
    (catch Exception _ "")))

(defn parse-form-urlencoded [raw]
  (reduce (fn [acc part]
            (if (str/blank? part)
              acc
              (let [[k v] (str/split part #"=" 2)
                    decoded-key (blank->nil (safe-url-decode k))]
                (if decoded-key
                  (assoc acc (keyword decoded-key) (safe-url-decode v))
                  acc))))
          {}
          (str/split (or raw "") #"&")))

(defn parse-query-map [req]
  (if (seq (:query-params req))
    (into {} (map (fn [[k v]] [(keyword (name k)) v]) (:query-params req)))
    (parse-form-urlencoded (:query-string req))))

(defn query-param [req param-name]
  (or (get-in req [:query-params param-name])
      (get-in req [:query-params (keyword param-name)])
      (get (parse-query-map req) (keyword param-name))))

(defn- read-stream-bounded [^InputStream stream limit]
  (let [buf (byte-array 8192)
        out (ByteArrayOutputStream.)]
    (loop [total 0]
      (let [n (.read stream buf)]
        (cond
          (neg? n) (.toByteArray out)
          (> (+ total n) limit) :too-large
          :else (do (.write out buf 0 n) (recur (+ total n))))))))

(defn read-body-bytes
  ([req] (read-body-bytes req (* 4 1024 1024)))
  ([req limit]
   (let [raw (:raw-body req)
         body (:body req)]
     (cond
       (bytes? raw) raw
       (bytes? body) body
       (string? body) (.getBytes ^String body StandardCharsets/UTF_8)
       (instance? InputStream body) (read-stream-bounded body limit)
       :else (byte-array 0)))))

(defn read-body-string [req]
  (let [raw (:raw-body req)
        body (:body req)]
    (cond
      (bytes? raw) (String. ^bytes raw StandardCharsets/UTF_8)
      (string? body) body
      (bytes? body) (String. ^bytes body StandardCharsets/UTF_8)
      (instance? InputStream body) (slurp body)
      :else "")))

(defn parse-json-map [raw]
  (try
    (let [parsed (json/parse-string (or raw "") true)]
      (when (map? parsed) parsed))
    (catch Exception _ nil)))

(defn parse-json-bytes [^bytes body-bytes]
  (when (and body-bytes (pos? (alength body-bytes)))
    (parse-json-map (String. body-bytes StandardCharsets/UTF_8))))

(defn- safe-url-chars? [text]
  (not (re-find #"[\s\"'<>]" text)))

(defn sanitize-http-url [value]
  (when-let [trimmed (blank->nil value)]
    (when (safe-url-chars? trimmed)
      (try
        (let [uri (URI/create trimmed)
              scheme (some-> (.getScheme uri) str/lower-case)]
          (when (and (#{"http" "https"} scheme)
                     (not (str/blank? (.getHost uri))))
            trimmed))
        (catch Exception _ nil)))))

(defn constant-time-eq? [expected actual]
  (and (string? expected)
       (string? actual)
       (MessageDigest/isEqual (.getBytes ^String expected StandardCharsets/UTF_8)
                              (.getBytes ^String actual StandardCharsets/UTF_8))))

(defn- bytes->hex [^bytes data]
  (let [sb (StringBuilder. (* 2 (alength data)))]
    (doseq [b data]
      (.append sb (format "%02x" (bit-and b 0xff))))
    (.toString sb)))

(defn hmac-sha256-hex [secret ^bytes payload]
  (let [mac (Mac/getInstance "HmacSHA256")
        key-spec (SecretKeySpec. (.getBytes ^String secret StandardCharsets/UTF_8) "HmacSHA256")]
    (.init mac key-spec)
    (bytes->hex (.doFinal mac (or payload (byte-array 0))))))

(defn- apply-headers [builder headers]
  (doseq [[k v] headers
          :when (and k v (not (str/blank? (str v))))]
    (.header builder (str k) (str v)))
  builder)

(defn send-request! [^HttpRequest req]
  (.send client req (HttpResponse$BodyHandlers/ofString)))

(defn send-bytes! [^HttpRequest req]
  (.send client req (HttpResponse$BodyHandlers/ofByteArray)))

(defn build-request [{:keys [method url headers body-publisher timeout-secs]}]
  (-> (HttpRequest/newBuilder (URI/create url))
      (.timeout (Duration/ofSeconds (or timeout-secs 5)))
      (apply-headers headers)
      (.method method body-publisher)
      (.build)))

(defn send-json!
  ([opts]
   (let [{:keys [method url headers payload timeout-secs]} opts
         body-str (json/generate-string payload)
         hdrs (merge {"Content-Type" "application/json"} headers)
         req (build-request {:method method
                             :url url
                             :headers hdrs
                             :body-publisher (HttpRequest$BodyPublishers/ofString body-str)
                             :timeout-secs timeout-secs})
         res (send-request! req)]
     {:status (.statusCode res)
      :raw (.body res)
      :body (parse-json-map (.body res))})))

(defn get-json! [url headers timeout-secs]
  (let [req (build-request {:method "GET"
                            :url url
                            :headers headers
                            :body-publisher (HttpRequest$BodyPublishers/noBody)
                            :timeout-secs timeout-secs})
        res (send-request! req)]
    {:status (.statusCode res)
     :raw (.body res)
     :body (parse-json-map (.body res))}))

(defn post-json! [url headers payload timeout-secs]
  (send-json! {:method "POST"
               :url url
               :headers headers
               :payload payload
               :timeout-secs timeout-secs}))
