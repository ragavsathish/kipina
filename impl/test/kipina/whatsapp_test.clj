(ns kipina.whatsapp-test
  (:require [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [kipina.db :as db]
            [kipina.http :as http]
            [kipina.mattermost :as mm]
            [kipina.server :as server]
            [kipina.whatsapp :as wa])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.io ByteArrayInputStream File]
           [java.net InetSocketAddress]))

(def ^:private wa-secret "wa-unit-secret")
(def ^:private mm-secret "mm-unit-secret")

(defn- json-bytes [payload]
  (.getBytes (json/generate-string payload) "UTF-8"))

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- req
  ([method uri headers body-bytes]
   {:request-method method
    :uri uri
    :remote-addr "127.0.0.1"
    :headers headers
    :body (when body-bytes (ByteArrayInputStream. ^bytes body-bytes))}))

(defn- owner-req [method uri owner payload]
  (server/handler (req method uri
                       {"tailscale-user-login" owner "content-type" "application/json"}
                       (when payload (json-bytes payload)))))

(defn- signed-inbound [raw-bytes sig]
  (let [hdrs (cond-> {"content-type" "application/json"}
               sig (assoc "x-kipina-whatsapp-signature" sig))]
    (server/handler (req :post "/api/bridge/whatsapp/inbound" hdrs raw-bytes))))

(defn- send-json! [^HttpExchange ex status payload]
  (let [b (json-bytes payload)]
    (.add (.getResponseHeaders ex) "Content-Type" "application/json")
    (.sendResponseHeaders ex status (alength b))
    (with-open [out (.getResponseBody ex)] (.write out b))))

