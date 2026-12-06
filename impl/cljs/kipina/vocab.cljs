(ns kipina.vocab
  (:require ["node:fs" :refer [readFileSync]]
            ["node:path" :refer [join dirname]]
            ["node:url" :refer [fileURLToPath]]))

(def RDF_TYPE "http://www.w3.org/1999/02/22-rdf-syntax-ns#type")
(def PROV "http://www.w3.org/ns/prov#")
(def SCHEMA "https://schema.org/")
(def SKOS "http://www.w3.org/2004/02/skos/core#")
(def DCTERMS "http://purl.org/dc/terms/")
(def XSD_DATETIME "http://www.w3.org/2001/XMLSchema#dateTime")
(def XSD_STRING "http://www.w3.org/2001/XMLSchema#string")

(defonce cached-context* (atom nil))

(defn load-jsonld-context []
  (if @cached-context*
    @cached-context*
    (let [here (dirname (fileURLToPath js/import.meta.url))
          candidates [(join here "../../resources/kipina-context.jsonld")
                      (join here "../../../specs/kipina-context.jsonld")]]
      (loop [paths candidates]
        (if (zero? (.-length paths))
          (throw (js/Error. "Unable to locate kipina-context.jsonld"))
          (let [p (aget paths 0)]
            (try
              (let [parsed (js/JSON.parse (readFileSync p "utf8"))]
                (reset! cached-context* (aget parsed "@context"))
                @cached-context*)
              (catch :default _e
                (recur (.slice paths 1))))))))))

(defn slugify [raw]
  (let [cleaned (-> (str (or raw ""))
                    (.trim)
                    (.toLowerCase)
                    (.replace (js/RegExp. "[^a-z0-9]+" "g") "-")
                    (.replace (js/RegExp. "^-+|-+$" "g") ""))]
    (if (= cleaned "") "item" cleaned)))

(defn valid-http-url? [raw]
  (if (or (nil? raw) (not= (js/typeof raw) "string"))
    false
    (try
      (let [u (js/URL. (.trim raw))]
        (or (= (.-protocol u) "http:") (= (.-protocol u) "https:")))
      (catch :default _e
        false))))

(defn sanitize-iri [raw]
  (-> (str raw)
      (.trim)
      (.replace (js/RegExp. "[<>\"{}\\\\|^`\\s]" "g") "")))

(defn escape-nquad-literal [raw]
  (-> (str (or raw ""))
      (.replace (js/RegExp. "\\\\" "g") "\\\\")
      (.replace (js/RegExp. "\"" "g") "\\\"")
      (.replace (js/RegExp. "\\n" "g") "\\n")
      (.replace (js/RegExp. "\\r" "g") "\\r")
      (.replace (js/RegExp. "\\t" "g") "\\t")))

(defn iri-term [iri]
  (str "<" (sanitize-iri iri) ">"))

(defn literal-term [val datatype]
  (let [escaped (escape-nquad-literal val)]
    (if datatype
      (str "\"" escaped "\"^^<" datatype ">")
      (str "\"" escaped "\""))))

(defn quad-line [s p o g]
  (if g
    (str (iri-term s) " " (iri-term p) " " o " " (iri-term g) " .")
    (str (iri-term s) " " (iri-term p) " " o " .")))

