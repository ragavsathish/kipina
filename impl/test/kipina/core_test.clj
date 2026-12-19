(ns kipina.core-test
  (:require [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [kipina.auth :as auth]
            [kipina.server :as server]
            [kipina.voice-proxy :as voice-proxy])
  (:import [java.io ByteArrayInputStream]))

(defn- req [method uri headers body-bytes]
  {:request-method method
   :uri uri
   :remote-addr "127.0.0.1"
   :headers headers
   :body (when body-bytes (ByteArrayInputStream. ^bytes body-bytes))})

(deftest voice-transcribe-and-speech-auth-and-unavailable
  (testing "unauthenticated transcribe and speech calls are denied with 401"
    (let [r1 (server/route (req :post "/api/voice/transcribe" {"content-type" "audio/wav"} (.getBytes "RIFF" "UTF-8")))
          r2 (server/route (req :post "/api/voice/speech" {"content-type" "application/json"} (.getBytes "{\"input\":\"hi\"}" "UTF-8")))]
      (is (= 401 (:status r1)))
      (is (= 401 (:status r2)))))

  (testing "empty audio payload returns 400 and stopped sidecar returns explicit 503 with no Whisper fallback"
    (let [empty-res (voice-proxy/transcribe (req :post "/api/voice/transcribe" {"content-type" "audio/wav"} (byte-array 0)))
          down-res (voice-proxy/transcribe (req :post "/api/voice/transcribe" {"content-type" "audio/wav"} (.getBytes "RIFF0000WAVE" "UTF-8")))
          parsed (json/parse-string (:body down-res) true)]
      (is (= 400 (:status empty-res)))
      (is (= 503 (:status down-res)))
      (is (= "parakeet" (:provider parsed)))
      (is (re-find #"(?i)unavailable" (:error parsed)))))

  (testing "blank speech input returns 400 and stopped sidecar returns 503"
    (let [blank-res (voice-proxy/speech {:input "   "})
          down-res (voice-proxy/speech {:input "Hello Kipina"})]
      (is (= 400 (:status blank-res)))
      (is (= 503 (:status down-res))))))

(deftest ui-and-tailscale-auth-checks
  (testing "AWP-styled workspace, voice, knowledge pages and CSS/JS assets render 200"
    (is (= 200 (:status (server/route (req :get "/" {} nil)))))
    (is (= 200 (:status (server/route (req :get "/voice" {} nil)))))
    (is (= 200 (:status (server/route (req :get "/knowledge" {} nil)))))
    (is (= 200 (:status (server/route (req :get "/assets/kipina.css" {} nil)))))
    (is (= 200 (:status (server/route (req :get "/assets/wav-recorder.js" {} nil))))))

  (testing "loopback Tailscale header authenticates and spoofed/public requests are rejected"
    (is (= "alice@example.com"
           (auth/owner (req :get "/api/workspace" {"tailscale-user-login" "alice@example.com"} nil))))
    (is (nil? (auth/owner (assoc (req :get "/api/workspace" {"tailscale-user-login" "alice@example.com"} nil)
                                 :remote-addr "203.0.113.9"))))
    (is (nil? (auth/owner (req :get "/api/workspace"
                               {"tailscale-user-login" "alice@example.com" "x-forwarded-user" "spoof"} nil))))))
