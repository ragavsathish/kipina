#!/usr/bin/env bb
;; Fast (<100ms) Requirements <-> Event Model correlation checker:
;; 1. Every User Requirement (UR-*) has >=1 System Requirement AC (SR-*) and real golden screenshots.
;; 2. Every System Requirement (SR-*) references only declared Commands, Events, Read Models, and GWT scenarios in specs/events.edn.
;; 3. Zero orphans: 100% of Commands, Events, Read Models, and GWT scenarios in specs/events.edn trace back to >=1 SR-*.
;; 4. Every Non-Functional Requirement (NFR-*) has >=1 measurable AC and linked Technical Spike.
(require '[babashka.fs :as fs]
         '[clojure.edn :as edn]
         '[clojure.set :as set]
         '[clojure.string :as str])

(def root (str (fs/parent (fs/parent (fs/absolutize *file*)))))
(def reqs (edn/read-string (slurp (str (fs/path root "specs" "requirements.edn")))))
(def evm  (edn/read-string (slurp (str (fs/path root "specs" "events.edn")))))

(def urs (:user-requirements reqs))
(def srs (:system-requirements reqs))
(def nfrs (:non-functional-requirements reqs))

(def evm-cmds (set (keys (:commands evm))))
(def evm-evs  (set (keys (:events evm))))
(def evm-rms  (set (keys (:read-models evm))))
(def evm-scs  (set (map :id (:scenarios evm))))

(def errors (atom []))
(defn fail! [msg] (swap! errors conj msg))

;; 1. Validate User Requirements
(doseq [[ur-id ur] urs]
  (when (str/blank? (:story ur))
    (fail! (str ur-id " missing :story")))
  (doseq [g (:golden ur)]
    (when-not (fs/exists? (fs/path root "raw" "ux-goldens" g))
      (fail! (str ur-id " references missing golden screenshot: raw/ux-goldens/" g)))))

(def covered-urs (set (map :ur (vals srs))))
(doseq [ur-id (sort (set/difference (set (keys urs)) covered-urs))]
  (fail! (str "User Requirement " ur-id " has no System Requirement (SR-*) AC")))

;; 2. Validate System Requirements -> Event Model links
(doseq [[sr-id sr] srs]
  (when-not (contains? urs (:ur sr))
    (fail! (str sr-id " references unknown :ur " (:ur sr))))
  (when (str/blank? (:ac sr))
    (fail! (str sr-id " missing :ac text")))
  (doseq [c (:commands sr)]
    (when-not (contains? evm-cmds c)
      (fail! (str sr-id " references undeclared command: " c))))
  (doseq [e (:events sr)]
    (when-not (contains? evm-evs e)
      (fail! (str sr-id " references undeclared event: " e))))
  (doseq [rm (:read-models sr)]
    (when-not (contains? evm-rms rm)
      (fail! (str sr-id " references undeclared read-model: " rm))))
  (doseq [sc (:scenarios sr)]
    (when-not (contains? evm-scs sc)
      (fail! (str sr-id " references undeclared GWT scenario: " sc)))))

;; 3. Bidirectional completeness: zero orphan Commands, Events, Read Models, or Scenarios
(def sr-cmds (set (mapcat :commands (vals srs))))
(def sr-evs  (set (mapcat :events (vals srs))))
(def sr-rms  (set (mapcat :read-models (vals srs))))
(def sr-scs  (set (mapcat :scenarios (vals srs))))

(doseq [c (sort (set/difference evm-cmds sr-cmds))]
  (fail! (str "Orphan Command in events.edn (not traced to any SR-*): " c)))
(doseq [e (sort (set/difference evm-evs sr-evs))]
  (fail! (str "Orphan Event in events.edn (not traced to any SR-*): " e)))
(doseq [rm (sort (set/difference evm-rms sr-rms))]
  (fail! (str "Orphan Read Model in events.edn (not traced to any SR-*): " rm)))
(doseq [sc (sort (set/difference evm-scs sr-scs))]
  (fail! (str "Orphan GWT scenario in events.edn (not traced to any SR-*): " sc)))

;; 4. Validate Non-Functional Requirements
(doseq [[nfr-id nfr] nfrs]
  (when (empty? (:acs nfr))
    (fail! (str nfr-id " has no measurable :acs")))
  (when (empty? (:spikes nfr))
    (fail! (str nfr-id " has no linked Technical :spikes"))))

(def nfr-ac-count (reduce + (map (comp count :acs) (vals nfrs))))

(if (seq @errors)
  (do
    (doseq [e @errors] (binding [*out* *err*] (println "FAIL:" e)))
    (System/exit 1))
  (println (format "  ok  specs/requirements.edn (%d URs, %d SRs, %d NFRs / %d NFR-ACs; 100%% correlated: %d/%d cmds, %d/%d events, %d/%d read-models, %d/%d GWT scenarios)"
                   (count urs) (count srs) (count nfrs) nfr-ac-count
                   (count sr-cmds) (count evm-cmds)
                   (count sr-evs) (count evm-evs)
                   (count sr-rms) (count evm-rms)
                   (count sr-scs) (count evm-scs))))
