(ns kipina.auth (:require [clojure.string :as str]))
(defn file-tokens []
  (into {} (map (fn [line] (let [[owner token] (str/split line #"=" 2)] [token owner]))
                (str/split-lines (slurp (System/getenv "KIPINA_TOKENS_PATH"))))))
(defn tokens []
  (let [pairs (str/split (or (System/getenv "KIPINA_TOKENS") "") #",")
        parsed (into {} (keep (fn [pair] (let [[owner token] (str/split pair #"=" 2)] (when token [token owner]))) pairs))
        single (System/getenv "KIPINA_TOKEN")]
    (merge parsed (if single {single (or (System/getenv "KIPINA_OWNER") "owner")} {})
           (if (System/getenv "KIPINA_TOKENS_PATH") (try (file-tokens) (catch Exception _ {})) {}))))
(defn owner [req]
  (let [h (:headers req) authorization (get h "authorization") token (when (and authorization (str/starts-with? authorization "Bearer ")) (subs authorization 7)) ip (:remote-addr req)]
    (or (get (tokens) token)
        (when (and (contains? #{"127.0.0.1" "::1" "0:0:0:0:0:0:0:1"} ip)
                   (not-any? #(get h %) ["x-owner" "x-forwarded-user" "x-tailscale-user"]))
          (get h "tailscale-user-login")))))
