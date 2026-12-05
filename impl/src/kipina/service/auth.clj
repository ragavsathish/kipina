(ns kipina.service.auth
  "Identity & Access Boundary (C3 Component: service/auth).
   Authenticates Authorization: Bearer tokens and trusted Tailscale-User-Login proxy headers.
   Strictly rejects unauthenticated requests and spoofed X-Owner headers with HTTP 401."
  (:require [clojure.string :as str]
            [kipina.decider :as decider]))

(def ^:private default-tokens
  {"alice-token" "alice"
   "tok-alice"   "alice"
   "bob-token"   "bob"
   "tok-bob"     "bob"
   "owner-token" "owner"})

(defn parse-token-map
  "Build {token -> owner_id} map from KIPINA_TOKENS / KIPINA_OWNER_TOKEN env vars, or dev defaults."
  []
  (let [env-tokens (System/getenv "KIPINA_TOKENS")
        single-tok (System/getenv "KIPINA_OWNER_TOKEN")
        single-owner (or (decider/normalize-owner (System/getenv "KIPINA_OWNER_ID")) "owner")]
    (cond
      (not (str/blank? env-tokens))
      (into {}
            (for [pair (str/split env-tokens #",")
                  :let [[owner tok] (str/split (str/trim pair) #"=" 2)]
                  :when (and (not (str/blank? owner)) (not (str/blank? tok)))]
              [(str/trim tok) (decider/normalize-owner owner)]))

      (not (str/blank? single-tok))
      {(str/trim single-tok) single-owner}

      :else
      default-tokens)))

(defn loopback-addr? [addr]
  (let [a (str/trim (str addr))]
    (or (= a "127.0.0.1")
        (= a "::1")
        (= a "0:0:0:0:0:0:0:1")
        (= a "localhost")
        (str/starts-with? a "127."))))

(defn proxy-trusted? [req]
  (let [cfg (str/lower-case (str/trim (str (System/getenv "KIPINA_TRUST_TAILSCALE_PROXY"))))
        proxy-secret (System/getenv "KIPINA_PROXY_SECRET")
        req-secret (get-in req [:headers "x-tailscale-proxy-secret"])]
    (and (not= cfg "false")
         (or (= cfg "true")
             (loopback-addr? (:remote-addr req)))
         (or (str/blank? proxy-secret)
             (= proxy-secret req-secret)))))

(defn authenticate
  "Authenticate incoming Ring/http-kit request.
   Returns {:authenticated? true :owner-id <id> :via :bearer|:tailscale}
   or {:authenticated? false :code <string> :message <string>}."
  [req]
  (let [headers (:headers req)
        auth-hdr (get headers "authorization")
        ts-login (get headers "tailscale-user-login")
        x-owner (get headers "x-owner")
        token-map (parse-token-map)
        bearer-owner (when (and (string? auth-hdr)
                                (re-find #"(?i)^bearer\s+(.+)$" (str/trim auth-hdr)))
                       (let [[_ tok] (re-find #"(?i)^bearer\s+(.+)$" (str/trim auth-hdr))]
                         (get token-map (str/trim tok))))
        ts-owner (when (and (not (str/blank? ts-login))
                            (proxy-trusted? req))
                   (decider/normalize-owner ts-login))
        authed-owner (or bearer-owner ts-owner)
        via (cond bearer-owner :bearer ts-owner :tailscale :else nil)]
    (cond
      ;; Missing or invalid credentials
      (nil? authed-owner)
      {:authenticated? false
       :code "Unauthenticated"
       :message "Sign in as the workspace owner to perform this action."}

      ;; Spoofed X-Owner header mismatch
      (and (not (str/blank? x-owner))
           (not= (decider/normalize-owner x-owner) authed-owner))
      {:authenticated? false
       :spoofed? true
       :code "Unauthenticated"
       :message "Spoofed X-Owner header is not accepted."}

      :else
      {:authenticated? true
       :owner-id authed-owner
       :via via})))
