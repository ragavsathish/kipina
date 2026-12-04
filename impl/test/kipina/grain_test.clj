(ns kipina.grain-test
  (:require [clojure.test :refer [deftest is testing]]
            [cognitect.anomalies :as anom]
            [kipina.grain.system :as sys]
            [kipina.grain.twin :as twin])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- delete-tree! [^File f]
  (when (.exists f)
    (when (.isDirectory f)
      (doseq [c (.listFiles f)] (delete-tree! c)))
    (.delete f)))

(defn- with-temp-dir [f]
  (let [dir (.toFile (Files/createTempDirectory "kipina-grain-test-" (make-array FileAttribute 0)))]
    (try (f dir)
         (finally (delete-tree! dir)))))

(deftest grain-digital-twin-cold-restart-and-isolation-test
  (with-temp-dir
    (fn [^File dir]
      (let [db-file (str dir "/events.db")
            lmdb-1  (str dir "/lmdb-1")
            lmdb-2  (str dir "/lmdb-2")
            n1      (random-uuid)
            n2      (random-uuid)
            n3      (random-uuid)]
        (testing "NFR-06.3: malformed command is rejected by Malli schema with 0 events appended"
          (let [s (sys/start-system {:db-file db-file :lmdb-dir lmdb-1})]
            (try
              (let [bad (sys/dispatch! s "alice@tailnet" :kipina.twin/capture-note {:note-id "bad-uuid"})]
                (is (= ::anom/incorrect (::anom/category bad))))
              (is (empty? (:notes (twin/project-twin (sys/owner-context s "alice@tailnet")))))

              (testing "Slices 03 & 04: capture, approve, reject, supersede, attribute, search & briefing"
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/capture-note
                                                          {:note-id n1 :title "Old belief" :body "Maintain code forever"}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/approve-note {:note-id n1}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/capture-note
                                                          {:note-id n2 :title "Phoenix Architecture"
                                                           :body "Freeze specs as DNA, regenerate code as cells"
                                                           :topics ["loyly" "phoenix"]}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/approve-note {:note-id n2}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/capture-note
                                                          {:note-id n3 :title "Noise" :body "Reject me"}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/reject-note {:note-id n3}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/supersede-note
                                                          {:old-note-id n1 :new-note-id n2 :reason "Adopted Phoenix"}))))
                (is (nil? (::anom/category (sys/dispatch! s "alice@tailnet" :kipina.twin/attribute-source
                                                          {:note-id n2 :person "Chad Fowler"
                                                           :talk "Ep. #11: Durable Systems, Disposable Code"
                                                           :url "https://www.youtube.com/watch?v=3SxrSf3W0XQ"}))))
                (let [ctx-a    (sys/owner-context s "alice@tailnet")
                      state-a1 (twin/project-twin ctx-a)
                      hits     (twin/search-confirmed ctx-a "Chad Fowler")
                      briefing (twin/catch-up-briefing ctx-a)]
                  (is (= :superseded (get-in state-a1 [:notes n1 :note/status])))
                  (is (= :confirmed  (get-in state-a1 [:notes n2 :note/status])))
                  (is (= :rejected   (get-in state-a1 [:notes n3 :note/status])))
                  (is (= 1 (count hits)))
                  (is (= n2 (:note/id (first hits))))
                  (is (= 1 (:confirmed-count briefing)))
                  (is (= 1 (:superseded-count briefing)))
                  (sys/stop-system s)

                  (testing "NFR-06.1 & NFR-06.2: cold restart LMDB rebuild + structural tenant isolation"
                    (let [s2 (sys/start-system {:db-file db-file :lmdb-dir lmdb-2})]
                      (try
                        (is (= state-a1 (twin/project-twin (sys/owner-context s2 "alice@tailnet"))))
                        (is (empty? (:notes (twin/project-twin (sys/owner-context s2 "bob@tailnet")))))
                        (finally
                          (sys/stop-system s2)))))))
              (finally
                (sys/stop-system s)))))))))
