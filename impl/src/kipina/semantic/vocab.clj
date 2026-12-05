(ns kipina.semantic.vocab
  "Open-standard W3C semantic serialization for Bounded Context #5 (ADR-009).
   Maps Digital Twin notes, bi-temporal validity/system bounds (UR-06), topics,
   and human attributions (UR-07) strictly to W3C PROV-O, Schema.org, SKOS,
   and Dublin Core Terms — zero proprietary predicates."
  (:require [clojure.string :as str]))

(def jsonld-context
  {"prov" "http://www.w3.org/ns/prov#"
   "schema" "https://schema.org/"
   "skos" "http://www.w3.org/2004/02/skos/core#"
   "dcterms" "http://purl.org/dc/terms/"
   "xsd" "http://www.w3.org/2001/XMLSchema#"
   "KnowledgeNote" "schema:DigitalDocument"
   "AttributionGraph" "prov:Bundle"
   "Person" "prov:Person"
   "Topic" "skos:Concept"
   "id" "@id"
   "type" "@type"
   "summary" "schema:text"
   "title" "dcterms:title"
   "name" "schema:name"
   "url" {"@id" "schema:url" "@type" "@id"}
   "source" {"@id" "dcterms:source" "@type" "@id"}
   "status" "schema:creativeWorkStatus"
   "topic" {"@id" "schema:about" "@type" "@id"}
   "topicLabel" "skos:prefLabel"
   "attributedTo" {"@id" "prov:wasAttributedTo" "@type" "@id"}
   "derivedFrom" {"@id" "prov:wasDerivedFrom" "@type" "@id"}
   "replaces" {"@id" "dcterms:replaces" "@type" "@id"}
   "revisionOf" {"@id" "prov:wasRevisionOf" "@type" "@id"}
   "validFrom" {"@id" "schema:validFrom" "@type" "xsd:dateTime"}
   "validThrough" {"@id" "schema:validThrough" "@type" "xsd:dateTime"}
   "systemFrom" {"@id" "prov:generatedAtTime" "@type" "xsd:dateTime"}
   "systemTo" {"@id" "prov:invalidatedAtTime" "@type" "xsd:dateTime"}})