(defn export-jsonld [notes]
  (let [ctx (load-jsonld-context)
        graph []
        seen-topics (js/Set.)
        seen-people (js/Set.)
        seen-sources (js/Set.)]
    (doseq [n notes]
      (let [note-iri (str "urn:kipina:note:" (.-noteId n))
            bundle-iri (str "urn:kipina:bundle:" (.-noteId n))
            topics (or (.-topics n) [])
            attrs (or (.-attributions n) [])
            topic-iris []
            person-iris []
            source-iris []
            derived-iris []]
        (doseq [t topics]
          (let [t-trimmed (.trim (str t))]
            (when (not= t-trimmed "")
              (let [t-iri (str "urn:kipina:topic:" (slugify t-trimmed))]
                (.push topic-iris t-iri)
                (when-not (.has seen-topics t-iri)
                  (.add seen-topics t-iri)
                  (.push graph #js {:id t-iri
                                    :type "Topic"
                                    :topicLabel t-trimmed}))))))
        (doseq [a attrs]
          (let [p-iri (str "urn:kipina:person:" (slugify (.-person a)))]
            (.push person-iris p-iri)
            (when-not (.has seen-people p-iri)
              (.add seen-people p-iri)
              (let [person-node #js {:id p-iri
                                     :type "Person"
                                     :name (.-person a)}]
                (when (valid-http-url? (.-avatarUrl a))
                  (aset person-node "schema:image" #js {"@id" (sanitize-iri (.-avatarUrl a))}))
                (.push graph person-node))))
          (when (valid-http-url? (.-url a))
            (let [s-iri (sanitize-iri (.-url a))]
              (.push source-iris s-iri)
              (when-not (.has seen-sources s-iri)
                (.add seen-sources s-iri)
                (let [src-node #js {:id s-iri
                                    :type "schema:CreativeWork"
                                    :title (.-source a)
                                    :url s-iri}]
                  (when (and (.-conference a) (not= (.trim (str (.-conference a))) ""))
                    (aset src-node "schema:isPartOf" (.trim (str (.-conference a)))))
                  (.push graph src-node))))))
        (when (.-supersedesNoteId n)
          (.push derived-iris (str "urn:kipina:note:" (.-supersedesNoteId n))))
        (when (.-sourceConversationId n)
          (.push derived-iris (str "urn:kipina:conversation:" (.-sourceConversationId n))))
        (when (.-sourceCanvasId n)
          (.push derived-iris (str "urn:kipina:canvas:" (.-sourceCanvasId n))))
        (let [note-node #js {:id note-iri
                             :type "KnowledgeNote"
                             :title (.-title n)
                             :summary (.-summary n)
                             :status (.-status n)
                             :systemFrom (.-systemFrom n)}]
          (when (.-systemTo n)
            (aset note-node "systemTo" (.-systemTo n)))
          (when (.-validFrom n)
            (aset note-node "validFrom" (.-validFrom n)))
          (when (.-validThrough n)
            (aset note-node "validThrough" (.-validThrough n)))
          (when (> (.-length topic-iris) 0)
            (aset note-node "topic" topic-iris))
          (when (.-supersedesNoteId n)
            (let [prev-iri (str "urn:kipina:note:" (.-supersedesNoteId n))]
              (aset note-node "replaces" prev-iri)
              (aset note-node "revisionOf" prev-iri)))
          (when (> (.-length derived-iris) 0)
            (aset note-node "derivedFrom" derived-iris))
          (when (> (.-length person-iris) 0)
            (aset note-node "attributedTo" person-iris))
          (when (> (.-length source-iris) 0)
            (aset note-node "source" source-iris))
          (.push graph note-node))
        (let [bundle-node #js {:id bundle-iri
                               :type "AttributionGraph"
                               :systemFrom (.-systemFrom n)}]
          (aset bundle-node "prov:hadMember" #js {"@id" note-iri})
          (when (.-systemTo n)
            (aset bundle-node "systemTo" (.-systemTo n)))
          (when (> (.-length person-iris) 0)
            (aset bundle-node "attributedTo" person-iris))
          (.push graph bundle-node))))
    #js {"@context" ctx
         "@graph" graph}))

