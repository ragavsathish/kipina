#!/usr/bin/env bb
;; Fast (<100ms) Event Model referential integrity checker for specs/events.edn:
;; 1. Every command emits only declared events.
;; 2. Every read model subscribes only to declared events.
;; 3. Every declared event has >=1 emitting command AND >=1 subscribing read model.
;; 4. Every @item-* in docs/plan/*/spec.feature is covered by at least one event.
(require '[babashka.fs :as fs]
         '[clojure.edn :as edn]
         '[clojure.set :as set])

(def root (str (fs/parent (fs/parent (fs/absolutize *file*)))))
(def model (edn/read-string (slurp (str (fs/path root "specs" "events.edn")))))

(def events (set (keys (:events model))))
(def emitted (set (mapcat :emits (vals (:commands model)))))
(def subscribed (set (mapcat :subscribes (vals (:read-models model)))))

(def errors (atom []))
(defn fail! [msg] (swap! errors conj msg))

(doseq [e (sort (set/difference emitted events))]
  (fail! (str "Command emits undeclared event: " e)))
(doseq [e (sort (set/difference subscribed events))]
  (fail! (str "Read model subscribes to undeclared event: " e)))
(doseq [e (sort (set/difference events emitted))]
  (fail! (str "Dead event (no command emits it): " e)))
(doseq [e (sort (set/difference events subscribed))]
  (fail! (str "Unconsumed event (no read model subscribes to it): " e)))

;; Cross-check against @item-NN-SSS tags in docs/plan/*/spec.feature
(def spec-items
  (->> (fs/glob (fs/path root "docs" "plan") "*/spec.feature")
       (mapcat #(map second (re-seq #"@item-(\d\d-\d\d\d)" (slurp (str %)))))
       set))
(def event-items
  (set (mapcat :items (vals (:events model)))))

(doseq [id (sort (set/difference spec-items event-items))]
  (fail! (str "Spec @item-" id " is not mapped to any event in specs/events.edn")))
(doseq [id (sort (set/difference event-items spec-items))]
  (fail! (str "events.edn references unknown spec @item-" id)))

(def commands (set (keys (:commands model))))
(doseq [sc (:scenarios model)]
  (let [{:keys [id given then]} sc
        when-cmd (:when sc)]
    (when-not (contains? commands (:command when-cmd))
      (fail! (str "Scenario " id " uses undeclared command: " (:command when-cmd))))
    (doseq [e given]
      (when-not (contains? events (:event e))
        (fail! (str "Scenario " id " :given uses undeclared event: " (:event e)))))
    (when (sequential? then)
      (doseq [e then]
        (when-not (contains? events (:event e))
          (fail! (str "Scenario " id " :then uses undeclared event: " (:event e))))))))

(if (seq @errors)
  (do
    (doseq [e @errors] (binding [*out* *err*] (println "FAIL:" e)))
    (System/exit 1))
  (println (format "  ok  specs/events.edn (%d events, %d commands, %d read-models, %d GWT scenarios, %d/%d @items covered)"
                   (count events) (count (:commands model)) (count (:read-models model))
                   (count (:scenarios model)) (count event-items) (count spec-items))))
