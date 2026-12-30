(ns kipina.events
  (:require [cheshire.core :as json]
            [org.httpkit.server :as http]))

(defonce ^:private subscribers (atom {}))
(defonce ^:private sse-clients (atom {}))

(defn subscribe!
  ([topic handler-fn]
   (subscribe! topic handler-fn handler-fn))
  ([topic sub-key handler-fn]
   (swap! subscribers assoc-in [topic sub-key] handler-fn)))

(defn reset-subscribers! []
  (reset! subscribers {}))

(defn publish! [topic event]
  (doseq [handler-fn (vals (get @subscribers topic))]
    (try
      (handler-fn event)
      (catch Throwable _ nil))))

(defn format-sse-frame [event-name data]
  (str "event: " event-name "\ndata: " (json/generate-string data) "\n\n"))

(defn register-sse-client! [owner ch]
  (swap! sse-clients update owner (fnil conj #{}) ch))

(defn unregister-sse-client! [owner ch]
  (swap! sse-clients
         (fn [m]
           (let [next-set (disj (get m owner #{}) ch)]
             (if (empty? next-set)
               (dissoc m owner)
               (assoc m owner next-set))))))

(defn broadcast-owner! [owner event-name data]
  (when (and owner (seq (get @sse-clients owner)))
    (let [frame (format-sse-frame event-name data)]
      (doseq [ch (get @sse-clients owner)]
        (try
          (when-not (http/send! ch frame false)
            (unregister-sse-client! owner ch))
          (catch Throwable _
            (unregister-sse-client! owner ch)))))))

(def ^:private sse-headers
  {"Content-Type" "text/event-stream; charset=utf-8"
   "Cache-Control" "no-store"
   "Connection" "keep-alive"
   "X-Accel-Buffering" "no"})

(defn sse-handler [req]
  (let [owner (:owner req)]
    (http/as-channel
     req
     {:on-open (fn [ch]
                 (register-sse-client! owner ch)
                 (http/send! ch {:status 200
                                 :headers sse-headers
                                 :body ": connected\n\n"}
                             false))
      :on-close (fn [ch _status]
                  (unregister-sse-client! owner ch))})))

(defn- publish-canvas-sse [event-type canvas-body]
  (when-let [owner (:owner canvas-body)]
    (let [canvas-id (or (:canvasId canvas-body) (:id canvas-body))]
      (broadcast-owner! owner "canvas"
                        {:eventType event-type
                         :canvasId canvas-id
                         :id canvas-id
                         :version (or (:version canvas-body) (:currentVersion canvas-body) 1)
                         :modality (:modality canvas-body)
                         :title (:title canvas-body)
                         :resourceUri (:resourceUri canvas-body)}))))

(defn register-sse-subscribers! []
  (subscribe! :canvas/created ::sse-canvas-created #(publish-canvas-sse "CanvasCreated" %))
  (subscribe! :canvas/updated ::sse-canvas-updated #(publish-canvas-sse "CanvasVersionSaved" %)))