(defn export-nquads [notes]
  (let [lines []]
    (doseq [n notes]
      (let [note-iri (str "urn:kipina:note:" (.-noteId n))
            bundle-iri (str "urn:kipina:bundle:" (.-noteId n))
            topics (or (.-topics n) [])
            attrs (or (.-attributions n) [])]
        (.push lines (quad-line bundle-iri RDF_TYPE (iri-term (str PROV "Bundle")) nil))
        (.push lines (quad-line bundle-iri (str PROV "generatedAtTime") (literal-term (.-systemFrom n) XSD_DATETIME) nil))
        (when (.-systemTo n)
          (.push lines (quad-line bundle-iri (str PROV "invalidatedAtTime") (literal-term (.-systemTo n) XSD_DATETIME) nil)))
        (.push lines (quad-line note-iri RDF_TYPE (iri-term (str SCHEMA "DigitalDocument")) bundle-iri))
        (.push lines (quad-line note-iri (str DCTERMS "title") (literal-term (.-title n) nil) bundle-iri))
        (.push lines (quad-line note-iri (str SCHEMA "text") (literal-term (.-summary n) nil) bundle-iri))
        (.push lines (quad-line note-iri (str SCHEMA "creativeWorkStatus") (literal-term (.-status n) nil) bundle-iri))
        (.push lines (quad-line note-iri (str PROV "generatedAtTime") (literal-term (.-systemFrom n) XSD_DATETIME) bundle-iri))
        (when (.-systemTo n)
          (.push lines (quad-line note-iri (str PROV "invalidatedAtTime") (literal-term (.-systemTo n) XSD_DATETIME) bundle-iri)))
        (when (.-validFrom n)
          (.push lines (quad-line note-iri (str SCHEMA "validFrom") (literal-term (.-validFrom n) XSD_DATETIME) bundle-iri)))
        (when (.-validThrough n)
          (.push lines (quad-line note-iri (str SCHEMA "validThrough") (literal-term (.-validThrough n) XSD_DATETIME) bundle-iri)))
        (when (.-supersedesNoteId n)
          (let [prev-iri (str "urn:kipina:note:" (.-supersedesNoteId n))]
            (.push lines (quad-line note-iri (str DCTERMS "replaces") (iri-term prev-iri) bundle-iri))
            (.push lines (quad-line note-iri (str PROV "wasRevisionOf") (iri-term prev-iri) bundle-iri))
            (.push lines (quad-line note-iri (str PROV "wasDerivedFrom") (iri-term prev-iri) bundle-iri))))
        (when (.-sourceConversationId n)
          (.push lines (quad-line note-iri (str PROV "wasDerivedFrom") (iri-term (str "urn:kipina:conversation:" (.-sourceConversationId n))) bundle-iri)))
        (when (.-sourceCanvasId n)
          (.push lines (quad-line note-iri (str PROV "wasDerivedFrom") (iri-term (str "urn:kipina:canvas:" (.-sourceCanvasId n))) bundle-iri)))
        (doseq [t topics]
          (let [t-trimmed (.trim (str t))]
            (when (not= t-trimmed "")
              (let [t-iri (str "urn:kipina:topic:" (slugify t-trimmed))]
                (.push lines (quad-line note-iri (str SCHEMA "about") (iri-term t-iri) bundle-iri))
                (.push lines (quad-line t-iri RDF_TYPE (iri-term (str SKOS "Concept")) bundle-iri))
                (.push lines (quad-line t-iri (str SKOS "prefLabel") (literal-term t-trimmed nil) bundle-iri))))))
        (doseq [a attrs]
          (let [p-iri (str "urn:kipina:person:" (slugify (.-person a)))]
            (.push lines (quad-line note-iri (str PROV "wasAttributedTo") (iri-term p-iri) bundle-iri))
            (.push lines (quad-line p-iri RDF_TYPE (iri-term (str PROV "Person")) bundle-iri))
            (.push lines (quad-line p-iri (str SCHEMA "name") (literal-term (.-person a) nil) bundle-iri))
            (when (valid-http-url? (.-avatarUrl a))
              (.push lines (quad-line p-iri (str SCHEMA "image") (iri-term (.-avatarUrl a)) bundle-iri)))
            (when (valid-http-url? (.-url a))
              (let [s-iri (sanitize-iri (.-url a))]
                (.push lines (quad-line note-iri (str DCTERMS "source") (iri-term s-iri) bundle-iri))
                (.push lines (quad-line s-iri RDF_TYPE (iri-term (str SCHEMA "CreativeWork")) bundle-iri))
                (.push lines (quad-line s-iri (str DCTERMS "title") (literal-term (.-source a) nil) bundle-iri))
                (.push lines (quad-line s-iri (str SCHEMA "url") (iri-term s-iri) bundle-iri))
                (when (and (.-conference a) (not= (.trim (str (.-conference a))) ""))
                  (.push lines (quad-line s-iri (str SCHEMA "isPartOf") (literal-term (.trim (str (.-conference a))) nil) bundle-iri)))))))))
    (if (zero? (.-length lines))
      ""
      (str (.join lines "\n") "\n"))))
