(ns kipina.events-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.canvas :as canvas]
            [kipina.db :as db]
            [kipina.events :as events]
            [kipina.server :as server]
            [org.httpkit.server :as http-kit])
  (:import [java.io File]))

(defn- with-temp-db [f]
  (let [tmp (File/createTempFile "kipina-events-test-" ".sqlite")
        prev-ds @db/datasource]
    (try
      (db/init-path! (.getAbsolutePath tmp))
      (f)
      (finally
        (reset! db/datasource prev-ds)
        (.delete tmp)))))

(deftest event-bus-and-owner-scoped-sse
  (testing "unauthenticated GET /api/events returns 401"
    (is (= 401 (:status (server/handler {:request-method :get :uri "/api/events" :headers {}})))))

  (testing "subscriber errors do not block other listeners"
    (let [seen (atom [])]
      (events/subscribe! ::test-topic ::bad (fn [_] (throw (ex-info "boom" {}))))
      (events/subscribe! ::test-topic ::good (fn [ev] (swap! seen conj ev)))
      (events/publish! ::test-topic {:ok true})
      (is (= [{:ok true}] @seen))))

  (testing "canvas events push only to matching owner SSE channel"
    (with-temp-db
      (fn []
        (let [alice-sent (atom [])
              bob-sent (atom [])]
          (with-redefs [http-kit/send! (fn [ch data _close?]
                                         (cond
                                           (= ch :alice-ch) (swap! alice-sent conj data)
                                           (= ch :bob-ch) (swap! bob-sent conj data))
                                         true)]
            (events/register-sse-client! "alice" :alice-ch)
            (events/register-sse-client! "bob" :bob-ch)
            (try
              (let [created (canvas/create! "alice" {:title "SSE Flow"
                                                     :modality "diagram"
                                                     :content "flowchart TD\n  A --> B"})
                    cid (get-in created [:body :canvasId])]
                (canvas/save-edit! "alice" cid {:content "flowchart TD\n  A --> C" :summary "edit"})
                (is (= 2 (count @alice-sent)))
                (is (empty? @bob-sent))
                (let [first-line (second (str/split-lines (first @alice-sent)))
                      payload (json/parse-string (subs first-line 6) true)]
                  (is (= "CanvasCreated" (:eventType payload)))
                  (is (= cid (:canvasId payload)))))
              (finally
                (events/unregister-sse-client! "alice" :alice-ch)
                (events/unregister-sse-client! "bob" :bob-ch)))))))))
