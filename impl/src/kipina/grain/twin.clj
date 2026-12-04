(ns kipina.grain.twin
  "C3 Component: 5. Digital Twin & Attribution (ObneyAI Grain service).
   Implements Slices 03 & 04 using Grain's constrained Event Modeling primitives:
   defevent, defschemas, defreadmodel, and defcommand."
  (:require [ai.obney.grain.event-store-v3.interface :refer [defevent ->event]]
            [ai.obney.grain.command-processor-v2.interface :refer [defcommand]]
            [ai.obney.grain.read-model-processor-v2.interface :as rmp :refer [defreadmodel]]
            [ai.obney.grain.schema-util.interface :refer [defschemas]]
            [clojure.string :as str]
            [cognitect.anomalies :as anom]))

;; --- Domain Events ---

(defevent :kipina.twin/note-captured
  "Owner captures a proposed knowledge note."
  {:schema [:map
            [:note-id :uuid]
            [:title :string]
            [:body :string]
            [:topics {:optional true} [:vector :string]]]})

(defevent :kipina.twin/note-approved
  "Owner approves a proposed note into confirmed Digital Twin memory."
  {:schema [:map [:note-id :uuid]]})

(defevent :kipina.twin/note-rejected
  "Owner rejects a proposed note."
  {:schema [:map [:note-id :uuid]]})

(defevent :kipina.twin/note-superseded
  "Owner supersedes an older confirmed note with a newer confirmed note."
  {:schema [:map
            [:old-note-id :uuid]
            [:new-note-id :uuid]
            [:reason :string]]})

(defevent :kipina.twin/source-attributed
  "Owner attributes a note to a human teacher, talk, and clickable URL (UR-07)."
  {:schema [:map
            [:note-id :uuid]
            [:person :string]
            [:talk :string]
            [:url :string]]})

;; --- Command Schemas ---

(defschemas commands
  {:kipina.twin/capture-note
   [:map
    [:note-id :uuid]
    [:title :string]
    [:body :string]
    [:topics {:optional true} [:vector :string]]]
   :kipina.twin/approve-note
   [:map [:note-id :uuid]]
   :kipina.twin/reject-note
   [:map [:note-id :uuid]]
   :kipina.twin/supersede-note
   [:map
    [:old-note-id :uuid]
    [:new-note-id :uuid]
    [:reason :string]]
   :kipina.twin/attribute-source
   [:map
    [:note-id :uuid]
    [:person :string]
    [:talk :string]
    [:url :string]]})

;; --- Pure Read Model ---

(defreadmodel :kipina.twin digital-twin
  {:events #{:kipina.twin/note-captured
             :kipina.twin/note-approved
             :kipina.twin/note-rejected
             :kipina.twin/note-superseded
             :kipina.twin/source-attributed}
   :version 1}
  "Projects bi-temporal knowledge notes, superseding lineage, and UR-07 human attributions."
  [state event]
  (case (:event/type event)
    :kipina.twin/note-captured
    (-> state
        (assoc-in [:notes (:note-id event)]
                  {:note/id (:note-id event)
                   :note/title (:title event)
                   :note/body (:body event)
                   :note/topics (vec (or (:topics event) []))
                   :note/status :proposed
                   :note/attributions []})
        (update :timeline (fnil conj [])
                {:event/type :kipina.twin/note-captured
                 :note/id (:note-id event)
                 :title (:title event)}))

    :kipina.twin/note-approved
    (-> state
        (assoc-in [:notes (:note-id event) :note/status] :confirmed)
        (update :timeline (fnil conj [])
                {:event/type :kipina.twin/note-approved
                 :note/id (:note-id event)}))

    :kipina.twin/note-rejected
    (-> state
        (assoc-in [:notes (:note-id event) :note/status] :rejected)
        (update :timeline (fnil conj [])
                {:event/type :kipina.twin/note-rejected
                 :note/id (:note-id event)}))

    :kipina.twin/note-superseded
    (-> state
        (assoc-in [:notes (:old-note-id event) :note/status] :superseded)
        (assoc-in [:notes (:old-note-id event) :note/superseded-by] (:new-note-id event))
        (assoc-in [:notes (:old-note-id event) :note/superseded-reason] (:reason event))
        (assoc-in [:notes (:new-note-id event) :note/supersedes] (:old-note-id event))
        (update :timeline (fnil conj [])
                {:event/type :kipina.twin/note-superseded
                 :old-note-id (:old-note-id event)
                 :new-note-id (:new-note-id event)
                 :reason (:reason event)}))

    :kipina.twin/source-attributed
    (-> state
        (update-in [:notes (:note-id event) :note/attributions]
                   (fnil conj [])
                   {:person (:person event)
                    :talk (:talk event)
                    :url (:url event)})
        (update :timeline (fnil conj [])
                {:event/type :kipina.twin/source-attributed
                 :note/id (:note-id event)
                 :person (:person event)
                 :talk (:talk event)
                 :url (:url event)}))

    state))

