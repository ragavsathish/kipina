(ns kipina.decider
  "Pure functional Event Modeling decider & projector for Kipinä:
     (decide history command) -> {:ok true :events [...]} | {:ok false :refused kw}
   Zero I/O, zero database — executes Given [events] -> When command -> Then [events]
   directly from specs/events.edn across all 6 locked Discovery surfaces."
  (:require [clojure.string :as str]))

(defn- apply-event [state {:keys [event] :as e}]
  (case event
    :ConversationStarted
    (assoc-in state [:conversations (:conversation-id e)]
              {:id (:conversation-id e) :owner-id (:owner-id e) :title (:title e) :turns []})

    :TurnRecorded
    (update-in state [:conversations (:conversation-id e) :turns]
               (fnil conj []) {:modality :text :message (:message e)})

    :TaskAdmitted
    (let [t {:task-id (:task-id e) :owner-id (:owner-id e) :request-id (:request-id e)
             :workspace (:workspace e) :instruction (:instruction e) :status :pending}]
      (-> state
          (assoc-in [:tasks [(:owner-id e) (:request-id e)]] t)
          (assoc-in [:tasks-by-id (:task-id e)] t)))

    :TaskCompleted
    (assoc-in state [:tasks-by-id (:task-id e) :status] :completed)

    :TaskCanceled
    (assoc-in state [:tasks-by-id (:task-id e) :status] :canceled)

    :VoiceSessionStarted
    (assoc-in state [:voice-sessions (:voice-session-id e)]
              {:id (:voice-session-id e) :conversation-id (:conversation-id e)
               :owner-id (:owner-id e) :state :listening})

    :SpokenTurnRecorded
    (-> state
        (update-in [:conversations (:conversation-id e) :turns]
                   (fnil conj []) {:modality :voice :message (:transcript e)})
        (assoc-in [:voice-sessions (:voice-session-id e) :state] :speaking))

    :VoiceTurnInterrupted
    (assoc-in state [:voice-sessions (:voice-session-id e) :state] :listening)

    :VoiceSessionStopped
    (assoc-in state [:voice-sessions (:voice-session-id e) :state] :stopped)

    :KnowledgeNoteCaptured
    (assoc-in state [:notes (:note-id e)]
              {:id (:note-id e) :owner-id (:owner-id e) :title (:title e)
               :summary (:summary e) :topics (vec (:topics e))
               :source-conversation-id (:source-conversation-id e) :status :proposed})

    :KnowledgeNoteEvidenceCorrected
    (assoc-in state [:notes (:note-id e) :evidence]
              {:quote (:quote e) :start (:start e) :end (:end e)})

    :KnowledgeNoteConfirmed
    (assoc-in state [:notes (:note-id e) :status] :confirmed)

    :KnowledgeNoteRejected
    (assoc-in state [:notes (:note-id e) :status] :rejected)

    :AudioFilterSelected
    (assoc-in state [:audio-filter (:owner-id e)] (:filter e))

    :AudioDiagnosticRecorded
    (update-in state [:audio-diagnostics (:owner-id e)]
               (fnil conj []) (:diag-id e))

    :AudioDiagnosticEvicted
    (update-in state [:audio-diagnostics (:owner-id e)]
               (fn [xs] (vec (remove #(= % (:diag-id e)) xs))))

    state))

(defn project
  "Fold a sequence of prior domain events into derived state."
  [history]
  (reduce apply-event
          {:conversations {} :tasks {} :tasks-by-id {} :voice-sessions {}
           :notes {} :audio-filter {} :audio-diagnostics {}}
          history))

(defn decide
  "Pure Event Modeling transition: Given prior event history and a command,
   return {:ok true :events [...]} or {:ok false :refused :Reason}."
  [history {:keys [command owner-id] :as cmd}]
  (if (str/blank? (str owner-id))
    {:ok false :refused :Unauthenticated}
    (let [st (project history)]
      (case command
        :StartConversation
        {:ok true
         :events [{:event :ConversationStarted
                   :conversation-id (or (:conversation-id cmd) "conv-new")
                   :owner-id owner-id
                   :title (or (some-> (:title cmd) str str/trim not-empty) "Untitled conversation")}]}

        :SubmitTurn
        (let [conv (get-in st [:conversations (:conversation-id cmd)])
              msg (some-> (:message cmd) str str/trim)]
          (cond
            (str/blank? msg) {:ok false :refused :EmptyMessage}
            (or (nil? conv) (not= (:owner-id conv) owner-id)) {:ok false :refused :UnknownConversation}
            :else {:ok true
                   :events [{:event :TurnRecorded
                             :conversation-id (:conversation-id cmd)
                             :owner-id owner-id
                             :modality :text
                             :message msg}]}))

        :CompactContext
        (let [conv (get-in st [:conversations (:conversation-id cmd)])]
          (if (or (nil? conv) (not= (:owner-id conv) owner-id))
            {:ok false :refused :UnknownConversation}
            (if (:interrupted? cmd)
              {:ok true
               :events [{:event :ContextCompactionHeld
                         :conversation-id (:conversation-id cmd)
                         :owner-id owner-id
                         :command-id (:command-id cmd)
                         :reason :service-restarted}]}
              {:ok true
               :events [{:event :ContextCompacted
                         :conversation-id (:conversation-id cmd)
                         :owner-id owner-id
                         :command-id (:command-id cmd)}]})))

        :AdmitTask
        (let [req-id (some-> (:request-id cmd) str str/trim)
              ws (some-> (:workspace cmd) str str/trim)
              instr (some-> (:instruction cmd) str str/trim)
              existing (get-in st [:tasks [owner-id req-id]])]
          (cond
            (str/blank? req-id) {:ok false :refused :MissingRequestId}
            (str/blank? instr) {:ok false :refused :EmptyInstruction}
            (nil? existing)
            {:ok true
             :events [{:event :TaskAdmitted
                       :task-id (or (:task-id cmd) "task-new")
                       :owner-id owner-id :request-id req-id
                       :workspace ws :instruction instr}]}
            (and (= (:workspace existing) ws) (= (:instruction existing) instr))
            {:ok true
             :events [{:event :TaskReused
                       :task-id (:task-id existing)
                       :owner-id owner-id :request-id req-id}]}
            :else
            {:ok true
             :events [{:event :TaskConflictRefused
                       :owner-id owner-id :request-id req-id}]}))

        :CancelTask
        (let [t (get-in st [:tasks-by-id (:task-id cmd)])]
          (cond
            (or (nil? t) (not= (:owner-id t) owner-id)) {:ok false :refused :UnknownTask}
            (#{:completed :canceled} (:status t)) {:ok false :refused :TaskAlreadyTerminal}
            :else {:ok true :events [{:event :TaskCanceled :task-id (:task-id cmd) :owner-id owner-id}]}))

        :StartVoiceSession
        (let [conv (get-in st [:conversations (:conversation-id cmd)])]
          (if (or (nil? conv) (not= (:owner-id conv) owner-id))
            {:ok false :refused :UnknownConversation}
            {:ok true
             :events [{:event :VoiceSessionStarted
                       :voice-session-id (or (:voice-session-id cmd) "voice-new")
                       :conversation-id (:conversation-id cmd)
                       :owner-id owner-id :state :listening}]}))

        :SubmitSpokenTurn
        (let [vs (get-in st [:voice-sessions (:voice-session-id cmd)])
              tx (some-> (:transcript cmd) str str/trim)]
          (cond
            (str/blank? tx) {:ok false :refused :EmptyTranscript}
            (or (nil? vs) (not= (:owner-id vs) owner-id)) {:ok false :refused :UnknownVoiceSession}
            (= :stopped (:state vs)) {:ok false :refused :VoiceSessionStopped}
            :else {:ok true
                   :events [{:event :SpokenTurnRecorded
                             :voice-session-id (:voice-session-id cmd)
                             :conversation-id (:conversation-id vs)
                             :owner-id owner-id :modality :voice :transcript tx}]}))

        :InterruptVoice
        (let [vs (get-in st [:voice-sessions (:voice-session-id cmd)])]
          (cond
            (or (nil? vs) (not= (:owner-id vs) owner-id)) {:ok false :refused :UnknownVoiceSession}
            (= :stopped (:state vs)) {:ok false :refused :VoiceSessionStopped}
            :else {:ok true
                   :events [{:event :VoiceTurnInterrupted
                             :voice-session-id (:voice-session-id cmd)
                             :owner-id owner-id}]}))

        :StopVoiceSession
        (let [vs (get-in st [:voice-sessions (:voice-session-id cmd)])]
          (if (or (nil? vs) (not= (:owner-id vs) owner-id))
            {:ok false :refused :UnknownVoiceSession}
            (let [existing-diags (get-in st [:audio-diagnostics owner-id] [])
                  flt (get-in st [:audio-filter owner-id] :voxlock)
                  evs (cond-> [{:event :VoiceSessionStopped
                                :voice-session-id (:voice-session-id cmd)
                                :owner-id owner-id
                                :reason (or (some-> (:reason cmd) str str/trim not-empty) "owner-stop")}
                               {:event :AudioDiagnosticRecorded
                                :diag-id (str "diag-" (:voice-session-id cmd))
                                :owner-id owner-id
                                :filter flt
                                :dropped-chunks 0}]
                        (>= (count existing-diags) 5)
                        (conj {:event :AudioDiagnosticEvicted
                               :diag-id (first existing-diags)
                               :owner-id owner-id}))]
              {:ok true :events evs})))

        :CaptureNote
        (let [t (some-> (:title cmd) str str/trim)
              s (some-> (:summary cmd) str str/trim)
              cid (:conversation-id cmd)
              conv (when cid (get-in st [:conversations cid]))]
          (cond
            (or (str/blank? t) (str/blank? s)) {:ok false :refused :EmptyNote}
            (and cid (or (nil? conv) (not= (:owner-id conv) owner-id))) {:ok false :refused :UnknownConversation}
            :else {:ok true
                   :events [{:event :KnowledgeNoteCaptured
                             :note-id (or (:note-id cmd) "note-new")
                             :owner-id owner-id :title t :summary s
                             :topics (vec (:topics cmd))
                             :source-conversation-id cid :status :proposed}]}))

        :CorrectNoteEvidence
        (let [n (get-in st [:notes (:note-id cmd)])]
          (cond
            (or (nil? n) (not= (:owner-id n) owner-id)) {:ok false :refused :UnknownNote}
            (not= :proposed (:status n)) {:ok false :refused :NoteAlreadyReviewed}
            :else {:ok true
                   :events [{:event :KnowledgeNoteEvidenceCorrected
                             :note-id (:note-id cmd) :owner-id owner-id
                             :quote (:quote cmd) :start (:start cmd) :end (:end cmd)}]}))

        :ApproveNote
        (let [n (get-in st [:notes (:note-id cmd)])]
          (cond
            (or (nil? n) (not= (:owner-id n) owner-id)) {:ok false :refused :UnknownNote}
            (not= :proposed (:status n)) {:ok false :refused :NoteAlreadyReviewed}
            :else {:ok true :events [{:event :KnowledgeNoteConfirmed :note-id (:note-id cmd) :owner-id owner-id}]}))

        :RejectNote
        (let [n (get-in st [:notes (:note-id cmd)])]
          (cond
            (or (nil? n) (not= (:owner-id n) owner-id)) {:ok false :refused :UnknownNote}
            (not= :proposed (:status n)) {:ok false :refused :NoteAlreadyReviewed}
            :else {:ok true :events [{:event :KnowledgeNoteRejected :note-id (:note-id cmd) :owner-id owner-id}]}))

        {:ok false :refused :UnknownCommand}))))
