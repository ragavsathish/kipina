(ns kipina.semantic-vocab-test
  "Verifies ADR-009 W3C open-standard vocabulary export (JSON-LD 1.1 & N-Quads)
   for Bounded Context #5 (Digital Twin & Attribution), zero custom predicates,
   strict owner isolation, and optional live Oxigraph 0.5 SPARQL round-trip."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.adapters.oxigraph-projection :as ox]
            [kipina.db :as db]
            [kipina.http :as http]
            [kipina.service.digital-twin :as twin])
  (:import [java.net ServerSocket]
           [java.nio.file Files]))

(def ^:private allowed-predicate-prefixes
  ["http://www.w3.org/1999/02/22-rdf-syntax-ns#"
   "http://www.w3.org/ns/prov#"
   "https://schema.org/"
   "http://www.w3.org/2004/02/skos/core#"
   "http://purl.org/dc/terms/"])

(defn- std-predicate? [pred-iri]
  (and (string? pred-iri)
       (some #(str/starts-with? pred-iri %) allowed-predicate-prefixes)))

(defn- req
  ([handler method uri owner] (req handler method uri owner nil))
  ([handler method uri owner query-string]
   (handler {:request-method method
             :uri uri
             :query-string query-string
             :remote-addr "127.0.0.1"
             :headers {"tailscale-user-login" owner}})))

(deftest open-standard-jsonld-and-nquads-export-test
  (let [db-path (str "/tmp/kipina-vocab-" (random-uuid) ".db")
        ds (db/make-datasource db-path)
        handler (http/handler ds)]
    (try
      (db/init-schema! ds)
      (let [n1 (:note (twin/capture-note! ds "alice"
                                          {:title "Architecture v1"
                                           :summary "Start with simple monolith"
                                           :topics ["architecture" "clojure"]}))
            _ (twin/approve-note! ds "alice" (:id n1))
            _ (twin/attribute-source! ds "alice" (:id n1)
                                     {:person "Rich Hickey"
                                      :source "Simple Made Easy"
                                      :url "https://youtu.be/rI8tNMsozo0"})
            sup (twin/supersede-note! ds "alice" (:id n1)
                                      {:title "Architecture v2"
                                       :summary "Modular Monolith + Grain + Oxigraph"
                                       :topics ["architecture" "semantic-web"]})
            n2 (:note sup)
            _ (twin/attribute-source! ds "alice" (:id n2)
                                     {:person "Simon Brown"
                                      :source "C4 Model"
                                      :url "https://c4model.com"})
            ;; Bob's private note must never leak into Alice's export
            _bob (twin/capture-note! ds "bob" {:summary "Bob top secret"})]

        (testing "GET /api/knowledge/export?format=jsonld emits valid W3C JSON-LD 1.1"
          (let [resp (req handler :get "/api/knowledge/export" "alice" "format=jsonld")
                body (json/parse-string (:body resp))]
            (is (= 200 (:status resp)))
            (is (str/includes? (get-in resp [:headers "Content-Type"]) "application/ld+json"))
            (is (= "http://www.w3.org/ns/prov#" (get-in body ["@context" "prov"])))
            (is (= "https://schema.org/" (get-in body ["@context" "schema"])))
            (is (= "http://www.w3.org/2004/02/skos/core#" (get-in body ["@context" "skos"])))
            (is (= 2 (count (get body "@graph"))))
            (let [summaries (set (map #(get % "summary") (get body "@graph")))]
              (is (contains? summaries "Start with simple monolith"))
              (is (contains? summaries "Modular Monolith + Grain + Oxigraph"))
              (is (not (contains? summaries "Bob top secret"))))
            (let [v2 (first (filter #(= "Architecture v2" (get % "title")) (get body "@graph")))]
              (is (some? (get v2 "revisionOf")))
              (is (= "Simon Brown" (get-in v2 ["attributedTo" 0 "name"]))))))

        (testing "GET /api/knowledge/export?format=nquads uses 100% open-standard predicates (0 custom)"
          (let [resp (req handler :get "/api/knowledge/export" "alice" "format=nquads")
                nq (:body resp)
                lines (remove str/blank? (str/split-lines nq))
                preds (mapv (fn [ln]
                              (second (re-find #"^<[^>]+>\s+<([^>]+)>" ln)))
                            lines)]
            (is (= 200 (:status resp)))
            (is (str/includes? (get-in resp [:headers "Content-Type"]) "application/n-quads"))
            (is (>= (count lines) 20))
            (is (not (str/includes? nq "Bob top secret")))
            (is (every? #(and (some? %) (std-predicate? %)) preds)
                (str "Found non-standard predicate in: " (remove std-predicate? preds)))

            ;; Optional live Oxigraph 0.5 SPARQL round-trip when oxigraph binary is available
            (let [ox-path (first (filter #(.exists (io/file %))
                                         [(str (System/getenv "HOME") "/.local/bin/oxigraph")
                                          "/usr/local/bin/oxigraph"
                                          "/usr/bin/oxigraph"]))]
              (when ox-path
                (let [port (with-open [ss (ServerSocket. 0)] (.getLocalPort ss))
                      tmp-dir (.toFile (Files/createTempDirectory
                                        "kipina-ox-test-"
                                        (make-array java.nio.file.attribute.FileAttribute 0)))
                      pb (ProcessBuilder. ^java.util.List [ox-path "serve"
                                                            "--bind" (str "127.0.0.1:" port)
                                                            "--location" (.getAbsolutePath tmp-dir)])
                      proc (.start pb)
                      base-url (str "http://127.0.0.1:" port)]
                  (try
                    ;; Wait for Oxigraph HTTP readiness
                    (loop [tries 0]
                      (let [ready? (try
                                     (ox/sparql-query base-url "SELECT ?s WHERE { ?s ?p ?o } LIMIT 1")
                                     true
                                     (catch Exception _ false))]
                        (when (and (not ready?) (< tries 50))
                          (Thread/sleep 50)
                          (recur (inc tries)))))
                    (let [sync-res (ox/sync-nquads! base-url nq)]
                      (is (:ok sync-res) (str "Oxigraph sync failed: " sync-res)))
                    ;; Multi-hop PROV-O revision + attribution query across exported N-Quads
                    (let [rows (ox/sparql-query
                                base-url
                                "PREFIX prov: <http://www.w3.org/ns/prov#>
                                 PREFIX schema: <https://schema.org/>
                                 SELECT DISTINCT ?name ?url WHERE {
                                   ?b2 prov:wasRevisionOf+ ?b1 .
                                   GRAPH ?b1 { ?n prov:wasAttributedTo ?p . }
                                   ?p schema:name ?name ; schema:url ?url .
                                 }")]
                      (is (= #{"Rich Hickey"} (set (map :name rows))))
                      (is (= #{"https://youtu.be/rI8tNMsozo0"} (set (map :url rows)))))
                    (finally
                      (.destroyForcibly proc)
                      (.waitFor proc)
                      (doseq [f (reverse (file-seq tmp-dir))]
                        (.delete f)))))))))

        (testing "Invalid format returns 400"
          (let [resp (req handler :get "/api/knowledge/export" "alice" "format=xml")]
            (is (= 400 (:status resp))))))
      (finally
        (doseq [suf ["" "-wal" "-shm"]]
          (let [f (io/file (str db-path suf))]
            (when (.exists f) (.delete f))))))))
