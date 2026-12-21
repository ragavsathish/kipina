(ns kipina.mcp-apps
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(def ^:private csp-header
  "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;")

(def ^:private app-catalog
  [{:resourceUri "ui://diagram/main"
    :modality "diagram"
    :title "Kipinä Diagram"
    :mimeType "text/html;profile=mcp-app"}
   {:resourceUri "ui://slides/main"
    :modality "slides"
    :title "Kipinä Slides"
    :mimeType "text/html;profile=mcp-app"}
   {:resourceUri "ui://canvas/main"
    :modality "canvas"
    :title "Kipinä Editable Canvas"
    :mimeType "text/html;profile=mcp-app"}
   {:resourceUri "ui://audio-transform/main"
    :modality "audio_transform"
    :title "Kipinä Audio Transform"
    :mimeType "text/html;profile=mcp-app"}])

(def ^:private app-by-uri
  (into {} (map (fn [entry] [(:resourceUri entry) entry]) app-catalog)))

(defn- load-asset [path]
  (slurp (io/resource (str "mcp-apps/" path))))

(def ^:private shared-styles (load-asset "styles.css"))
(def ^:private shared-js (load-asset "shared.js"))
(def ^:private diagram-js (load-asset "diagram.js"))
(def ^:private slides-js (load-asset "slides.js"))
(def ^:private editor-js (load-asset "editor.js"))
(def ^:private audio-js (load-asset "audio.js"))

(defn- renderer-bundle [modality]
  (case modality
    "diagram"         (str diagram-js "\nfunction renderView(h,a){window.KipinaDiagram.renderDiagram(h,a);}")
    "slides"          (str diagram-js "\n" slides-js)
    "canvas"          editor-js
    "audio_transform" audio-js))

(defn- init-script [title]
  (str "post({id:1,method:'ui/initialize',params:{protocolVersion:'2025-11-21',"
       "appInfo:{name:'" title "',version:'1.0.0'},"
       "appCapabilities:{tools:{listChanged:false}}}});"))

(defn- app-html [{:keys [modality title]}]
  (str "<!doctype html><html lang='en' data-theme='dark'><head><meta charset='utf-8'>"
       "<meta name='viewport' content='width=device-width,initial-scale=1'>"
       "<title>" title "</title><style>" shared-styles "</style></head><body>"
       "<div class='shell'>"
       "<div id='viewHost'></div>"
       "<div class='util-bar' hidden>"
       "<div class='row'><span class='pill' id='verMeta' hidden>v1</span>"
       "<span id='status' class='status'>Connecting...</span></div>"
       "<div class='row'><button type='button' id='promoteBtn' hidden>Promote insight</button></div>"
       "</div>"
       "<details class='source-toggle' id='sourceToggle' hidden>"
       "<summary>Source</summary><pre class='source-pre' id='sourcePre'></pre></details>"
       "</div>"
       "<script>" shared-js "\n" (renderer-bundle modality) "\n" (init-script title) "</script>"
       "</body></html>"))

(defn list-apps []
  {:status 200
   :body {:apps app-catalog}})

(defn- query-uri-param [request]
  (or (get-in request [:query-params "uri"])
      (get-in request [:query-params :uri])
      (some (fn [part]
              (let [[k v] (str/split part #"=" 2)]
                (when (= "uri" k)
                  (java.net.URLDecoder/decode (or v "") "UTF-8"))))
            (str/split (or (:query-string request) "") #"&"))))

(defn resource [request]
  (let [uri (str/trim (str (or (query-uri-param request) "")))]
    (cond
      (not (str/starts-with? uri "ui://"))
      {:status 400
       :headers {"Content-Type" "application/json"}
       :body {:error "Provide a valid ui:// MCP App resource URI; inspect GET /api/mcp-apps for available URIs."}}
      (not (contains? app-by-uri uri))
      {:status 404
       :headers {"Content-Type" "application/json"}
       :body {:error (str "MCP App resource " uri " was not found. Inspect GET /api/mcp-apps for available URIs.")}}
      :else
      {:status 200
       :headers {"Content-Type" "text/html; charset=utf-8"
                 "Cache-Control" "no-store"
                 "Content-Security-Policy" csp-header}
       :body (app-html (get app-by-uri uri))})))
