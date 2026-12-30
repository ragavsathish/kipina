(ns kipina.oauth
  (:require [clojure.string :as str]
            [kipina.http :as http])
  (:import [java.net URLEncoder]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest SecureRandom]
           [java.util Base64]))

(def ^:dynamic *client-id* ::unset)
(def ^:dynamic *client-secret* ::unset)
(def ^:dynamic *redirect-uris* ::unset)
(def ^:dynamic *now-ms-fn* #(System/currentTimeMillis))

(def ^:private code-ttl-ms 60000)
(def ^:private token-ttl-secs 120)
(def ^:private token-ttl-ms (* token-ttl-secs 1000))
(def ^:private token-bytes-len 32)
(def ^:private max-username-len 22)

(def ^:private unconfigured-msg
  "Single sign-on is not configured for this workspace. Complete the sign-on setup and try again.")
(def ^:private unauthorized-user-msg
  "Your sign-on session is missing, invalid, or expired. Sign in again to continue.")

(defonce ^:private rng (SecureRandom.))
(defonce ^:private auth-codes (atom {}))
(defonce ^:private access-tokens (atom {}))

(defn reset-state! []
  (reset! auth-codes {})
  (reset! access-tokens {}))

(defn- config-val [dyn-val env-name]
  (http/blank->nil (if (= dyn-val ::unset) (System/getenv env-name) dyn-val)))

(defn- parse-redirect-uris [raw]
  (when raw
    (into #{} (keep http/sanitize-http-url (str/split raw #",")))))

(defn- oauth-config []
  (let [client-id (config-val *client-id* "KIPINA_OAUTH_CLIENT_ID")
        client-secret (config-val *client-secret* "KIPINA_OAUTH_CLIENT_SECRET")
        redirects (parse-redirect-uris (config-val *redirect-uris* "KIPINA_OAUTH_REDIRECT_URI"))]
    (when (and client-id client-secret (seq redirects))
      {:client-id client-id
       :client-secret client-secret
       :redirect-uris redirects})))

(defn- no-store-json [status payload]
  (assoc-in (http/json-response status payload) [:headers "Pragma"] "no-cache"))

(defn- token-error [status err description]
  (no-store-json status {:error err :error_description description}))

(defn- random-token []
  (let [buf (byte-array token-bytes-len)]
    (.nextBytes rng buf)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) buf)))

(defn- sha256-bytes ^bytes [^String text]
  (.digest (MessageDigest/getInstance "SHA-256")
           (.getBytes text StandardCharsets/UTF_8)))

(defn- token-key [raw-token]
  (.encodeToString (.withoutPadding (Base64/getUrlEncoder))
                   (sha256-bytes (str raw-token))))

(defn deterministic-user-id [email]
  (let [digest (sha256-bytes (str/lower-case (str/trim (str email))))
        prefix (reduce (fn [acc idx]
                         (bit-or (bit-shift-left acc 8)
                                 (bit-and (aget digest idx) 0xff)))
                       0
                       (range 6))]
    (max 1 prefix)))

(defn- owner-email [owner]
  (let [normalized (str/lower-case (str/trim (str owner)))]
    (if (str/includes? normalized "@")
      normalized
      (str normalized "@kipina.local"))))

(defn- sanitize-username [email]
  (let [local (first (str/split email #"@" 2))
        cleaned (str/replace (str/lower-case local) #"[^a-z0-9._-]" "")
        base (if (str/blank? cleaned) "owner" cleaned)]
    (subs base 0 (min max-username-len (count base)))))

(defn- build-user-profile [req]
  (let [email (owner-email (:owner req))
        username (sanitize-username email)
        display-name (or (http/header-ci (:headers req) "tailscale-user-name") username)]
    {:id (deterministic-user-id email)
     :username username
     :email email
     :name display-name
     :state "active"}))

(defn- prune-expired [entries now]
  (into {} (filter (fn [[_ v]] (> (:expires-at v) now)) entries)))

(defn- encode-query-val [value]
  (str/replace (URLEncoder/encode (str value) StandardCharsets/UTF_8) "+" "%20"))

(defn- redirect-location [redirect-uri code state]
  (let [sep (if (str/includes? redirect-uri "?") "&" "?")
        base (str redirect-uri sep "code=" (encode-query-val code))]
    (if (http/blank->nil state)
      (str base "&state=" (encode-query-val state))
      base)))

(defn- validate-authorize-params [cfg params]
  (let [response-type (:response_type params)
        client-id (:client_id params)
        redirect-uri (:redirect_uri params)]
    (cond
      (not= "code" response-type)
      {:error "Unsupported sign-on request. Only authorization code sign-on is supported."}

      (not (http/constant-time-eq? (:client-id cfg) (or client-id "")))
      {:error "Unrecognized sign-on application. Check the configured client identifier and try again."}

      (not (contains? (:redirect-uris cfg) redirect-uri))
      {:error "The requested return address is not allowed for this workspace."}

      :else nil)))

(defn- issue-code! [client-id redirect-uri user]
  (let [code (random-token)
        now (*now-ms-fn*)
        entry {:client-id client-id
               :redirect-uri redirect-uri
               :user user
               :expires-at (+ now code-ttl-ms)}]
    (swap! auth-codes (fn [codes]
                        (assoc (prune-expired codes now) (token-key code) entry)))
    code))

(defn authorize [req]
  (if-let [cfg (oauth-config)]
    (let [params (http/parse-query-map req)]
      (if-let [err (validate-authorize-params cfg params)]
        (no-store-json 400 err)
        (let [redirect-uri (:redirect_uri params)
              code (issue-code! (:client-id cfg) redirect-uri (build-user-profile req))
              location (redirect-location redirect-uri code (:state params))]
          {:status 302
           :headers {"Location" location
                     "Cache-Control" "no-store"
                     "Pragma" "no-cache"}
           :body ""})))
    (no-store-json 503 {:error unconfigured-msg})))

(defn- parse-token-body [req]
  (let [raw (http/read-body-string req)
        ct (some-> (http/header-ci (:headers req) "content-type") str/lower-case (or ""))]
    (cond
      (str/blank? raw) {}
      (str/includes? ct "application/x-www-form-urlencoded") (http/parse-form-urlencoded raw)
      (str/includes? ct "json") (or (http/parse-json-map raw) {})
      (str/starts-with? (str/triml raw) "{") (or (http/parse-json-map raw) {})
      :else (http/parse-form-urlencoded raw))))

(defn- parse-basic-auth [auth-header]
  (when-let [[_ encoded] (re-find #"(?i)^Basic\s+(.+)$" auth-header)]
    (try
      (let [decoded (String. (.decode (Base64/getDecoder) (str/trim encoded)) StandardCharsets/UTF_8)
            parts (str/split decoded #":" 2)]
        (when (= 2 (count parts))
          {:client-id (first parts) :client-secret (second parts)}))
      (catch IllegalArgumentException _ nil))))

(defn- extract-client-creds [req params]
  (if-let [auth-header (http/header-ci (:headers req) "authorization")]
    (if (re-find #"(?i)^Basic\b" auth-header)
      (parse-basic-auth auth-header)
      {:client-id (:client_id params) :client-secret (:client_secret params)})
    {:client-id (:client_id params) :client-secret (:client_secret params)}))

(defn- valid-client? [cfg creds]
  (let [cid (:client-id creds)
        secret (:client-secret creds)
        id-ok? (http/constant-time-eq? (:client-id cfg) (or cid ""))
        secret-ok? (http/constant-time-eq? (:client-secret cfg) (or secret ""))]
    (and (string? cid) (string? secret) id-ok? secret-ok?)))

(defn- matching-code-entry? [entry client-id redirect-uri now]
  (and entry
       (> (:expires-at entry) now)
       (http/constant-time-eq? (:client-id entry) client-id)
       (= (:redirect-uri entry) redirect-uri)))

(defn- consume-code! [code client-id redirect-uri]
  (let [k (token-key code)
        now (*now-ms-fn*)
        [before _] (swap-vals! auth-codes
                               (fn [codes]
                                 (let [pruned (prune-expired codes now)
                                       entry (get pruned k)]
                                   (if (matching-code-entry? entry client-id redirect-uri now)
                                     (dissoc pruned k)
                                     pruned))))
        entry (get before k)]
    (when (matching-code-entry? entry client-id redirect-uri now)
      entry)))

(defn- issue-access-token! [user]
  (let [token (random-token)
        now (*now-ms-fn*)
        entry {:user user :expires-at (+ now token-ttl-ms)}]
    (swap! access-tokens (fn [tokens]
                           (assoc (prune-expired tokens now) (token-key token) entry)))
    token))

(defn- exchange-code [cfg params]
  (let [grant-type (:grant_type params)
        code (http/blank->nil (:code params))
        redirect-uri (http/blank->nil (:redirect_uri params))]
    (cond
      (not= "authorization_code" grant-type)
      (token-error 400 "unsupported_grant_type" "Only authorization code exchanges are supported.")

      (or (nil? code) (nil? redirect-uri))
      (token-error 400 "invalid_request" "Authorization code and return address are required.")

      :else
      (if-let [entry (consume-code! code (:client-id cfg) redirect-uri)]
        (no-store-json 200 {:access_token (issue-access-token! (:user entry))
                            :token_type "Bearer"
                            :expires_in token-ttl-secs
                            :scope "read_user"})
        (token-error 400 "invalid_grant"
                     "This sign-on code is invalid, expired, already used, or does not match the return address. Start sign-on again.")))))

(defn token [req]
  (if-let [cfg (oauth-config)]
    (let [params (parse-token-body req)
          creds (extract-client-creds req params)]
      (if (valid-client? cfg creds)
        (exchange-code cfg params)
        (token-error 401 "invalid_client"
                     "Sign-on client credentials were not accepted. Check the client identifier and secret and try again.")))
    (no-store-json 503 {:error unconfigured-msg})))

(defn- extract-access-token [req]
  (if-let [auth-header (http/header-ci (:headers req) "authorization")]
    (when-let [[_ tok] (re-find #"(?i)^Bearer\s+(.+)$" auth-header)]
      (http/blank->nil tok))
    (http/blank->nil (http/query-param req "access_token"))))

(defn user-info [req]
  (let [now (*now-ms-fn*)
        raw-token (extract-access-token req)
        entry (when raw-token
                (get (swap! access-tokens prune-expired now) (token-key raw-token)))]
    (if entry
      (no-store-json 200 (:user entry))
      (no-store-json 401 {:error unauthorized-user-msg}))))
