(ns kipina.voice-stream
  (:require [clojure.string :as str]
            [kipina.http :as http]
            [kipina.voice :as voice]
            [kipina.voice-proxy :as voice-proxy]
            [org.httpkit.server :as http-kit])
  (:import [java.net URI URLEncoder]
           [java.net.http WebSocket WebSocket$Listener]
           [java.nio ByteBuffer]
           [java.util.concurrent CompletableFuture TimeUnit]
           [java.util.function Function]))

(def ^:private max-pending-frames 32)
(def ^:private metrics-event-types #{"transcript" "transcript_empty"})

(defn- stopped-message [vs]
  (if-let [reason (http/blank->nil (:stop_reason vs))]
    (str "Voice session is stopped (" reason "). Start a new voice session to continue.")
    "Voice session is stopped. Start a new voice session to continue."))

(defn- filter-error-body [checked]
  (cond-> {:error (:error checked)}
    (:reason checked) (assoc :reason (:reason checked))
    (contains? checked :readyAlternatives) (assoc :readyAlternatives (:readyAlternatives checked))
    (:offers checked) (assoc :offers (:offers checked))))

(defn- ws-upgrade? [req]
  (= "websocket"
     (some-> (http/header-ci (:headers req) "upgrade") str/lower-case)))

(defn- encode-param [value]
  (URLEncoder/encode (str value) "UTF-8"))

(defn- upstream-uri [input-filter voice-session-id]
  (let [base (voice-proxy/sidecar-base-url)
        ws-base (-> base
                    (str/replace #"^https://" "wss://")
                    (str/replace #"^http://" "ws://"))]
    (URI/create
     (str ws-base "/api/stream?inputFilter=" (encode-param input-filter)
          "&voiceSessionId=" (encode-param voice-session-id)))))

(defn- record-transcript-metrics! [voice-session-id raw-text]
  (when-let [parsed (http/parse-json-map raw-text)]
    (when (and (contains? metrics-event-types (:type parsed))
               (map? (:filterMetrics parsed)))
      (voice/record-session-metrics! voice-session-id (:filterMetrics parsed)))))

(defn- forward-upstream-text! [state voice-session-id text]
  (record-transcript-metrics! voice-session-id text)
  (let [client (:client (swap! state
                               (fn [s]
                                 (if (or (:client s) (:closed s) (>= (count (:pending s)) max-pending-frames))
                                   s
                                   (update s :pending conj text)))))]
    (when client
      (http-kit/send! client text))))

(defn- close-client! [state]
  (let [prev (first (swap-vals! state assoc :closed true))]
    (when-let [client (:client prev)]
      (http-kit/close client))))

(defn- upstream-listener [state voice-session-id]
  (let [buf (StringBuilder.)]
    (reify WebSocket$Listener
      (onOpen [_ ws]
        (.request ws 1))
      (onText [_ ws data last?]
        (.append buf data)
        (when last?
          (let [complete (.toString buf)]
            (.setLength buf 0)
            (forward-upstream-text! state voice-session-id complete)))
        (.request ws 1)
        nil)
      (onBinary [_ ws _data _last?]
        (.request ws 1)
        nil)
      (onClose [_ _ws _status _reason]
        (close-client! state)
        nil)
      (onError [_ _ws _err]
        (close-client! state)))))

(defn- connect-upstream [uri listener]
  (let [builder (.newWebSocketBuilder http/client)]
    (when-let [token (voice-proxy/sidecar-token)]
      (.header builder "X-Voice-Sidecar-Token" token))
    (.get (.buildAsync builder uri listener) 5 TimeUnit/SECONDS)))

(defn- enqueue-send! [send-chain action-fn]
  (swap! send-chain
         (fn [^CompletableFuture prev]
           (.thenCompose
            (.exceptionally prev (reify Function (apply [_ _] nil)))
            (reify Function
              (apply [_ _]
                (try
                  (or (action-fn) (CompletableFuture/completedFuture nil))
                  (catch Exception _
                    (CompletableFuture/completedFuture nil)))))))))

(defn- close-upstream! [^WebSocket upstream]
  (try
    (.sendClose upstream WebSocket/NORMAL_CLOSURE "client closed")
    (catch Exception _
      (.abort upstream))))

(defn- attach-client! [state ch]
  (let [prev (first (swap-vals! state (fn [s] (assoc s :client ch :pending []))))]
    (doseq [msg (:pending prev)]
      (http-kit/send! ch msg))
    (when (:closed prev)
      (http-kit/close ch))))

(defn- forward-client-msg! [send-chain ^WebSocket upstream msg]
  (cond
    (bytes? msg)
    (enqueue-send! send-chain #(.sendBinary upstream (ByteBuffer/wrap ^bytes msg) true))
    (string? msg)
    (enqueue-send! send-chain #(.sendText upstream ^String msg true))))

(defn- bridge-channel [req state ^WebSocket upstream]
  (let [send-chain (atom (CompletableFuture/completedFuture nil))]
    (http-kit/as-channel
     req
     {:on-open (fn [ch] (attach-client! state ch))
      :on-receive (fn [_ch msg] (forward-client-msg! send-chain upstream msg))
      :on-close (fn [_ch _status]
                  (swap! state assoc :closed true :client nil)
                  (enqueue-send! send-chain #(close-upstream! upstream)))})))

(defn- open-bridge [req vs input-filter]
  (let [voice-session-id (:id vs)
        state (atom {:client nil :pending [] :closed false})
        uri (upstream-uri input-filter voice-session-id)]
    (try
      (let [upstream (connect-upstream uri (upstream-listener state voice-session-id))]
        (bridge-channel req state upstream))
      (catch Exception _
        (http/json-response 503 {:error "Voice streaming audio service is unavailable. Check that the local voice service is running and inspect GET /api/voice/features." :provider "parakeet"})))))

(defn- validate-session [req owner]
  (let [sid (http/blank->nil (http/query-param req "voiceSessionId"))
        vs (when sid (voice/session sid owner))]
    (cond
      (nil? vs) {:error (http/json-response 404 {:error "Voice session was not found for this owner."})}
      (= "stopped" (:state vs)) {:error (http/json-response 409 {:error (stopped-message vs)
                                                                 :offers ["StartVoiceSession"]})}
      :else {:session vs})))

(defn handle [req owner]
  (let [validated (validate-session req owner)]
    (if-let [err (:error validated)]
      err
      (let [vs (:session validated)
            chosen (or (http/blank->nil (http/query-param req "inputFilter"))
                       (http/blank->nil (:input_filter vs))
                       voice/default-filter)
            checked (voice-proxy/validate-input-filter chosen)]
        (cond
          (not (:ok checked)) (http/json-response (:status checked) (filter-error-body checked))
          (not (ws-upgrade? req)) (http/json-response 400 {:error "WebSocket upgrade required."})
          :else (open-bridge req vs (:filter checked)))))))
