(ns kipina.acp
  "Agent Client Protocol (ACP) JSON-RPC 2.0 stdio client for Kipinä Bounded Context #4.
   Spawns the configured ACP agent via KIPINA_ACP_CMD, drives the
   initialize -> session/new -> session/prompt handshake over NDJSON stdio,
   and streams session/update notifications to callers."
  (:require ["node:child_process" :refer [spawn]]
            ["node:readline" :refer [createInterface]]))

(defn get-acp-command []
  (let [raw (.trim (str (or (.-KIPINA_ACP_CMD js/process.env) "")))]
    (when (not= raw "")
      raw)))

(defn acp-configured? []
  (boolean (get-acp-command)))

(defn parse-command
  "Parse a command line string into [bin args] respecting single/double quotes."
  [cmd-str]
  (let [s (.trim (str (or cmd-str "")))]
    (if (= s "")
      nil
      (let [tokens #js []
            cur (atom "")
            in-token (atom false)
            quote-char (atom nil)
            escaped (atom false)
            len (.-length s)]
        (dotimes [i len]
          (let [ch (.charAt s i)]
            (cond
              @escaped
              (do
                (swap! cur str ch)
                (reset! in-token true)
                (reset! escaped false))

              (and (= ch "\\") (not= @quote-char "'"))
              (do
                (reset! escaped true)
                (reset! in-token true))

              @quote-char
              (if (= ch @quote-char)
                (reset! quote-char nil)
                (swap! cur str ch))

              (or (= ch "'") (= ch "\""))
              (do
                (reset! quote-char ch)
                (reset! in-token true))

              (.test (js/RegExp. "\\s") ch)
              (when @in-token
                (.push tokens @cur)
                (reset! cur "")
                (reset! in-token false))

              :else
              (do
                (swap! cur str ch)
                (reset! in-token true)))))
        (when @in-token
          (.push tokens @cur))
        (if (zero? (.-length tokens))
          nil
          #js [(aget tokens 0) (.slice tokens 1)])))))

(defn ^:async run-acp-task
  "Run one bounded task instruction against an ACP JSON-RPC 2.0 stdio agent.
   opts:
     :instruction - task prompt text
     :workspace   - workspace name
     :taskId      - Kipinä task ID
     :cmd         - optional override for KIPINA_ACP_CMD
     :timeoutMs   - optional RPC timeout in ms (default 15000)
     :signal      - optional AbortSignal
     :onTrace     - optional callback (fn [trace]) invoked on tool_call updates"
  [opts]
  (let [o (or opts #js {})
        cmd-str (or (.-cmd o) (get-acp-command))
        parsed (parse-command cmd-str)]
    (when-not parsed
      (throw (js/Error. "ACP agent command (KIPINA_ACP_CMD) is not configured")))
    (let [bin (aget parsed 0)
          args (aget parsed 1)
          instr (str (or (.-instruction o) ""))
          timeout-ms (let [t (or (.-timeoutMs o)
                                 (js/Number (or (.-KIPINA_ACP_TIMEOUT_MS js/process.env) 15000)))]
                       (if (and (js/Number.isFinite t) (> t 0)) t 15000))
          signal (.-signal o)
          on-trace (.-onTrace o)]
      (when (and signal (.-aborted signal))
        (throw (js/Error. "ACP execution aborted before start")))
      (let [child (spawn bin args #js {:stdio #js ["pipe" "pipe" "pipe"]
                                       :cwd (.cwd js/process)
                                       :env (.-env js/process)})
            rl (createInterface #js {:input (.-stdout child) :crlfDelay js/Infinity})
            pending (js/Map.)
            next-id (atom 1)
            stderr-chunks #js []
            msg-chunks #js []
            tool-traces #js []
            trace-promises #js []
            closed? (atom false)
            reject-all (fn [err]
                         (.forEach pending
                                   (fn [entry id]
                                     (.delete pending id)
                                     ((.-reject entry) err))))
            cleanup-child (fn []
                            (when-not @closed?
                              (reset! closed? true)
                              (try (.close rl) (catch :default _e nil))
                              (try (.end (.-stdin child)) (catch :default _e nil))
                              (when (nil? (.-exitCode child))
                                (try (.kill child "SIGTERM") (catch :default _e nil)))))
            timer-id (js/setTimeout
                      (fn []
                        (let [err (js/Error. (str "ACP agent timed out after " timeout-ms "ms"))]
                          (reject-all err)
                          (cleanup-child)))
                      timeout-ms)
            on-abort (fn []
                       (let [err (js/Error. "ACP execution aborted")]
                         (reject-all err)
                         (cleanup-child)))
            rpc-call (fn [method params]
                       (js/Promise.
                        (fn [resolve reject]
                          (if (or @closed? (not (nil? (.-exitCode child))))
                            (reject (js/Error. "ACP child process is not running"))
                            (let [id @next-id
                                  _ (swap! next-id inc)
                                  payload #js {:jsonrpc "2.0"
                                               :id id
                                               :method method
                                               :params (or params #js {})}]
                              (.set pending id #js {:resolve resolve :reject reject})
                              (try
                                (.write (.-stdin child) (str (js/JSON.stringify payload) "\n"))
                                (catch :default err
                                  (.delete pending id)
                                  (reject err))))))))]
        (when signal
          (.addEventListener signal "abort" on-abort #js {:once true}))
        (.on (.-stderr child) "data"
             (fn [chunk]
               (.push stderr-chunks (.toString chunk "utf8"))))
        (.on (.-stdin child) "error" (fn [_e] nil))
        (.on child "error"
             (fn [err]
               (reject-all err)
               (cleanup-child)))
        (.on child "exit"
             (fn [code sig]
               (when (> (.-size pending) 0)
                 (let [stderr-txt (.trim (.join stderr-chunks ""))
                       msg (str "ACP agent exited unexpectedly (code=" code ", signal=" sig ")"
                                (when (not= stderr-txt "") (str ": " stderr-txt)))]
                   (reject-all (js/Error. msg))))))
        (.on rl "line"
             (fn [line]
               (let [trimmed (.trim (str line))]
                 (when (not= trimmed "")
                   (try
                     (let [msg (js/JSON.parse trimmed)]
                       (cond
                         (and (not (nil? (.-id msg))) (.has pending (.-id msg)))
                         (let [entry (.get pending (.-id msg))]
                           (.delete pending (.-id msg))
                           (if (.-error msg)
                             ((.-reject entry)
                              (js/Error. (or (.-message (.-error msg)) "ACP JSON-RPC error")))
                             ((.-resolve entry) (.-result msg))))

                         (= (.-method msg) "session/update")
                         (let [params (.-params msg)
                               upd (when params (.-update params))
                               su (when upd (.-sessionUpdate upd))]
                           (cond
                             (or (= su "tool_call") (= su "tool_call_update"))
                             (let [title (or (.-title upd) (.-toolCallId upd) "tool")
                                   status (or (.-status upd) "updated")
                                   summary (str "[acp:" su "] " title " (" status ")")
                                   tr #js {:action (str "acp." su)
                                           :summary summary
                                           :toolCallId (.-toolCallId upd)
                                           :title title
                                           :status status}]
                               (.push tool-traces tr)
                               (when on-trace
                                 (.push trace-promises
                                        (js/Promise.resolve (on-trace tr)))))

                             (= su "agent_message_chunk")
                             (let [content (.-content upd)]
                               (when (and content (.-text content))
                                 (.push msg-chunks (.-text content))))))))
                     (catch :default _e nil))))))
        (try
          (let [init-res (js-await
                          (rpc-call "initialize"
                                    #js {:protocolVersion 1
                                         :clientCapabilities #js {:fs #js {:readTextFile false
                                                                         :writeTextFile false}
                                                                  :terminal false}
                                         :clientInfo #js {:name "kipina" :version "0.4.0"}}))
                agent-info (when init-res (.-agentInfo init-res))
                agent-name (or (when agent-info (.-name agent-info)) "acp-agent")
                agent-ver (when agent-info (.-version agent-info))
                sess-res (js-await
                          (rpc-call "session/new"
                                    #js {:cwd (.cwd js/process)
                                         :mcpServers #js []}))
                sess-id (or (when sess-res (.-sessionId sess-res)) "acp-sess-1")
                prompt-res (js-await
                            (rpc-call "session/prompt"
                                      #js {:sessionId sess-id
                                           :prompt #js [#js {:type "text" :text instr}]}))]
            (when (> (.-length trace-promises) 0)
              (js-await (js/Promise.all trace-promises)))
            (let [joined (.trim (.join msg-chunks ""))
                  exec-summary (if (not= joined "")
                                 joined
                                 (str "[acp:" agent-name "] Executed: " instr))
                  out #js {:agentName agent-name
                           :protocolVersion (when init-res (.-protocolVersion init-res))
                           :sessionId sess-id
                           :stopReason (when prompt-res (.-stopReason prompt-res))
                           :executionSummary exec-summary
                           :traces tool-traces}]
              (when agent-ver
                (aset out "agentVersion" agent-ver))
              out))
          (finally
            (js/clearTimeout timer-id)
            (when signal
              (.removeEventListener signal "abort" on-abort))
            (cleanup-child)))))))