(defn- slug [s]
  (let [cleaned (-> (str (or s ""))
                    str/lower-case
                    (str/replace #"[^a-z0-9]+" "-")
                    (str/replace #"^-+|-+$" ""))]
    (if (str/blank? cleaned) "unknown" cleaned)))

(defn- note-iri [note-id] (str "urn:kipina:note:" (slug note-id)))
(defn- bundle-iri [note-id] (str "urn:kipina:bundle:" (slug note-id)))
(defn- person-iri [person-name] (str "urn:kipina:person:" (slug person-name)))
(defn- topic-iri [topic-label] (str "urn:kipina:topic:" (slug topic-label)))

(defn- escape-nt [s]
  (-> (str (or s ""))
      (str/replace "\\" "\\\\")
      (str/replace "\"" "\\\"")
      (str/replace "\n" "\\n")
      (str/replace "\r" "\\r")))

(defn- safe-http-iri [u]
  (let [s (str/trim (str (or u "")))]
    (when (re-matches #"^https?://[^\s<>\"{}|\\^`]+$" s) s)))

(defn- quad
  ([s p o] (str "<" s "> <" p "> " o " ."))
  ([s p o g] (str "<" s "> <" p "> " o " <" g "> .")))

(defn- iri-obj [iri] (str "<" iri ">"))
(defn- lit-obj [s] (str "\"" (escape-nt s) "\""))
(defn- dt-obj [iso] (str "\"" (escape-nt iso) "\"^^<http://www.w3.org/2001/XMLSchema#dateTime>"))

(def ^:private rdf-type "http://www.w3.org/1999/02/22-rdf-syntax-ns#type")
(def ^:private prov-bundle "http://www.w3.org/ns/prov#Bundle")
(def ^:private prov-person "http://www.w3.org/ns/prov#Person")
(def ^:private prov-attr "http://www.w3.org/ns/prov#wasAttributedTo")
(def ^:private prov-rev "http://www.w3.org/ns/prov#wasRevisionOf")
(def ^:private prov-gen "http://www.w3.org/ns/prov#generatedAtTime")
(def ^:private prov-inv "http://www.w3.org/ns/prov#invalidatedAtTime")
(def ^:private schema-doc "https://schema.org/DigitalDocument")
(def ^:private schema-text "https://schema.org/text")
(def ^:private schema-status "https://schema.org/creativeWorkStatus")
(def ^:private schema-about "https://schema.org/about")
(def ^:private schema-name "https://schema.org/name")
(def ^:private schema-url "https://schema.org/url")
(def ^:private schema-vf "https://schema.org/validFrom")
(def ^:private schema-vt "https://schema.org/validThrough")
(def ^:private skos-concept "http://www.w3.org/2004/02/skos/core#Concept")
(def ^:private skos-label "http://www.w3.org/2004/02/skos/core#prefLabel")
(def ^:private dc-title "http://purl.org/dc/terms/title")
(def ^:private dc-replaces "http://purl.org/dc/terms/replaces")
(def ^:private dc-source "http://purl.org/dc/terms/source")

(defn note->jsonld
  "Convert a hydrated Digital Twin note map into a W3C JSON-LD 1.1 node map."
  [note]
  (let [n-iri (note-iri (:id note))
        topics (mapv (fn [t] {"id" (topic-iri t) "type" "Topic" "topicLabel" t})
                     (:topics note))
        people (mapv (fn [a]
                       (cond-> {"id" (person-iri (:person a))
                                "type" "Person"
                                "name" (:person a)}
                         (safe-http-iri (:url a)) (assoc "url" (safe-http-iri (:url a)))))
                     (:attributions note))]
    (cond-> {"id" n-iri
             "type" "KnowledgeNote"
             "summary" (:summary note)
             "status" (:status note)
             "systemFrom" (:createdAt note)}
      (not (str/blank? (:title note))) (assoc "title" (:title note))
      (:validFrom note) (assoc "validFrom" (:validFrom note))
      (:validTo note) (assoc "validThrough" (:validTo note))
      (and (= "superseded" (:status note)) (:updatedAt note)) (assoc "systemTo" (:updatedAt note))
      (:supersedesNoteId note) (assoc "revisionOf" (note-iri (:supersedesNoteId note))
                                      "replaces" (note-iri (:supersedesNoteId note)))
      (seq topics) (assoc "topic" topics)
      (seq people) (assoc "attributedTo" people))))

(defn notes->jsonld
  "Serialize a collection of hydrated owner notes as a W3C JSON-LD 1.1 document."
  [notes]
  {"@context" jsonld-context
   "@graph" (mapv note->jsonld notes)})

(defn notes->nquads
  "Serialize hydrated owner notes as W3C N-Quads using 100% open-standard
   predicates (PROV-O, Schema.org, SKOS, DCTERMS) and prov:Bundle named graphs."
  [notes]
  (let [lines (transient [])]
    (doseq [n notes
            :let [n-iri (note-iri (:id n))
                  g-iri (bundle-iri (:id n))]]
      ;; Named graph (prov:Bundle) metadata in default graph
      (conj! lines (quad g-iri rdf-type (iri-obj prov-bundle)))
      (conj! lines (quad g-iri schema-about (iri-obj n-iri)))
      (when-let [vf (or (:validFrom n) (:createdAt n))]
        (conj! lines (quad g-iri schema-vf (dt-obj vf))))
      (when-let [vt (:validTo n)]
        (conj! lines (quad g-iri schema-vt (dt-obj vt))))
      (when-let [sf (:createdAt n)]
        (conj! lines (quad g-iri prov-gen (dt-obj sf))))
      (when (and (= "superseded" (:status n)) (:updatedAt n))
        (conj! lines (quad g-iri prov-inv (dt-obj (:updatedAt n)))))
      (when-let [prev (:supersedesNoteId n)]
        (conj! lines (quad g-iri prov-rev (iri-obj (bundle-iri prev))))
        (conj! lines (quad n-iri prov-rev (iri-obj (note-iri prev)) g-iri))
        (conj! lines (quad n-iri dc-replaces (iri-obj (note-iri prev)) g-iri)))

      ;; Note assertions inside the prov:Bundle named graph
      (conj! lines (quad n-iri rdf-type (iri-obj schema-doc) g-iri))
      (conj! lines (quad n-iri schema-text (lit-obj (:summary n)) g-iri))
      (conj! lines (quad n-iri schema-status (lit-obj (:status n)) g-iri))
      (when-not (str/blank? (:title n))
        (conj! lines (quad n-iri dc-title (lit-obj (:title n)) g-iri)))

      ;; Topics (W3C SKOS)
      (doseq [t (:topics n)
              :let [t-iri (topic-iri t)]]
        (conj! lines (quad n-iri schema-about (iri-obj t-iri) g-iri))
        (conj! lines (quad t-iri rdf-type (iri-obj skos-concept)))
        (conj! lines (quad t-iri skos-label (lit-obj t))))

      ;; Human attributions (W3C PROV-O + Schema.org)
      (doseq [a (:attributions n)
              :let [p-iri (person-iri (:person a))]]
        (conj! lines (quad n-iri prov-attr (iri-obj p-iri) g-iri))
        (conj! lines (quad p-iri rdf-type (iri-obj prov-person)))
        (conj! lines (quad p-iri schema-name (lit-obj (:person a))))
        (when-let [u (safe-http-iri (:url a))]
          (conj! lines (quad p-iri schema-url (iri-obj u)))
          (conj! lines (quad n-iri dc-source (iri-obj u) g-iri)))))
    (str (str/join "\n" (distinct (persistent! lines))) "\n")))
