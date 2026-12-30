(ns kipina.knowledge
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.db :as db]
            [kipina.events :as events])
  (:import [java.util UUID]))

(defn- topics [value]
  (->> (if (sequential? value) value (str/split (or value "") #","))
       (map #(str/trim (str %))) (remove str/blank?) vec))

(defn- note [row]
  (when row
    {:id (:id row) :ownerId (:owner_id row) :title (:title row)
     :summary (:summary row) :topics (json/parse-string (:topics row))
     :person (:person row) :conversationId (:source_conversation_id row)
     :sourceCanvasId (:source_canvas_id row)
     :status (:status row) :createdAt (:created_at row)}))

(defn create! [owner payload]
  (let [title (str/trim (or (:title payload) ""))
        summary (str/trim (or (:summary payload) ""))]
    (if (or (str/blank? title) (str/blank? summary))
      {:status 400 :body {:error "Provide a nonempty title and summary to capture a knowledge note."}}
      (let [id (str (UUID/randomUUID)) now (str (java.time.Instant/now)) tags (topics (:topics payload))]
        (db/exec! "INSERT INTO knowledge_notes(id,owner_id,title,summary,topics,person,source_conversation_id,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,'proposed',?,?)"
                  id owner title summary (json/generate-string tags) (:person payload) (:conversationId payload) now now)
        (let [created (note (first (db/query "SELECT * FROM knowledge_notes WHERE id=?" id)))]
          (events/publish! :knowledge/note-proposed created)
          {:status 201 :body created})))))

(defn- includes-query? [note query]
  (or (nil? query)
      (some #(str/includes? (str/lower-case (or % "")) query)
            (concat [(:title note) (:summary note) (:person note)] (:topics note)))))

(defn- has-topic? [note topic]
  (or (nil? topic)
      (some #(= topic (str/lower-case %)) (:topics note))))

(defn- normalize-filter [value]
  (some-> value str str/trim not-empty str/lower-case))

(defn- matches-filters? [filters row]
  (let [candidate (note row)]
    (and (includes-query? candidate (:q filters))
         (has-topic? candidate (:topic filters))
         (or (nil? (:person filters))
             (= (:person filters) (str/lower-case (or (:person candidate) ""))))
         (or (nil? (:status filters))
             (= (:status filters) (str/lower-case (or (:status candidate) "")))))))

(defn list-notes [owner filters]
  (let [normalized {:q (normalize-filter (:q filters))
                    :topic (normalize-filter (:topic filters))
                    :person (normalize-filter (:person filters))
                    :status (normalize-filter (:status filters))}]
    (->> (db/query "SELECT * FROM knowledge_notes WHERE owner_id=? ORDER BY created_at,id" owner)
         (filter #(matches-filters? normalized %))
         (mapv note))))

(defn get-note [owner id]
  (note (first (db/query "SELECT * FROM knowledge_notes WHERE id=? AND owner_id=?" id owner))))

(defn get-note-by-id [id]
  (note (first (db/query "SELECT * FROM knowledge_notes WHERE id=?" id))))

(defn transition! [owner id status]
  (if-not (get-note owner id)
    nil
    (do (db/exec! "UPDATE knowledge_notes SET status=?,updated_at=? WHERE id=? AND owner_id=?"
                  status (str (java.time.Instant/now)) id owner)
        (get-note owner id))))
