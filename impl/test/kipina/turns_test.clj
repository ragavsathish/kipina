(ns kipina.turns-test
  (:require [clojure.test :refer [deftest is testing]]
            [kipina.agent :as agent]
            [kipina.db :as db]
            [kipina.turns :as turns])
  (:import [java.io File]))

(defn- with-temp-db [f]
  (let [tmp (File/createTempFile "kipina-turns-test-" ".sqlite")
        prev-ds @db/datasource]
    (try
      (db/init-path! (.getAbsolutePath tmp))
      (f)
      (finally
        (reset! db/datasource prev-ds)
        (.delete tmp)))))

(deftest unified-turn-orchestrator
  (with-temp-db
    (fn []
      (testing "blank message returns 400 without persisting"
        (let [res (turns/run-turn! {:owner "alice" :message "   " :modality "text"})]
          (is (false? (:ok res)))
          (is (= 400 (:status res)))
          (is (empty? (db/query "SELECT * FROM turns")))))

      (testing "offline fallback creates conversation and turns when ensure-title is set"
        (binding [agent/*agent-url* "" agent/*agent-token* nil]
          (let [res (turns/run-turn! {:owner "alice"
                                      :ensure-title "Unified Test"
                                      :message "Hello unified turns"
                                      :modality "text"})]
            (is (true? (:ok res)))
            (is (nil? (:provider res)))
            (is (= 2 (count (db/query "SELECT * FROM turns WHERE conversation_id=?" (:conversationId res))))))))

      (testing "single presentation helper ignores invalid modalities"
        (is (nil? (turns/maybe-create-presentation-canvas!
                   "alice" nil {:modality "hologram" :title "Bad" :content "X"} "summary")))))))