(defn- with-http-mock [handler-fn f]
  (let [srv (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        port (.getPort (.getAddress srv))]
    (.createContext srv "/" (reify HttpHandler (handle [_ ex] (handler-fn ex))))
    (.start srv)
    (try (f (str "http://127.0.0.1:" port))
         (finally (.stop srv 0)))))

(defn- with-env [wa-url mm-url f]
  (let [tmp (File/createTempFile "kipina-wa-test-" ".sqlite")
        prev-ds @db/datasource]
    (try
      (db/init-path! (.getAbsolutePath tmp))
      (binding [wa/*wa-url* wa-url
                wa/*wa-secret* wa-secret
                mm/*mm-url* mm-url
                mm/*mm-token* mm-secret]
        (f))
      (finally
        (reset! db/datasource prev-ds)
        (.delete tmp)))))

(defn- wa-mock-handler [wa-sent disconnected?]
  (fn [^HttpExchange ex]
    (let [path (.getPath (.getRequestURI ex))]
      (cond
        (= path "/v1/status")
        (send-json! ex (if @disconnected? 503 200)
                    {:ok (not @disconnected?) :connected (not @disconnected?) :qrPending @disconnected?})
        (= path "/v1/messages/send")
        (if @disconnected?
          (send-json! ex 503 {:error "disconnected"})
          (let [body (http/parse-json-map (slurp (.getRequestBody ex)))]
            (swap! wa-sent conj body)
            (send-json! ex 200 {:ok true :messageId (str "wa-" (count @wa-sent))})))
        :else (send-json! ex 404 {:error "not found"})))))

(defn- mm-mock-handler [mm-posts]
  (fn [^HttpExchange ex]
    (let [method (.getRequestMethod ex)
          path (.getPath (.getRequestURI ex))]
      (if (= method "POST")
        (let [body (http/parse-json-map (slurp (.getRequestBody ex)))
              id (str "mm-" (inc (count @mm-posts)))]
          (swap! mm-posts conj (assoc body :id id))
          (send-json! ex 201 {:id id}))
        (send-json! ex 200 {:id path})))))

(defn- assert-auth-and-status []
  (is (= 401 (:status (server/handler (req :get "/api/bridge/whatsapp/status" {} nil)))))
  (is (= 401 (:status (signed-inbound (json-bytes {:chat_jid "1@s.whatsapp.net" :text "hi"}) nil))))
  (is (= 401 (:status (signed-inbound (json-bytes {:chat_jid "1@s.whatsapp.net" :text "hi"}) "sha256=bad"))))
  (let [st (owner-req :get "/api/bridge/whatsapp/status" "alice" nil)]
    (is (= 200 (:status st)))
    (is (true? (:connected (parse-json st))))
    (is (not (.contains ^String (:body st) wa-secret)))))

(defn- seed-routes! []
  (is (= 400 (:status (owner-req :post "/api/bridge/whatsapp/routes" "alice"
                                 {:jid "bad" :mattermostChannelId "c1" :outboundMode "approval_required"}))))
  (is (= 400 (:status (owner-req :post "/api/bridge/whatsapp/routes" "alice"
                                 {:jid "358401@s.whatsapp.net" :mattermostChannelId "c1" :outboundMode "wildcard"}))))
  (let [r1 (owner-req :post "/api/bridge/whatsapp/routes" "alice"
                      {:jid "358401@s.whatsapp.net" :mattermostChannelId "chan-alex" :outboundMode "approval_required"})
        r2 (owner-req :post "/api/bridge/whatsapp/routes" "alice"
                      {:jid "120363@g.us" :mattermostChannelId "chan-fam" :outboundMode "direct"})]
    (is (= 201 (:status r1)))
    (is (= 201 (:status r2)))
    (is (empty? (:routes (parse-json (owner-req :get "/api/bridge/whatsapp/routes" "bob" nil)))))
    (is (= 404 (:status (owner-req :delete (str "/api/bridge/whatsapp/routes/" (:id (parse-json r1))) "bob" nil))))))

(defn- assert-inbound-firewall [mm-posts]
  (let [dropped-bytes (json-bytes {:chat_jid "358999@s.whatsapp.net" :sender_name "X" :text "Drop me"})
        dropped-sig (str "sha256=" (http/hmac-sha256-hex wa-secret dropped-bytes))
        ok-bytes (json-bytes {:chat_jid "358401@s.whatsapp.net" :sender_name "Alex" :text "Sauna?"})
        ok-sig (str "sha256=" (http/hmac-sha256-hex wa-secret ok-bytes))]
    (is (= "dropped" (:action (parse-json (signed-inbound dropped-bytes dropped-sig)))))
    (is (empty? @mm-posts))
    (is (= "forwarded" (:action (parse-json (signed-inbound ok-bytes ok-sig)))))
    (is (= 1 (count @mm-posts)))))

(defn- assert-outbound-gate [wa-sent disconnected?]
  (is (= 403 (:status (owner-req :post "/api/bridge/whatsapp/send" "alice"
                                 {:jid "358999@s.whatsapp.net" :text "Leak"}))))
  (let [pending (owner-req :post "/api/bridge/whatsapp/send" "alice"
                           {:jid "358401@s.whatsapp.net" :text "Yes 5pm"})
        draft-id (:draftId (parse-json pending))
        action-hdr {"authorization" (str "Bearer " mm-secret) "content-type" "application/json"}]
    (is (= 202 (:status pending)))
    (is (empty? @wa-sent))
    (is (= 200 (:status (server/handler (req :post "/api/bridge/whatsapp/action" action-hdr
                                             (json-bytes {:action "send" :draftId draft-id}))))))
    (is (= 409 (:status (server/handler (req :post "/api/bridge/whatsapp/action" action-hdr
                                             (json-bytes {:action "send" :draftId draft-id}))))))
    (is (= 1 (count @wa-sent)))
    (is (= 200 (:status (owner-req :post "/api/bridge/whatsapp/send" "alice"
                                   {:jid "120363@g.us" :text "Direct"}))))
    (reset! disconnected? true)
    (is (= 503 (:status (owner-req :post "/api/bridge/whatsapp/send" "alice"
                                   {:jid "120363@g.us" :text "Fail closed"}))))))

(deftest whatsapp-firewall-approval-and-fail-closed
  (let [wa-sent (atom [])
        mm-posts (atom [])
        disconnected? (atom false)]
    (with-http-mock (wa-mock-handler wa-sent disconnected?)
      (fn [wa-url]
        (with-http-mock (mm-mock-handler mm-posts)
          (fn [mm-url]
            (with-env wa-url mm-url
              (fn []
                (testing "auth, routes, inbound firewall, approval gate, replay 409, and 503 fail closed"
                  (assert-auth-and-status)
                  (seed-routes!)
                  (assert-inbound-firewall mm-posts)
                  (assert-outbound-gate wa-sent disconnected?))))))))))
