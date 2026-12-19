(ns kipina.voice-stream-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [is]]
            [kipina.auth :as auth]
            [kipina.server :as server]
            [kipina.voice-proxy :as voice-proxy])
  (:import [java.io BufferedReader ByteArrayInputStream InputStreamReader]
           [java.net InetAddress ServerSocket URI]
           [java.net.http HttpClient WebSocket WebSocket$Listener]
           [java.nio ByteBuffer]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util Base64]
           [java.util.concurrent LinkedBlockingQueue TimeUnit]))

(defn- ws-accept-key [client-key]
  (let [raw (str client-key "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
        digest (.digest (MessageDigest/getInstance "SHA-1") (.getBytes raw StandardCharsets/UTF_8))]
    (.encodeToString (Base64/getEncoder) digest)))

(defn- write-ws-text! [out payload]
  (let [data (.getBytes (json/generate-string payload) StandardCharsets/UTF_8)
        size (alength data)
        header (if (< size 126)
                 (byte-array [(unchecked-byte 0x81) (unchecked-byte size)])
                 (byte-array [(unchecked-byte 0x81) (unchecked-byte 126)
                              (unchecked-byte (bit-shift-right size 8))
                              (unchecked-byte (bit-and size 0xff))]))]
    (.write out header)
    (.write out data)
    (.flush out)))

(defn- read-header-map [^BufferedReader reader]
  (loop [headers {}]
    (let [line (.readLine reader)]
      (cond
        (or (nil? line) (.isEmpty line)) headers
        (.contains line ":") (let [[k v] (str/split line #":" 2)]
                               (recur (assoc headers (str/lower-case (.trim k)) (.trim v))))
        :else (recur headers)))))

(defn- read-http-request [in]
  (let [reader (BufferedReader. (InputStreamReader. in StandardCharsets/UTF_8))
        request-line (.readLine reader)]
    (when request-line
      {:line request-line :headers (read-header-map reader)})))

(defn- send-features-json! [out]
  (let [body (.getBytes (json/generate-string
                         {:audioLocalOnly true
                          :sttProvider "parakeet"
                          :whisperFallbackEnabled false
                          :audioFilter {:name "rnnoise"
                                        :ready true
                                        :supported ["voxlock" "rnnoise"]
                                        :readiness {:voxlock false :rnnoise true}
                                        :reasons {:voxlock "enrollment sample missing or invalid"}}})
                        StandardCharsets/UTF_8)
        head (.getBytes (str "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                             "Content-Length: " (alength body) "\r\nConnection: close\r\n\r\n")
                        StandardCharsets/UTF_8)]
    (.write out head)
    (.write out body)
    (.flush out)))

(defn- send-scripted-events! [out]
  (write-ws-text! out {:type "ready" :inputFilter "rnnoise" :turnDetector "LocalSmartTurnAnalyzerV3"})
  (write-ws-text! out {:type "vad" :state "speaking"})
  (write-ws-text! out {:type "turn_complete" :phase "thinking" :turnDetector "LocalSmartTurnAnalyzerV3"})
  (write-ws-text! out {:type "transcript"
                       :text "live ws ok"
                       :provider "parakeet"
                       :inputFilter "rnnoise"
                       :turnDetector "LocalSmartTurnAnalyzerV3"
                       :filterMetrics {:latencyMs 3.3 :suppressionDb 6.1 :droppedChunks 0}}))

(defn- send-ws-stream! [out hdrs received]
  (reset! received hdrs)
  (let [accept (ws-accept-key (get hdrs "sec-websocket-key"))]
    (.write out (.getBytes (str "HTTP/1.1 101 Switching Protocols\r\n"
                                "Upgrade: websocket\r\n"
                                "Connection: Upgrade\r\n"
                                "Sec-WebSocket-Accept: " accept "\r\n\r\n")
                           StandardCharsets/UTF_8))
    (.flush out)
    (send-scripted-events! out)
    (Thread/sleep 250)))

(defn- serve-ws-loop! [^ServerSocket srv received]
  (try
    (while (not (.isClosed srv))
      (with-open [sock (.accept srv)]
        (when-let [{:keys [line headers]} (read-http-request (.getInputStream sock))]
          (let [out (.getOutputStream sock)]
            (if (str/includes? line " /api/features")
              (send-features-json! out)
              (send-ws-stream! out headers received))))))
    (catch Exception _ nil)))

(defn- start-ws-echo-sidecar []
  (let [srv (ServerSocket. 0 10 (InetAddress/getByName "127.0.0.1"))
        received (atom nil)]
    {:server srv
     :port (.getLocalPort srv)
     :headers received
     :worker (future (serve-ws-loop! srv received))}))

(defn- collect-ws-messages [uri]
  (let [queue (LinkedBlockingQueue.)
        buf (StringBuilder.)
        listener (reify WebSocket$Listener
                   (onOpen [_ ws] (.request ws 1))
                   (onText [_ ws data last?]
                     (.append buf data)
                     (when last?
                       (.offer queue (json/parse-string (.toString buf) true))
                       (.setLength buf 0))
                     (.request ws 1)
                     nil)
                   (onClose [_ _ _ _] nil)
                   (onError [_ _ _] nil))
        ws (.get (.buildAsync (.newWebSocketBuilder (HttpClient/newHttpClient)) (URI/create uri) listener)
                 5 TimeUnit/SECONDS)]
    (.sendBinary ws (ByteBuffer/wrap (byte-array 640)) true)
    (let [msgs (vec (repeatedly 4 #(.poll queue 5 TimeUnit/SECONDS)))]
      (try (.get (.sendClose ws WebSocket/NORMAL_CLOSURE "done") 2 TimeUnit/SECONDS)
           (catch Exception _ (.abort ws)))
      msgs)))

(defn- stream-req [headers qs]
  {:request-method :get
   :uri "/api/voice/stream"
   :query-string qs
   :remote-addr "127.0.0.1"
   :headers headers
   :body (ByteArrayInputStream. (byte-array 0))})

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- assert-unready-response [resp]
  (let [body (parse-json resp)]
    (is (= 503 (:status resp)))
    (is (= ["rnnoise"] (:readyAlternatives body)))
    (is (= ["StartVoiceSession" "ReadVoiceDiagnostics"] (:offers body)))))

(defn- assert-stopped-and-bad-filter [alice vs-id stopped-id]
  (let [stopped (server/route (stream-req alice (str "voiceSessionId=" stopped-id)))
        bad-flt (server/route (stream-req alice (str "voiceSessionId=" vs-id "&inputFilter=bogus")))
        no-ws (server/route (stream-req alice (str "voiceSessionId=" vs-id "&inputFilter=rnnoise")))]
    (is (= 409 (:status stopped)))
    (is (= ["StartVoiceSession"] (:offers (parse-json stopped))))
    (is (= 400 (:status bad-flt)))
    (is (= 400 (:status no-ws)))))

(defn verify-guards! [vs-id stopped-id]
  (let [alice {"tailscale-user-login" "alice"}
        bob {"tailscale-user-login" "bob"}]
    (is (= 401 (:status (server/route (stream-req {} (str "voiceSessionId=" vs-id))))))
    (is (= 404 (:status (server/route (stream-req bob (str "voiceSessionId=" vs-id))))))
    (assert-stopped-and-bad-filter alice vs-id stopped-id)
    (assert-unready-response (server/route (stream-req alice (str "voiceSessionId=" vs-id "&inputFilter=voxlock"))))
    (with-redefs [auth/tokens (constantly {"alice-ws-tok" "alice"})]
      (is (nil? (auth/owner (assoc (stream-req {"upgrade" "websocket"} "token=alice-ws-tok") :uri "/api/workspace"))))
      (is (nil? (auth/owner (stream-req {} "token=alice-ws-tok"))))
      (is (= "alice" (auth/owner (stream-req {"upgrade" "websocket"} "token=alice-ws-tok")))))))

(defn- assert-live-diagnostics [vs-id latest]
  (is (= vs-id (:voiceSessionId latest)))
  (is (= 3.3 (:latencyMs latest)))
  (is (= 6.1 (:suppressionDb latest)))
  (is (= 0 (:droppedChunks latest))))

(defn verify-live-bridge! [start-vs! stop-vs! latest-diag]
  (let [echo (start-ws-echo-sidecar)
        http-stop (atom nil)
        sidecar-url (str "http://127.0.0.1:" (:port echo))]
    (try
      (with-redefs [auth/tokens (constantly {"alice-ws-tok" "alice"})
                    voice-proxy/sidecar-base-url (constantly sidecar-url)
                    voice-proxy/sidecar-token (constantly "sidecar-test-token")]
        (binding [voice-proxy/*sidecar-url* sidecar-url
                  voice-proxy/*sidecar-token* "sidecar-test-token"]
          (let [srv (server/start! 0)
                port (:local-port (meta srv))
                vs-id (start-vs! "rnnoise")
                url (str "ws://127.0.0.1:" port "/api/voice/stream?voiceSessionId=" vs-id "&inputFilter=rnnoise&token=alice-ws-tok")]
            (reset! http-stop srv)
            (let [msgs (collect-ws-messages url)]
              (is (= ["ready" "vad" "turn_complete" "transcript"] (map :type msgs)))
              (is (= "LocalSmartTurnAnalyzerV3" (:turnDetector (nth msgs 3))))
              (is (= "sidecar-test-token" (get @(:headers echo) "x-voice-sidecar-token")))
              (stop-vs! vs-id)
              (assert-live-diagnostics vs-id (latest-diag))))))
      (finally
        (when-let [stop-fn @http-stop] (stop-fn :timeout 200))
        (.close ^ServerSocket (:server echo))))))
