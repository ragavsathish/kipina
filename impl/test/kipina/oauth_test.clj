(ns kipina.oauth-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.auth :as auth]
            [kipina.http :as http]
            [kipina.oauth :as oauth]
            [kipina.server :as server]
            [ring.util.codec :as codec])
  (:import [java.io ByteArrayInputStream]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util Base64]))

(def ^:private test-client-id "kipina-mattermost-test")
(def ^:private test-client-secret "super-secret-oauth-value-xyz")
(def ^:private primary-redirect "https://chat.example.ts.net/signup/gitlab/complete")
(def ^:private secondary-redirect "http://127.0.0.1:8065/signup/gitlab/complete")
(def ^:private allowlisted-redirects (str " " primary-redirect " , " secondary-redirect " "))

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- with-oauth-config [cfg f]
  (oauth/reset-state!)
  (binding [oauth/*client-id* (:client-id cfg)
            oauth/*client-secret* (:client-secret cfg)
            oauth/*redirect-uris* (:redirect-uris cfg)
            oauth/*now-ms-fn* (or (:now-fn cfg) #(System/currentTimeMillis))]
    (try (f) (finally (oauth/reset-state!)))))

(defn- default-cfg
  ([] (default-cfg nil))
  ([now-fn]
   {:client-id test-client-id
    :client-secret test-client-secret
    :redirect-uris allowlisted-redirects
    :now-fn now-fn}))

(defn- get-req [uri query-string headers]
  (server/handler {:request-method :get
                   :uri uri
                   :query-string query-string
                   :remote-addr "127.0.0.1"
                   :headers headers}))

(defn- post-token [body-str headers]
  (server/handler {:request-method :post
                   :uri "/oauth/token"
                   :remote-addr "127.0.0.1"
                   :headers headers
                   :body (ByteArrayInputStream. (.getBytes body-str StandardCharsets/UTF_8))}))

(defn- basic-auth-header [id secret]
  (let [raw (str id ":" secret)
        encoded (.encodeToString (Base64/getEncoder) (.getBytes raw StandardCharsets/UTF_8))]
    (str "Basic " encoded)))

(defn- form-token-req [params headers]
  (post-token (codec/form-encode params)
              (merge {"content-type" "application/x-www-form-urlencoded"} headers)))

(defn- expected-48bit-id [email]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256")
                        (.getBytes (str/lower-case email) StandardCharsets/UTF_8))
        value (reduce (fn [acc i]
                        (bit-or (bit-shift-left acc 8)
                                (bit-and (aget digest i) 0xff)))
                      0
                      (range 6))]
    (max 1 value)))

(defn- extract-location-params [resp]
  (let [location (get-in resp [:headers "Location"])
        [base query] (str/split location #"\?" 2)]
    {:base base :params (http/parse-form-urlencoded query)}))

(defn- authorize-owner [owner display-name redirect-uri state]
  (let [headers (cond-> {"tailscale-user-login" owner}
                  display-name (assoc "Tailscale-User-Name" display-name))
        params (cond-> {"response_type" "code"
                        "client_id" test-client-id
                        "redirect_uri" redirect-uri}
                 state (assoc "state" state))]
    (get-req "/oauth/authorize" (codec/form-encode params) headers)))

(defn- assert-no-secret-leaked [resp]
  (is (not (str/includes? (str (:body resp)) test-client-secret)))
  (is (not (str/includes? (str (:headers resp)) test-client-secret))))

(defn- form-exchange-params [code redirect-uri]
  {"grant_type" "authorization_code"
   "code" code
   "redirect_uri" redirect-uri
   "client_id" test-client-id
   "client_secret" test-client-secret})

(defn- assert-user-profile-responses [access-token]
  (let [u1 (get-req "/api/v4/user" nil {"Authorization" (str "Bearer " access-token)
                                        "Tailscale-User-Name" "Spoofed Name"
                                        "Tailscale-User-Login" "mallory@evil.ts.net"})
        u2 (get-req "/api/v4/user" (codec/form-encode {"access_token" access-token}) {})
        expected {:id (expected-48bit-id "alice@example.ts.net")
                  :username "alice"
                  :email "alice@example.ts.net"
                  :name "Alice Example"
                  :state "active"}]
    (is (= 200 (:status u1)))
    (is (= 200 (:status u2)))
    (is (= expected (parse-json u1)))
    (is (= expected (parse-json u2)))
    (is (pos-int? (:id (parse-json u1))))
    (is (<= (:id (parse-json u1)) 281474976710655))))

(defn- assert-token-mismatches-preserve-code [code]
  (let [basic-hdr {"authorization" (basic-auth-header test-client-id test-client-secret)}
        form-base {"grant_type" "authorization_code" "code" code "redirect_uri" secondary-redirect}
        bad-creds [(form-token-req form-base {"authorization" (basic-auth-header test-client-id "wrong")})
                   (form-token-req (assoc form-base "client_id" "wrong" "client_secret" test-client-secret) {})
                   (form-token-req (assoc form-base "client_id" test-client-id "client_secret" test-client-secret)
                                   {"authorization" "Basic not-valid-base64!!!"})]
        bad-reqs [(form-token-req (assoc form-base "redirect_uri" primary-redirect) basic-hdr)
                  (form-token-req (assoc form-base "grant_type" "client_credentials") basic-hdr)
                  (form-token-req (dissoc form-base "code") basic-hdr)]]
    (doseq [r bad-creds]
      (is (= 401 (:status r)))
      (assert-no-secret-leaked r))
    (doseq [r bad-reqs]
      (is (= 400 (:status r)))
      (assert-no-secret-leaked r))))

(defn- assert-concurrent-redemption [code]
  (let [body (codec/form-encode {"grant_type" "authorization_code"
                                 "code" code
                                 "redirect_uri" secondary-redirect})
        hdrs {"content-type" "application/x-www-form-urlencoded"
              "authorization" (basic-auth-header test-client-id test-client-secret)}
        results (->> (range 6)
                     (map (fn [_] (future (post-token body hdrs))))
                     doall
                     (mapv deref))]
    (is (= {200 1 400 5} (frequencies (map :status results))))))

(deftest unconfigured-fails-closed-503
  (doseq [cfg [{:client-id nil :client-secret nil :redirect-uris nil}
               {:client-id test-client-id :client-secret nil :redirect-uris primary-redirect}
               {:client-id test-client-id :client-secret test-client-secret :redirect-uris nil}
               {:client-id test-client-id :client-secret test-client-secret :redirect-uris "javascript:alert(1)"}]]
    (with-oauth-config cfg
      (fn []
        (let [auth-resp (authorize-owner "alice@example.ts.net" "Alice" primary-redirect nil)
              tok-resp (form-token-req {"grant_type" "authorization_code" "code" "abc"} {})]
          (is (= 503 (:status auth-resp)))
          (is (= 503 (:status tok-resp)))
          (is (string? (:error (parse-json auth-resp))))
          (is (string? (:error (parse-json tok-resp))))
          (assert-no-secret-leaked auth-resp)
          (assert-no-secret-leaked tok-resp))))))

(deftest authorize-rejects-unauthenticated-and-invalid-requests
  (with-oauth-config (default-cfg)
    (fn []
      (testing "unauthenticated /oauth/authorize returns 401 without Location or secret"
        (let [resp (get-req "/oauth/authorize"
                            (codec/form-encode {"response_type" "code"
                                                "client_id" test-client-id
                                                "redirect_uri" primary-redirect
                                                "state" "s1"})
                            {})]
          (is (= 401 (:status resp)))
          (is (nil? (get-in resp [:headers "Location"])))
          (is (str/includes? (:error (parse-json resp)) "Tailscale"))
          (assert-no-secret-leaked resp)))

      (testing "untrusted redirect_uri, wrong client_id, and wrong response_type return 400"
        (doseq [params [{"response_type" "token" "client_id" test-client-id "redirect_uri" primary-redirect}
                        {"response_type" "code" "client_id" "wrong-client" "redirect_uri" primary-redirect}
                        {"response_type" "code" "client_id" test-client-id "redirect_uri" "https://evil.example/cb"}
                        {"response_type" "code" "client_id" test-client-id "redirect_uri" (str primary-redirect "/")}
                        {"response_type" "code" "client_id" test-client-id "redirect_uri" (str primary-redirect "?x=1")}]]
          (let [resp (get-req "/oauth/authorize" (codec/form-encode params)
                              {"tailscale-user-login" "alice@example.ts.net"})]
            (is (= 400 (:status resp)))
            (is (nil? (get-in resp [:headers "Location"])))
            (is (string? (:error (parse-json resp))))
            (assert-no-secret-leaked resp)))))))

(deftest happy-path-form-auth-and-replay-rejection
  (with-oauth-config (default-cfg)
    (fn []
      (let [state-val "csrf+token&foo=bar hello"
            auth-resp (authorize-owner "alice@example.ts.net" "Alice Example" primary-redirect state-val)
            {:keys [base params]} (extract-location-params auth-resp)
            code (:code params)
            tok-resp (form-token-req (form-exchange-params code primary-redirect) {})
            tok-body (parse-json tok-resp)
            replay (form-token-req (form-exchange-params code primary-redirect) {})]
        (is (= 302 (:status auth-resp)))
        (is (= "no-store" (get-in auth-resp [:headers "Cache-Control"])))
        (is (= primary-redirect base))
        (is (= state-val (:state params)))
        (assert-no-secret-leaked auth-resp)
        (is (= 200 (:status tok-resp)))
        (is (= "no-store" (get-in tok-resp [:headers "Cache-Control"])))
        (is (= "Bearer" (:token_type tok-body)))
        (is (= 120 (:expires_in tok-body)))
        (assert-no-secret-leaked tok-resp)
        (assert-user-profile-responses (:access_token tok-body))
        (is (= 400 (:status replay)))
        (is (= "invalid_grant" (:error (parse-json replay))))
        (assert-no-secret-leaked replay)))))

(deftest basic-auth-mismatches-and-concurrent-replay
  (with-oauth-config (default-cfg)
    (fn []
      (let [code (get-in (extract-location-params
                          (authorize-owner "alice@example.ts.net" "Alice" secondary-redirect "st"))
                         [:params :code])]
        (assert-token-mismatches-preserve-code code)
        (assert-concurrent-redemption code)))))

(deftest json-body-exchange-and-owner-normalization
  (with-oauth-config (default-cfg)
    (fn []
      (let [code (get-in (extract-location-params
                          (authorize-owner "bob" nil primary-redirect nil))
                         [:params :code])
            tok-resp (post-token (json/generate-string (form-exchange-params code primary-redirect))
                                 {"content-type" "application/json"})
            token (:access_token (parse-json tok-resp))
            user (parse-json (get-req "/api/v4/user" nil {"Authorization" (str "Bearer " token)}))]
        (is (= 200 (:status tok-resp)))
        (is (= "bob@kipina.local" (:email user)))
        (is (= "bob" (:username user)))
        (is (= "bob" (:name user)))
        (is (= (expected-48bit-id "bob@kipina.local") (:id user)))))))

(deftest user-endpoint-rejects-owner-tokens-and-spoofed-headers
  (with-oauth-config (default-cfg)
    (fn []
      (is (= 401 (:status (get-req "/api/v4/user" nil {}))))
      (is (= 401 (:status (get-req "/api/v4/user" nil {"Authorization" "Bearer   "}))))
      (is (= 401 (:status (get-req "/api/v4/user" nil {"Authorization" "Basic abc"}))))
      (is (= 401 (:status (get-req "/api/v4/user" nil {"Tailscale-User-Login" "alice@example.ts.net"
                                                       "Tailscale-User-Name" "Alice"}))))
      (is (= 401 (:status (get-req "/api/v4/user" nil {"Authorization" "Bearer not-an-oauth-token"}))))
      (with-redefs [auth/tokens (fn [] {"owner-static-token-123" "alice"})]
        (let [resp (get-req "/api/v4/user" nil {"Authorization" "Bearer owner-static-token-123"})]
          (is (= "alice" (auth/owner {:headers {"authorization" "Bearer owner-static-token-123"}})))
          (is (= 401 (:status resp)))
          (is (not (str/includes? (:body resp) "owner-static-token-123"))))))))

(deftest expiry-boundaries-and-username-sanitization
  (let [clock (atom 1000000)]
    (with-oauth-config (default-cfg #(deref clock))
      (fn []
        (let [exp-code (get-in (extract-location-params
                                (authorize-owner "alice@example.ts.net" "Alice" primary-redirect "s"))
                               [:params :code])]
          (reset! clock 1060000)
          (is (= 400 (:status (form-token-req (form-exchange-params exp-code primary-redirect) {})))))

        (reset! clock 2000000)
        (let [raw-owner "Alice.Smith+Work_1234567890@Example.ts.net"
              code (get-in (extract-location-params
                            (authorize-owner raw-owner nil primary-redirect "s"))
                           [:params :code])
              tok (:access_token (parse-json (form-token-req (form-exchange-params code primary-redirect) {})))
              user (parse-json (get-req "/api/v4/user" nil {"Authorization" (str "Bearer " tok)}))]
          (is (= "alice.smithwork_123456" (:username user)))
          (is (= (str/lower-case raw-owner) (:email user)))
          (is (= (:username user) (:name user)))
          (is (= (oauth/deterministic-user-id (str/upper-case raw-owner)) (:id user)))
          (reset! clock 2120000)
          (is (= 401 (:status (get-req "/api/v4/user" nil {"Authorization" (str "Bearer " tok)})))))))))
