(ns kipina.acp
  "Agent Client Protocol (ACP) JSON-RPC 2.0 over stdio client adapter for Bounded Context #4.
   Allows Kipinä's @earendil-works/pi-durable task runner to delegate its 'execute' phase
   to any ACP-compliant coding agent (e.g. pi-acp, opencode acp, claude-code-acp)
   via KIPINA_ACP_CMD with zero vendor lock-in and zero extra npm dependencies."
  (:require ["node:child_process" :refer [spawn]]
            ["node:readline" :refer [createInterface]]))

(defn configured-cmd []
  (let [raw (.trim (str (or (.-KIPINA_ACP_CMD js/process.env) "")))]
    (when (not= raw "") raw)))

(defn- parse-cmd [cmd-str]
  (let [parts (.filter (.split (.trim cmd-str) (js/RegExp. "\\s+")) (fn [p] (not= p "")))]
    #js {:bin (aget parts 0)
         :args (.slice parts 1)}))

(defn ^:async run-acp-prompt
  "Run a single prompt turn against an ACP agent over stdio JSON-RPC 2.0:
   initialize -> session/new -> session/prompt, capturing session/update traces."
  [cmd-str cwd instruction timeout-ms]
  (let [parsed (parse-cmd cmd-str)
        timeout (or timeout-ms 15000)
        child (spawn (.-bin parsed) (.-args parsed)
                     #js {:cwd (or cwd (js/process.cwd))
                          :stdio #js ["pipe" "pipe" "pipe"]
                          :env js/process.env})
        pending (js/Map.)
        traces #js []
        chunks #js []
        next-id (atom 0)
        rl (createInterface #js {:input (.-stdout child)})]
    (.on rl "line"
         (fn [line]
           (let [trimmed (.trim (str line))]
             (when (not= trimmed "")
               (try
                 (let [msg (js/JSON.parse trimmed)]
                   (cond
                     ;; JSON-RPC response
                     (and (not= (.-id msg) js/undefined) (.has pending (.-id msg)))
                     (let [entry (.get pending (.-id msg))]
                       (.delete pending (.-id msg))
                       (if (.-error msg)
                         ((.-reject entry) (js/Error. (or (.-message (.-error msg)) "ACP error")))
                         ((.-resolve entry) (.-result msg))))

                     ;; JSON-RPC notification (session/update)
                     (= (.-method msg) "session/update")
                     (let [upd (and (.-params msg) (.-update (.-params msg)))
                           kind (and upd (.-sessionUpdate upd))]
                       (cond
                         (= kind "agent_message_chunk")
                         (let [txt (and (.-content upd) (.-text (.-content upd)))]
                           (when txt (.push chunks txt)))

                         (or (= kind "tool_call") (= kind "tool_call_update"))
                         (.push traces (str "[acp:" kind "] "
                                            (or (.-title upd) (.-toolCallId upd) "tool")
                                            (when (.-status upd) (str " (" (.-status upd) ")"))))

                         kind
                         (.push traces (str "[acp:" kind "]"))))))
                 (catch :default _e nil))))))
    (let [rpc (fn [method params]
                (js/Promise.
                 (fn [resolve reject]
                   (let [id (swap! next-id inc)
                         timer (js/setTimeout
                                (fn []
                                  (.delete pending id)
                                  (reject (js/Error. (str "ACP timeout on " method))))
                                timeout)]
                     (.set pending id #js {:resolve (fn [v] (js/clearTimeout timer) (resolve v))
                                           :reject (fn [e] (js/clearTimeout timer) (reject e))})
                     (.write (.-stdin child)
                             (str (js/JSON.stringify #js {:jsonrpc "2.0" :id id :method method :params params}) "\n"))))))]
      (try
        (let [init-res (js-await (rpc "initialize"
                                      #js {:protocolVersion 1
                                           :clientCapabilities #js {:fs #js {:readTextFile false :writeTextFile false}}}))
              sess-res (js-await (rpc "session/new"
                                      #js {:cwd (or cwd (js/process.cwd))
                                           :mcpServers #js []}))
              session-id (.-sessionId sess-res)
              prompt-res (js-await (rpc "session/prompt"
                                        #js {:sessionId session-id
                                             :prompt #js [#js {:type "text" :text instruction}]}))
              agent-text (.trim (.join chunks ""))]
          {:ok true
           :agent (or (and (.-agentInfo init-res) (.-name (.-agentInfo init-res))) "acp-agent")
           :sessionId session-id
           :stopReason (or (.-stopReason prompt-res) "end_turn")
           :summary (if (not= agent-text "") agent-text (str "ACP completed (" (or (.-stopReason prompt-res) "end_turn") ")"))
           :traces traces})
        (catch :default err
          {:ok false
           :error (or (.-message err) "ACPError")
           :traces traces})
        (finally
          (.close rl)
          (try (.end (.-stdin child)) (catch :default _ nil))
          (try (.kill child "SIGTERM") (catch :default _ nil)))))))
