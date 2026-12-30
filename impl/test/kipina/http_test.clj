(ns kipina.http-test
  (:require [clojure.test :refer [deftest is testing]]
            [kipina.http :as http]
            [kipina.server :as server]))

(deftest shared-http-helpers-work
  (testing "header-ci, query-param, blank->nil, and constant-time-eq?"
    (is (= "tok" (http/header-ci {"Authorization" "  tok  "} "authorization")))
    (is (nil? (http/header-ci {"X-Empty" "   "} "x-empty")))
    (is (= "hello world" (http/query-param {:query-string "a=1&q=hello+world"} "q")))
    (is (nil? (http/blank->nil "  \t  ")))
    (is (true? (http/constant-time-eq? "secret" "secret")))
    (is (false? (http/constant-time-eq? "secret" "other")))
    (is (= "https://chat.example.test/a" (http/sanitize-http-url "https://chat.example.test/a")))
    (is (nil? (http/sanitize-http-url "javascript:alert(1)"))))

  (testing "hmac-sha256-hex produces deterministic lowercase hex digest"
    (let [sig (http/hmac-sha256-hex "wa-secret" (.getBytes "payload" "UTF-8"))]
      (is (= 64 (count sig)))
      (is (re-matches #"[0-9a-f]{64}" sig))
      (is (= sig (http/hmac-sha256-hex "wa-secret" (.getBytes "payload" "UTF-8"))))))

  (testing "retired routes return 404 even unauthenticated"
    (is (= 404 (:status (server/handler {:request-method :post :uri "/api/voice/offer" :headers {}}))))
    (is (= 404 (:status (server/handler {:request-method :get :uri "/voice/deck-widget.js" :headers {}}))))))
