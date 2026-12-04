#!/usr/bin/env bb
;; Pure Event-Sourced World Simulator for Kipinä Discovery.
;; Replays a full day of Commands across all 6 awp-v2 discovery screens:
;;   Given [immutable event log] -> When Command -> Then [new Events | Refusal] -> Project Read Models
(require '[clojure.string :as str])

(defn- norm [s]
  (-> (or s "") str/trim (str/replace #"\s+" " ")))

(defn project
  "Pure left-fold of the immutable event log into all discovery read models."
  [events]
  (reduce
   (fn [w ev]
     (case (:event ev)
       :ConversationStarted
       (-> w
           (assoc-in [:conversations (:conversation-id ev)]
                     {:id (:conversation-id ev)
                      :owner-id (:owner-id ev)
                      :title (:title ev)
                      :turns []
                      :context-tokens 0})
           (assoc :active-conversation (:conversation-id ev)))

       :TurnRecorded
       (-> w
           (update-in [:conversations (:conversation-id ev) :turns]
                      (fnil conj []) {:modality :text :message (:message ev) :reply (:reply ev)})
           (update-in [:conversations (:conversation-id ev) :context-tokens] (fnil + 0) 1420))

       :ToolActivityRecorded
       (update-in w [:conversations (:conversation-id ev) :tools]
                  (fnil conj []) (:tool ev))

       :ContextCompacted
       (assoc-in w [:conversations (:conversation-id ev) :context-tokens] (:tokens-after ev))

       :VoiceSessionStarted
       (assoc-in w [:voice-sessions (:voice-session-id ev)]
                 {:id (:voice-session-id ev)
                  :conversation-id (:conversation-id ev)
                  :owner-id (:owner-id ev)
                  :state :listening
                  :presentation nil
                  :interrupts 0})

       :SpokenTurnRecorded
       (-> w
           (update-in [:conversations (:conversation-id ev) :turns]
                      (fnil conj []) {:modality :voice :transcript (:transcript ev) :reply (:reply ev)})
           (assoc-in [:voice-sessions (:voice-session-id ev) :state] :speaking))

       :VisualPresentationRendered
       (assoc-in w [:voice-sessions (:voice-session-id ev) :presentation]
                 {:resource-uri (:resource-uri ev) :kind (:kind ev)})

       :VoiceTurnInterrupted
       (-> w
           (assoc-in [:voice-sessions (:voice-session-id ev) :state] :listening)
           (update-in [:voice-sessions (:voice-session-id ev) :interrupts] (fnil inc 0)))

       :VoiceSessionStopped
       (assoc-in w [:voice-sessions (:voice-session-id ev) :state] :stopped)

       :TaskAdmitted
       (let [t {:id (:task-id ev) :owner-id (:owner-id ev) :request-id (:request-id ev)
                :workspace (:workspace ev) :instruction (:instruction ev)
                :status :pending :progress [] :artifacts []}]
         (-> w
             (assoc-in [:tasks (:task-id ev)] t)
             (assoc-in [:tasks-by-req [(:owner-id ev) (:request-id ev)]] t)))

       :TaskRoutingAttached
       (assoc w :routed-task-id (:task-id ev))

       :TaskProgressRecorded
       (-> w
           (assoc-in [:tasks (:task-id ev) :status] :running)
           (update-in [:tasks (:task-id ev) :progress] (fnil conj []) (:message ev)))

       :TaskCompleted
       (-> w
           (assoc-in [:tasks (:task-id ev) :status] :completed)
           (update-in [:tasks (:task-id ev) :artifacts] (fnil into []) (:artifacts ev)))

       :KnowledgeNoteCaptured
       (assoc-in w [:notes (:note-id ev)]
                 {:id (:note-id ev) :owner-id (:owner-id ev) :title (:title ev)
                  :summary (:summary ev) :topics (:topics ev) :status :proposed})

       :KnowledgeNoteConfirmed
       (assoc-in w [:notes (:note-id ev) :status] :confirmed)

       :KnowledgeNoteRejected
       (assoc-in w [:notes (:note-id ev) :status] :rejected)

       :AudioDiagnosticRecorded
       (update w :audio-diagnostics (fnil conj [])
               {:id (:diag-id ev) :filter (:filter ev) :dropped-chunks (:dropped-chunks ev)
                :duration-sec (:duration-sec ev)})

       w))
   {:conversations {} :voice-sessions {} :tasks {} :tasks-by-req {}
    :routed-task-id nil :notes {} :audio-diagnostics []}
   events))

(defn decide
  "Pure event-sourced decider: (decide prior-events command) -> {:ok true :events [...]} | {:ok false :refused kw}."
  [events cmd]
  (let [w (project events)
        owner (:owner-id cmd)]
    (if (str/blank? owner)
      {:ok false :refused :Unauthenticated}
      (case (:command cmd)
        :StartConversation
        {:ok true :events [{:event :ConversationStarted
                            :conversation-id (:conversation-id cmd)
                            :owner-id owner
                            :title (norm (:title cmd))}]}

        :SubmitTurn
        (let [c (get-in w [:conversations (:conversation-id cmd)])]
          (if (or (nil? c) (not= owner (:owner-id c)))
            {:ok false :refused :UnknownConversation}
            {:ok true :events (cond-> [{:event :TurnRecorded
                                        :conversation-id (:conversation-id cmd)
                                        :owner-id owner
                                        :message (norm (:message cmd))
                                        :reply (:reply cmd)}]
                                (:tool cmd)
                                (conj {:event :ToolActivityRecorded
                                       :conversation-id (:conversation-id cmd)
                                       :tool (:tool cmd)}))}))

        :CompactContext
        (let [c (get-in w [:conversations (:conversation-id cmd)])]
          (if (or (nil? c) (not= owner (:owner-id c)))
            {:ok false :refused :UnknownConversation}
            {:ok true :events [{:event :ContextCompacted
                                :conversation-id (:conversation-id cmd)
                                :command-id (:command-id cmd)
                                :tokens-before (:context-tokens c)
                                :tokens-after (int (* 0.35 (max 1 (:context-tokens c))))}]}))

        :StartVoiceSession
        (let [c (get-in w [:conversations (:conversation-id cmd)])]
          (if (or (nil? c) (not= owner (:owner-id c)))
            {:ok false :refused :UnknownConversation}
            {:ok true :events [{:event :VoiceSessionStarted
                                :voice-session-id (:voice-session-id cmd)
                                :conversation-id (:conversation-id cmd)
                                :owner-id owner
                                :state :listening}]}))

        :SubmitSpokenTurn
        (let [vs (get-in w [:voice-sessions (:voice-session-id cmd)])]
          (cond
            (or (nil? vs) (not= owner (:owner-id vs))) {:ok false :refused :UnknownVoiceSession}
            (= :stopped (:state vs)) {:ok false :refused :VoiceSessionStopped}
            :else {:ok true :events (cond-> [{:event :SpokenTurnRecorded
                                              :voice-session-id (:voice-session-id cmd)
                                              :conversation-id (:conversation-id vs)
                                              :owner-id owner
                                              :transcript (norm (:transcript cmd))
                                              :reply (:reply cmd)}]
                                      (:presentation cmd)
                                      (conj {:event :VisualPresentationRendered
                                             :voice-session-id (:voice-session-id cmd)
                                             :resource-uri (:resource-uri (:presentation cmd))
                                             :kind (:kind (:presentation cmd))}))}))

        :InterruptVoice
        (let [vs (get-in w [:voice-sessions (:voice-session-id cmd)])]
          (if (or (nil? vs) (not= owner (:owner-id vs)) (= :stopped (:state vs)))
            {:ok false :refused :VoiceSessionNotActive}
            {:ok true :events [{:event :VoiceTurnInterrupted
                                :voice-session-id (:voice-session-id cmd)
                                :owner-id owner}]}))

        :StopVoiceSession
        (let [vs (get-in w [:voice-sessions (:voice-session-id cmd)])]
          (if (or (nil? vs) (not= owner (:owner-id vs)))
            {:ok false :refused :UnknownVoiceSession}
            {:ok true :events [{:event :VoiceSessionStopped
                                :voice-session-id (:voice-session-id cmd)
                                :owner-id owner
                                :reason (or (:reason cmd) "owner-stopped")}
                               {:event :AudioDiagnosticRecorded
                                :diag-id (str "diag-" (:voice-session-id cmd))
                                :filter "voxlock"
                                :dropped-chunks 0
                                :duration-sec 134}]}))

        :AdmitTask
        (let [req (:request-id cmd)
              ws (norm (:workspace cmd))
              instr (norm (:instruction cmd))
              existing (get-in w [:tasks-by-req [owner req]])]
          (cond
            (nil? existing)
            {:ok true :events [{:event :TaskAdmitted
                                :task-id (:task-id cmd)
                                :owner-id owner
                                :request-id req
                                :workspace ws
                                :instruction instr}]}
            (and (= ws (:workspace existing)) (= instr (:instruction existing)))
            {:ok true :events [{:event :TaskReused
                                :task-id (:id existing)
                                :owner-id owner
                                :request-id req}]}
            :else
            {:ok true :events [{:event :TaskConflictRefused
                                :owner-id owner
                                :request-id req}]}))

        :AttachTaskRouting
        (let [t (get-in w [:tasks (:task-id cmd)])]
          (if (or (nil? t) (not= owner (:owner-id t)))
            {:ok false :refused :UnknownTask}
            {:ok true :events [{:event :TaskRoutingAttached
                                :task-id (:task-id cmd)
                                :owner-id owner}]}))

        :RecordTaskProgress
        {:ok true :events [{:event :TaskProgressRecorded
                            :task-id (:task-id cmd)
                            :message (:message cmd)}]}

        :CompleteTask
        {:ok true :events [{:event :TaskCompleted
                            :task-id (:task-id cmd)
                            :artifacts (:artifacts cmd)}]}

        :CaptureNote
        {:ok true :events [{:event :KnowledgeNoteCaptured
                            :note-id (:note-id cmd)
                            :owner-id owner
                            :title (norm (:title cmd))
                            :summary (norm (:summary cmd))
                            :topics (:topics cmd)}]}

        :ApproveNote
        (let [n (get-in w [:notes (:note-id cmd)])]
          (if (or (nil? n) (not= owner (:owner-id n)))
            {:ok false :refused :UnknownNote}
            {:ok true :events [{:event :KnowledgeNoteConfirmed
                                :note-id (:note-id cmd)
                                :owner-id owner}]}))

        :RejectNote
        (let [n (get-in w [:notes (:note-id cmd)])]
          (if (or (nil? n) (not= owner (:owner-id n)))
            {:ok false :refused :UnknownNote}
            {:ok true :events [{:event :KnowledgeNoteRejected
                                :note-id (:note-id cmd)
                                :owner-id owner}]}))

        {:ok false :refused :UnknownCommand}))))

(def world-script
  [{:screen "Workspace Conversation" :golden "awp-v2-workspace-conversation-desktop.png"
    :cmd {:command :StartConversation :owner-id nil :conversation-id "c0" :title "Sneak"}}
   {:screen "Workspace Conversation" :golden "awp-v2-workspace-conversation-desktop.png"
    :cmd {:command :StartConversation :owner-id "ragav" :conversation-id "sess-1" :title "Morning architecture review"}}
   {:screen "Workspace Conversation" :golden "awp-v2-workspace-conversation-desktop.png"
    :cmd {:command :SubmitTurn :owner-id "ragav" :conversation-id "sess-1"
          :message "Review the Kipina event-sourcing boundary."
          :tool "searchKnowledge(query='event sourcing')"
          :reply "Clojure Core owns the append-only event log and pure decider."}}
   {:screen "Workspace Conversation" :golden "awp-v2-workspace-conversation-desktop.png"
    :cmd {:command :SubmitTurn :owner-id "eve" :conversation-id "sess-1"
          :message "Cross-owner probe" :reply ""}}
   {:screen "Live Voice Canvas" :golden "awp-v2-client-desktop.png"
    :cmd {:command :StartVoiceSession :owner-id "ragav" :conversation-id "sess-1" :voice-session-id "vs-1"}}
   {:screen "Live Voice Canvas" :golden "awp-v2-client-desktop.png"
    :cmd {:command :SubmitSpokenTurn :owner-id "ragav" :voice-session-id "vs-1"
          :transcript "Show me the event-sourced flow across all six screens."
          :reply "Rendering the Event Modeling flow on the live canvas."
          :presentation {:resource-uri "ui://mermaid/main" :kind "mermaid"}}}
   {:screen "Live Voice Canvas" :golden "awp-v2-client-mobile.png"
    :cmd {:command :InterruptVoice :owner-id "ragav" :voice-session-id "vs-1"}}
   {:screen "Workspace Task Board" :golden "awp-v2-workspace-tasks-desktop.png"
    :cmd {:command :AdmitTask :owner-id "ragav" :task-id "task-1" :request-id "req-es-01"
          :workspace "kipina" :instruction "Verify all 12 GWT event-model scenarios"}}
   {:screen "Workspace Task Board" :golden "awp-v2-workspace-tasks-desktop.png"
    :cmd {:command :AdmitTask :owner-id "ragav" :task-id "task-dup" :request-id "req-es-01"
          :workspace " kipina " :instruction "  Verify all 12 GWT event-model scenarios  "}}
   {:screen "Workspace Task Board" :golden "awp-v2-workspace-tasks-desktop.png"
    :cmd {:command :AdmitTask :owner-id "ragav" :task-id "task-bad" :request-id "req-es-01"
          :workspace "kipina" :instruction "Drop production database"}}
   {:screen "Workspace Task Board" :golden "awp-v2-workspace-tasks-desktop.png"
    :cmd {:command :AttachTaskRouting :owner-id "ragav" :task-id "task-1"}}
   {:screen "Workspace Task Board" :golden "awp-v2-workspace-tasks-desktop.png"
    :cmd {:command :RecordTaskProgress :owner-id "ragav" :task-id "task-1"
          :message "Executed 12 GWT scenarios (123 assertions passed)"}}
   {:screen "Workspace Task Board" :golden "awp-v2-workspace-tasks-desktop.png"
    :cmd {:command :CompleteTask :owner-id "ragav" :task-id "task-1"
          :artifacts ["event-model-report.md" "cutover-checklist.json"]}}
   {:screen "Inline Journal Review" :golden "awp-v2-journal-review-desktop.png"
    :cmd {:command :CaptureNote :owner-id "ragav" :note-id "note-1"
          :title "Use reviewed labels before training"
          :summary "Always require owner approval before promoting extracted decisions."
          :topics ["evaluation" "knowledge"]}}
   {:screen "Personal Knowledge Base" :golden "awp-v2-knowledge-desktop.png"
    :cmd {:command :ApproveNote :owner-id "ragav" :note-id "note-1"}}
   {:screen "Personal Knowledge Base" :golden "awp-v2-knowledge-mobile.png"
    :cmd {:command :CaptureNote :owner-id "ragav" :note-id "note-2"
          :title "Offhand mic check" :summary "Testing one two" :topics ["noise"]}}
   {:screen "Personal Knowledge Base" :golden "awp-v2-knowledge-mobile.png"
    :cmd {:command :RejectNote :owner-id "ragav" :note-id "note-2"}}
   {:screen "Workspace Conversation" :golden "awp-v2-workspace-conversation-desktop.png"
    :cmd {:command :CompactContext :owner-id "ragav" :conversation-id "sess-1" :command-id "cmp-01"}}
   {:screen "Audio Diagnostics" :golden "awp-v2-diagnostics-desktop.png"
    :cmd {:command :StopVoiceSession :owner-id "ragav" :voice-session-id "vs-1" :reason "done"}}])

(println "=== Kipinä Event-Sourced World Simulation (t=0 -> t=19) ===")
(let [final-log
      (reduce
       (fn [log [idx {:keys [screen golden cmd]}]]
         (let [t (inc idx)
               res (decide log cmd)
               next-log (if (:ok res) (into log (:events res)) log)]
           (if (:ok res)
             (println (format "t=%02d [%-23s | %s]\n     CMD  %s -> EMIT %s (log=%d)"
                              t screen golden (name (:command cmd))
                              (str/join ", " (map (comp name :event) (:events res)))
                              (count next-log)))
             (println (format "t=%02d [%-23s | %s]\n     CMD  %s -> REFUSED :%s (log=%d)"
                              t screen golden (name (:command cmd)) (name (:refused res)) (count next-log))))
           next-log))
       []
       (map-indexed vector world-script))
      final-world (project final-log)]
  (println "\n=== Final Projected Read Models (from" (count final-log) "immutable events) ===")
  (println "  Sessions:         " (count (:conversations final-world)))
  (println "  Turns in sess-1:  " (count (get-in final-world [:conversations "sess-1" :turns])))
  (println "  Context tokens:   " (get-in final-world [:conversations "sess-1" :context-tokens]) "(after compaction)")
  (println "  Voice state:      " (get-in final-world [:voice-sessions "vs-1" :state])
           "| barge-ins:" (get-in final-world [:voice-sessions "vs-1" :interrupts]))
  (println "  Tasks:            " (count (:tasks final-world))
           "| task-1 status:" (get-in final-world [:tasks "task-1" :status])
           "| routed:" (:routed-task-id final-world))
  (println "  Confirmed notes:  " (count (filter #(= :confirmed (:status %)) (vals (:notes final-world))))
           "| rejected:" (count (filter #(= :rejected (:status %)) (vals (:notes final-world)))))
  (println "  Audio diagnostics:" (count (:audio-diagnostics final-world))))
