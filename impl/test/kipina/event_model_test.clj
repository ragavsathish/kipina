(ns kipina.event-model-test
  "Executes every Given [events] -> When command -> Then [events | refusal]
   scenario directly from standard Gherkin (specs/discovery-requirements.feature)
   against the pure kipina.decider — zero custom EDN schema required."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.decider :as decider]))

(def ^:private key-map
  {"conversation" :conversation-id
   "owner"        :owner-id
   "title"        :title
   "message"      :message
   "modality"     :modality
   "commandId"    :command-id
   "interrupted"  :interrupted?
   "reason"       :reason
   "voiceSession" :voice-session-id
   "state"        :state
   "transcript"   :transcript
   "task"         :task-id
   "requestId"    :request-id
   "workspace"    :workspace
   "instruction"  :instruction
   "note"         :note-id
   "summary"      :summary
   "status"       :status
   "quote"        :quote
   "start"        :start
   "end"          :end
   "diag"         :diag-id
   "turnId"       :turn-id
   "sourceRef"    :source-ref
   "newNote"      :new-note-id
   "supersededBy" :superseded-by
   "person"       :person
   "source"       :source
   "url"          :url})

(def ^:private kw-fields #{:modality :state :status :reason})
(def ^:private int-fields #{:start :end})

(defn- parse-kv [s]
  (into {}
        (for [[_ k v] (re-seq #"(\w+)=\"([^\"]*)\"" s)
              :let [kw (get key-map k (keyword k))
                    val (cond
                          (= kw :interrupted?) (= v "true")
                          (contains? int-fields kw) (Long/parseLong v)
                          (and (= kw :reason) (= v "service-restarted")) :service-restarted
                          (contains? (disj kw-fields :reason) kw) (keyword v)
                          :else v)]]
          [kw val])))

(defn- parse-event-step [line]
  (when-let [[_ ev-name rest-str] (re-find #"(?:Given|And|Then)\s+event\s+(\w+)(.*)" line)]
    (assoc (parse-kv rest-str) :event (keyword ev-name))))

(defn- parse-command-step [line]
  (when-let [[_ cmd-name owner rest-str] (re-find #"When\s+command\s+(\w+)\s+by\s+\"([^\"]*)\"(.*)" line)]
    (let [kvs (parse-kv rest-str)
          title-m (re-find #"with title \"([^\"]*)\"" rest-str)]
      (cond-> (assoc kvs
                     :command (keyword cmd-name)
                     :owner-id (when-not (= owner "<none>") owner))
        title-m (assoc :title (second title-m))))))

(defn- parse-feature-scenarios [text]
  (let [lines (str/split-lines text)]
    (loop [remaining lines
           cur nil
           phase nil
           acc []]
      (if-let [raw (first remaining)]
        (let [line (str/trim raw)]
          (cond
            (str/starts-with? line "Scenario:")
            (recur (rest remaining)
                   {:name (str/trim (subs line (count "Scenario:")))
                    :given [] :when nil :then [] :refused nil}
                   nil
                   (if cur (conj acc cur) acc))

            (nil? cur)
            (recur (rest remaining) nil nil acc)

            (re-find #"^Given\s+no prior events$" line)
            (recur (rest remaining) cur :given acc)

            (str/starts-with? line "Given event ")
            (recur (rest remaining) (update cur :given conj (parse-event-step line)) :given acc)

            (and (= phase :given) (str/starts-with? line "And event "))
            (recur (rest remaining) (update cur :given conj (parse-event-step line)) :given acc)

            (str/starts-with? line "When command ")
            (recur (rest remaining) (assoc cur :when (parse-command-step line)) :when acc)

            (str/starts-with? line "Then refused with ")
            (let [reason (keyword (str/trim (subs line (count "Then refused with "))))]
              (recur (rest remaining) (assoc cur :refused reason) :then acc))

            (str/starts-with? line "Then event ")
            (recur (rest remaining) (update cur :then conj (parse-event-step line)) :then acc)

            (and (= phase :then) (str/starts-with? line "And event "))
            (recur (rest remaining) (update cur :then conj (parse-event-step line)) :then acc)

            :else
            (recur (rest remaining) cur phase acc)))
        (if cur (conj acc cur) acc)))))

(defn- matches-expected-event? [expected actual]
  (every? (fn [[k v]] (= v (get actual k))) expected))

(deftest gherkin-discovery-given-when-then
  (let [feature-text (slurp (str (fs/path ".." "specs" "discovery-requirements.feature")))
        scenarios (parse-feature-scenarios feature-text)]
    (is (= 27 (count scenarios)) "specs/discovery-requirements.feature must define all 27 GWT scenarios")
    (doseq [sc scenarios]
      (let [{:keys [name given then refused]} sc
            when-cmd (:when sc)]
        (testing (str "Gherkin GWT scenario: " name)
          (let [res (decider/decide given when-cmd)]
            (if refused
              (do
                (is (false? (:ok res)) (str name " should be refused"))
                (is (= refused (:refused res)) (str name " refusal mismatch")))
              (do
                (is (true? (:ok res)) (str name " should emit events, got: " (pr-str res)))
                (is (= (count then) (count (:events res))) (str name " event count mismatch"))
                (doseq [[exp act] (map vector then (:events res))]
                  (is (matches-expected-event? exp act)
                      (str name " expected " (pr-str exp) " in " (pr-str act))))))))))))
