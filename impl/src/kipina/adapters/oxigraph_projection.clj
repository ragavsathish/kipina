(ns kipina.adapters.oxigraph-projection
  "Optional W3C SPARQL 1.1 HTTP projection adapter for Bounded Context #5
   (Oxigraph 0.5 sidecar, Spike T12 + ADR-009). Zero extra JVM dependencies:
   uses JDK 21 java.net.http.HttpClient."
  (:require [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.time Duration]))

(def ^:private client
  (-> (HttpClient/newBuilder)
      (.connectTimeout (Duration/ofSeconds 5))
      (.build)))

(defn configured-url []
  (let [u (str/trim (str (or (System/getenv "KIPINA_OXIGRAPH_URL") "")))]
    (when-not (str/blank? u)
      (str/replace u #"/+$" ""))))

(defn sync-nquads!
  "Push W3C N-Quads to an Oxigraph Graph Store endpoint (`POST /store`).
   Returns {:ok true :status code} or {:ok false :status code :body ...}."
  [base-url nquads-str]
  (let [req (-> (HttpRequest/newBuilder (URI/create (str base-url "/store")))
                (.timeout (Duration/ofSeconds 10))
                (.header "Content-Type" "application/n-quads")
                (.POST (HttpRequest$BodyPublishers/ofString (or nquads-str "")))
                (.build))
        resp (.send client req (HttpResponse$BodyHandlers/ofString))
        code (.statusCode resp)]
    {:ok (<= 200 code 299)
     :status code
     :body (.body resp)}))

(defn sparql-query
  "Execute a W3C SPARQL 1.1 SELECT query against Oxigraph (`POST /query`).
   Returns vector of simplified binding maps."
  [base-url query-str]
  (let [req (-> (HttpRequest/newBuilder (URI/create (str base-url "/query")))
                (.timeout (Duration/ofSeconds 10))
                (.header "Content-Type" "application/sparql-query")
                (.header "Accept" "application/sparql-results+json")
                (.POST (HttpRequest$BodyPublishers/ofString query-str))
                (.build))
        resp (.send client req (HttpResponse$BodyHandlers/ofString))
        code (.statusCode resp)]
    (if (<= 200 code 299)
      (let [parsed (json/parse-string (.body resp) true)]
        (mapv (fn [binding]
                (into {} (map (fn [[k v]] [k (:value v)]) binding)))
              (get-in parsed [:results :bindings])))
      (throw (ex-info "Oxigraph SPARQL query failed" {:status code :body (.body resp)})))))
