(ns kipina.auth
  (:require [clojure.string :as str]))

(defn- parse-pair [line]
  (let [[owner token] (str/split (str line) #"=" 2)]
    (when (and (not (str/blank? owner)) (not (str/blank? token)))
      [(str/trim token) (str/trim owner)])))

(defn file-tokens []
  (into {} (keep parse-pair (str/split-lines (slurp (System/getenv "KIPINA_TOKENS_PATH"))))))

(defn tokens []
  (let [pairs (str/split (or (System/getenv "KIPINA_TOKENS") "") #",")
        parsed (into {} (keep parse-pair pairs))
        single (not-empty (System/getenv "KIPINA_TOKEN"))
        from-file (if (not-empty (System/getenv "KIPINA_TOKENS_PATH"))
                    (try (file-tokens) (catch Exception _ {}))
                    {})]
    (merge parsed
           (if single {single (or (System/getenv "KIPINA_OWNER") "owner")} {})
           from-file)))

(defn- loopback-ip? [ip]
  (contains? #{"127.0.0.1" "::1" "0:0:0:0:0:0:0:1"} ip))

(defn- private-docker-ip? [ip]
  (and (string? ip)
       (boolean (re-matches #"^(?:10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.).+" ip))))

(defn- tailscale-ip? [ip]
  (and (string? ip)
       (boolean (re-matches #"^(?:100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d+\.\d+|fd7a:115c:a1e0:.*)$" ip))))

(defn- trusted-tailscale-peer? [ip]
  (or (loopback-ip? ip)
      (and (= "1" (System/getenv "KIPINA_TRUST_TAILSCALE_PROXY"))
           (or (private-docker-ip? ip) (tailscale-ip? ip)))))

(defn owner [req]
  (let [h (:headers req)
        authorization (get h "authorization")
        token (when (and authorization (str/starts-with? authorization "Bearer "))
                (str/trim (subs authorization 7)))
        ip (:remote-addr req)]
    (or (when (not (str/blank? token)) (get (tokens) token))
        (when (and (trusted-tailscale-peer? ip)
                   (not-any? #(get h %) ["x-owner" "x-forwarded-user" "x-tailscale-user"]))
          (not-empty (get h "tailscale-user-login"))))))
