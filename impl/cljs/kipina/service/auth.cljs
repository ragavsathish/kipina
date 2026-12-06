(ns kipina.service.auth
  (:require ["node:fs" :refer [readFileSync existsSync]]))

(defn add-owner-token! [token->owner owner token]
  (let [o (.trim (str (or owner "")))
        t (.trim (str (or token "")))]
    (when (and (not= o "") (not= t ""))
      (.set token->owner t o))))

(defn parse-raw-tokens! [token->owner raw]
  (let [trimmed (.trim (str (or raw "")))]
    (when (not= trimmed "")
      (if (.startsWith trimmed "{")
        (let [parsed (js/JSON.parse trimmed)
              obj (or (.-tokens parsed) parsed)]
          (doseq [k (js/Object.keys obj)]
            (add-owner-token! token->owner k (aget obj k))))
        (doseq [part (.split trimmed (js/RegExp. "[,\\n]"))]
          (let [line (.trim part)]
            (when (and (not= line "") (not (.startsWith line "#")))
              (let [eq-idx (.indexOf line "=")]
                (when (> eq-idx 0)
                  (add-owner-token! token->owner
                                    (.slice line 0 eq-idx)
                                    (.slice line (inc eq-idx))))))))))))

(defn load-token-map [env]
  (let [token->owner (js/Map.)
        tokens-env (.-KIPINA_TOKENS env)
        tokens-path (.-KIPINA_TOKENS_PATH env)]
    (when (and tokens-path (existsSync tokens-path))
      (parse-raw-tokens! token->owner (readFileSync tokens-path "utf8")))
    (when tokens-env
      (parse-raw-tokens! token->owner tokens-env))
    (when (zero? (.-size token->owner))
      (.set token->owner "owner-token" "owner"))
    token->owner))

(defn loopback-address? [addr]
  (if (nil? addr)
    false
    (let [s (.trim (str addr))]
      (or (= s "127.0.0.1")
          (= s "::1")
          (= s "::ffff:127.0.0.1")
          (= s "localhost")))))

(defn parse-cookie-token [cookie-hdr]
  (when (and cookie-hdr (not= cookie-hdr ""))
    (let [parts (.split (str cookie-hdr) ";")]
      (loop [i 0]
        (if (>= i (.-length parts))
          nil
          (let [kv (.trim (aget parts i))]
            (if (.startsWith kv "kipina_token=")
              (js/decodeURIComponent (.slice kv (.-length "kipina_token=")))
              (recur (inc i)))))))))

(defn authenticate-request [req token->owner]
  (let [headers (or (.-headers req) #js {})
        auth-hdr (aget headers "authorization")
        ts-login (aget headers "tailscale-user-login")
        spoof-owner (aget headers "x-owner")
        cookie-hdr (aget headers "cookie")
        remote-addr (or (and (.-socket req) (.-remoteAddress (.-socket req)))
                        (.-remoteAddress req))
        trust-ts (not= (.-KIPINA_TRUST_TAILSCALE js/process.env) "false")]
    (cond
      (and spoof-owner (not= (.trim (str spoof-owner)) ""))
      {:authenticated false :reason "SpoofedOwnerHeader"}

      (and auth-hdr (= (js/typeof auth-hdr) "string") (.startsWith (.toLowerCase auth-hdr) "bearer "))
      (let [token (.trim (.slice auth-hdr 7))
            owner (.get token->owner token)]
        (if owner
          {:authenticated true :ownerId owner :via "bearer"}
          {:authenticated false :reason "InvalidBearerToken"}))

      (and trust-ts ts-login (not= (.trim (str ts-login)) "") (loopback-address? remote-addr))
      {:authenticated true :ownerId (.trim (str ts-login)) :via "tailscale"}

      :else
      (let [cookie-tok (parse-cookie-token cookie-hdr)
            cookie-owner (when cookie-tok (.get token->owner cookie-tok))]
        (if cookie-owner
          {:authenticated true :ownerId cookie-owner :via "cookie"}
          {:authenticated false
           :reason (if spoof-owner "SpoofedOwnerHeader" "Unauthenticated")})))))
