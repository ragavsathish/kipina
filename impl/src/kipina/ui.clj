(ns kipina.ui
  (:require [cheshire.core :as j]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kipina.mattermost :as mattermost]))

(defonce ^:private css-vars-cache (atom nil))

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

(defn- build-css-vars [file]
  (let [data (j/parse-string (slurp file) true)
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

(defn css-vars []
  (let [file (tokens-file)
        path (.getPath file)
        mtime (.lastModified file)
        cached @css-vars-cache]
    (if (and cached (= path (:path cached)) (= mtime (:mtime cached)))
      (:css cached)
      (let [css (build-css-vars file)]
        (reset! css-vars-cache {:path path :mtime mtime :css css})
        css))))

(def ^:private chat-icon-svg
  "<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z\"/></svg>")

(defn- escape-html [value]
  (-> (str value)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")
      (str/replace "'" "&#39;")))

(defn chat-nav-html []
  (if-let [url (mattermost/chat-url)]
    (str "<a class=\"btn nav-icon-collapse\" href=\"" (escape-html url)
         "\" target=\"_blank\" rel=\"noopener noreferrer\" title=\"Chat (Mattermost)\" aria-label=\"Chat\">"
         chat-icon-svg "<span>Chat</span></a>")
    (str "<span class=\"btn nav-icon-collapse\" aria-disabled=\"true\" title=\"Start Mattermost (--profile chat) to enable Chat\">"
         chat-icon-svg "<span>Chat</span></span>")))

(defn render-html [resource-path]
  (-> (slurp (io/resource resource-path))
      (str/replace "CHAT_NAV" (chat-nav-html))
      (str/replace "VAR" (css-vars))))

(def ^:private asset-types
  {"/assets/kipina.css"      ["public/kipina.css" "text/css; charset=utf-8"]
   "/assets/wav-recorder.js" ["public/wav-recorder.js" "application/javascript; charset=utf-8"]
   "/assets/voice-state.js"  ["public/voice-state.js" "application/javascript; charset=utf-8"]
   "/assets/voice-io.js"     ["public/voice-io.js" "application/javascript; charset=utf-8"]
   "/assets/voice-view.js"   ["public/voice-view.js" "application/javascript; charset=utf-8"]
   "/assets/knowledge.js"    ["public/knowledge.js" "application/javascript; charset=utf-8"]
   "/assets/mcp-app-host.js" ["public/mcp-app-host.js" "application/javascript; charset=utf-8"]
   "/assets/canvas-state.js" ["public/canvas-state.js" "application/javascript; charset=utf-8"]
   "/assets/canvas.js"       ["public/canvas.js" "application/javascript; charset=utf-8"]})

(defn asset [uri]
  (when-let [[res-path content-type] (get asset-types uri)]
    {:status 200
     :headers {"Content-Type" content-type "Cache-Control" "no-cache"}
     :body (slurp (io/resource res-path))}))

(defn page []
  (render-html "public/voice.html"))
