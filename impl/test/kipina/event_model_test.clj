(ns kipina.event-model-test
  "Executes every Given [events] -> When command -> Then [events | refusal]
   scenario directly from specs/events.edn against the pure kipina.decider."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [kipina.decider :as decider]))

(defn- matches-expected-event? [expected actual]
  (every? (fn [[k v]] (= v (get actual k))) expected))

(deftest specs-events-edn-given-when-then
  (let [model (edn/read-string (slurp (str (fs/path ".." "specs" "events.edn"))))
        scenarios (:scenarios model)]
    (is (pos? (count scenarios)) "specs/events.edn must define Given-When-Then scenarios")
    (doseq [sc scenarios]
      (let [{:keys [id given then]} sc
            when-cmd (:when sc)]
        (testing (str "Given-When-Then scenario: " id)
          (let [res (decider/decide given when-cmd)]
          (if (map? then)
            (do
              (is (false? (:ok res)) (str id " should be refused"))
              (is (= (:refused then) (:refused res)) (str id " refusal mismatch")))
            (do
              (is (true? (:ok res)) (str id " should emit events, got: " (pr-str res)))
              (is (= (count then) (count (:events res))) (str id " event count mismatch"))
              (doseq [[exp act] (map vector then (:events res))]
                (is (matches-expected-event? exp act)
                    (str id " expected " (pr-str exp) " in " (pr-str act))))))))))))
