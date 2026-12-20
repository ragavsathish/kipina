(ns kipina.ui
  (:require [cheshire.core :as j]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(defn- tokens-file []
  (io/file (or (not-empty (System/getenv "KIPINA_DESIGN_TOKENS_PATH"))
               "../docs/plan/tokens.json")))

(defn- token-val [v]
  (let [raw (:$value v)]
    (or (get-in v [:$value :hex])
        (get-in v [:$value :value])
        (when (string? raw) raw)
        (when (sequential? raw) (str/join ", " raw)))))

(def ^:private color-aliases
  {:bg :canvas
   :surface :surface
   :surface-raised :surface-raised
   :border :border
   :border-strong :border-strong
   :text :text
   :text-muted :text-muted
   :accent :accent
   :accent-strong :accent-strong
   :accent-text :accent-text
   :warning :warning
   :danger :danger
   :info :info
   :focus :focus})

(defn css-vars []
  (let [data (j/parse-string (slurp (tokens-file)) true)
        colors (:color data)
        aliases (into {} (keep (fn [[alias src]]
                                 (when-let [v (get colors src)]
                                   [alias v]))
                               color-aliases))
        flat (merge (dissoc data :color)
                    (into {} (map (fn [[k v]] [(keyword (str "color-" (name k))) v]) colors))
                    aliases
                    {:color-primary (get colors :accent)})]
    (apply str
           (for [[k v] flat
                 :let [val (token-val v)]
                 :when val]
             (str "--" (name k) ":" val (when (number? val) "px") ";")))))

(defn render-html [resource-path]
  (str/replace (slurp (io/resource resource-path)) "VAR" (css-vars)))

(def ^:private asset-types
  {"/assets/kipina.css"      ["public/kipina.css" "text/css; charset=utf-8"]
   "/assets/wav-recorder.js" ["public/wav-recorder.js" "application/javascript; charset=utf-8"]
   "/assets/workspace.js"    ["public/workspace.js" "application/javascript; charset=utf-8"]
   "/assets/voice.js"        ["public/voice.js" "application/javascript; charset=utf-8"]
   "/assets/knowledge.js"    ["public/knowledge.js" "application/javascript; charset=utf-8"]
   "/assets/mcp-app-host.js" ["public/mcp-app-host.js" "application/javascript; charset=utf-8"]
   "/assets/canvas.js"       ["public/canvas.js" "application/javascript; charset=utf-8"]})

(defn asset [uri]
  (when-let [[res-path content-type] (get asset-types uri)]
    {:status 200
     :headers {"Content-Type" content-type "Cache-Control" "no-cache"}
     :body (slurp (io/resource res-path))}))

(defn page []
  (render-html "public/workspace.html"))