;; --- Query Helpers ---

(defn project-twin [ctx]
  (rmp/project ctx :kipina.twin/digital-twin))

(defn search-confirmed [ctx query-str]
  (let [q (str/lower-case (str/trim (or query-str "")))
        notes (vals (:notes (project-twin ctx)))]
    (->> notes
         (filter #(= :confirmed (:note/status %)))
         (filter (fn [{:note/keys [title body topics attributions]}]
                   (or (str/blank? q)
                       (str/includes? (str/lower-case (str title " " body " " (str/join " " topics)
                                                           " " (str/join " " (map :person attributions))))
                                      q))))
         vec)))

(defn catch-up-briefing [ctx]
  (let [{:keys [notes timeline]} (project-twin ctx)
        all-notes (vals notes)]
    {:confirmed-count (count (filter #(= :confirmed (:note/status %)) all-notes))
     :proposed-count  (count (filter #(= :proposed (:note/status %)) all-notes))
     :superseded-count (count (filter #(= :superseded (:note/status %)) all-notes))
     :recent-events   (vec (take-last 10 timeline))}))

;; --- Command Handlers ---

(defn- owner-authorized? [ctx]
  (boolean (:tenant-id ctx)))

(defcommand :kipina.twin capture-note
  {:authorized? owner-authorized?
   :grain.event-model/produces #{:kipina.twin/note-captured}}
  "Captures a new proposed note in the owner's Digital Twin."
  [{{:keys [note-id title body topics]} :command}]
  {:command-result/events
   [(->event {:type :kipina.twin/note-captured
              :tags #{[:note note-id]}
              :body (cond-> {:note-id note-id :title title :body body}
                      (seq topics) (assoc :topics topics))})]})

(defcommand :kipina.twin approve-note
  {:authorized? owner-authorized?
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/note-approved}}
  "Approves a proposed note into confirmed memory."
  [{{:keys [note-id]} :command :as ctx}]
  (if (get-in (project-twin ctx) [:notes note-id])
    {:command-result/events
     [(->event {:type :kipina.twin/note-approved
                :tags #{[:note note-id]}
                :body {:note-id note-id}})]}
    {::anom/category ::anom/not-found
     ::anom/message "Note not found"}))

(defcommand :kipina.twin reject-note
  {:authorized? owner-authorized?
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/note-rejected}}
  "Rejects a proposed note."
  [{{:keys [note-id]} :command :as ctx}]
  (if (get-in (project-twin ctx) [:notes note-id])
    {:command-result/events
     [(->event {:type :kipina.twin/note-rejected
                :tags #{[:note note-id]}
                :body {:note-id note-id}})]}
    {::anom/category ::anom/not-found
     ::anom/message "Note not found"}))

(defcommand :kipina.twin supersede-note
  {:authorized? owner-authorized?
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/note-superseded}}
  "Supersedes an older confirmed note with a newer confirmed note."
  [{{:keys [old-note-id new-note-id reason]} :command :as ctx}]
  (let [notes (:notes (project-twin ctx))]
    (if (and (= :confirmed (get-in notes [old-note-id :note/status]))
             (= :confirmed (get-in notes [new-note-id :note/status])))
      {:command-result/events
       [(->event {:type :kipina.twin/note-superseded
                  :tags #{[:note old-note-id] [:note new-note-id]}
                  :body {:old-note-id old-note-id
                         :new-note-id new-note-id
                         :reason reason}})]}
      {::anom/category ::anom/conflict
       ::anom/message "Both notes must be confirmed before superseding"})))

(defcommand :kipina.twin attribute-source
  {:authorized? owner-authorized?
   :grain.event-model/reads #{:kipina.twin/digital-twin}
   :grain.event-model/produces #{:kipina.twin/source-attributed}}
  "Links a note to a human teacher, talk, and clickable URL (UR-07)."
  [{{:keys [note-id person talk url]} :command :as ctx}]
  (if (get-in (project-twin ctx) [:notes note-id])
    {:command-result/events
     [(->event {:type :kipina.twin/source-attributed
                :tags #{[:note note-id]}
                :body {:note-id note-id :person person :talk talk :url url}})]}
    {::anom/category ::anom/not-found
     ::anom/message "Note not found"}))
