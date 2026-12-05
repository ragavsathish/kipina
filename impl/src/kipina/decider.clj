(ns kipina.decider
  "Pure, zero-I/O Given-When-Then Event Model decider & state evolution across all 6 Bounded Contexts.
   Supports both pure unit replay/testing (specs/discovery-requirements.feature) and persistent service dispatch."
  (:require [clojure.string :as str]
            [kipina.grain :as grain]))

(def ^:private non-empty-string
  [:and :string [:fn {:error/message "must be non-blank"} #(not (str/blank? %))]])

;; ---------------------------------------------------------------------------
;; Malli Command & Event Schemas (NFR-06.3)
;; ---------------------------------------------------------------------------

(defn register-all-schemas! []
  ;; Commands
  (grain/register-command! :StartConversation
    [:map [:type [:= :StartConversation]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:title :string]]
    {:context :conversation})
  (grain/register-command! :SubmitTurn
    [:map [:type [:= :SubmitTurn]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:message :string]
     [:turn_id {:optional true} :string]
     [:reply_id {:optional true} :string]]
    {:context :conversation})
  (grain/register-command! :AbortTurn
    [:map [:type [:= :AbortTurn]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:turn_id non-empty-string]]
    {:context :conversation})
  (grain/register-command! :CompactContext
    [:map [:type [:= :CompactContext]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:command_id non-empty-string]
     [:interrupted {:optional true} :boolean]]
    {:context :conversation})
  (grain/register-command! :AcknowledgeCompactionHold
    [:map [:type [:= :AcknowledgeCompactionHold]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:command_id non-empty-string]]
    {:context :conversation})
  (grain/register-command! :StartVoiceSession
    [:map [:type [:= :StartVoiceSession]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:voice_session_id non-empty-string]]
    {:context :voice})
  (grain/register-command! :SubmitSpokenTurn
    [:map [:type [:= :SubmitSpokenTurn]]
     [:owner_id non-empty-string]
     [:voice_session_id non-empty-string]
     [:transcript :string]
     [:turn_id {:optional true} :string]]
    {:context :voice})
  (grain/register-command! :InterruptVoice
    [:map [:type [:= :InterruptVoice]]
     [:owner_id non-empty-string]
     [:voice_session_id non-empty-string]]
    {:context :voice})
  (grain/register-command! :ToggleVoiceMute
    [:map [:type [:= :ToggleVoiceMute]]
     [:owner_id non-empty-string]
     [:voice_session_id non-empty-string]]
    {:context :voice})
  (grain/register-command! :StopVoiceSession
    [:map [:type [:= :StopVoiceSession]]
     [:owner_id non-empty-string]
     [:voice_session_id non-empty-string]
     [:reason {:optional true} :string]]
    {:context :voice})
  (grain/register-command! :TransformModality
    [:map [:type [:= :TransformModality]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:modality non-empty-string]
     [:source_ref :string]]
    {:context :voice})
  (grain/register-command! :SubmitCanvasEdit
    [:map [:type [:= :SubmitCanvasEdit]]
     [:owner_id non-empty-string]
     [:conversation_id non-empty-string]
     [:summary non-empty-string]]
    {:context :voice})
  (grain/register-command! :AdmitTask
    [:map [:type [:= :AdmitTask]]
     [:owner_id non-empty-string]
     [:request_id :string]
     [:workspace :string]
     [:instruction :string]
     [:task_id {:optional true} :string]]
    {:context :tasks})
  (grain/register-command! :AttachTaskRouting
    [:map [:type [:= :AttachTaskRouting]]
     [:owner_id non-empty-string]
     [:task_id non-empty-string]]
    {:context :tasks})
  (grain/register-command! :DetachTaskRouting
    [:map [:type [:= :DetachTaskRouting]]
     [:owner_id non-empty-string]
     [:task_id non-empty-string]]
    {:context :tasks})
  (grain/register-command! :CancelTask
    [:map [:type [:= :CancelTask]]
     [:owner_id non-empty-string]
     [:task_id non-empty-string]]
    {:context :tasks})
  (grain/register-command! :CompleteTask
    [:map [:type [:= :CompleteTask]]
     [:owner_id non-empty-string]
     [:task_id non-empty-string]
     [:summary {:optional true} :string]]
    {:context :tasks})
  (grain/register-command! :RecordAgentActionTrace
    [:map [:type [:= :RecordAgentActionTrace]]
     [:owner_id non-empty-string]
     [:task_id non-empty-string]
     [:summary non-empty-string]]
    {:context :tasks})
  (grain/register-command! :CaptureNote
    [:map [:type [:= :CaptureNote]]
     [:owner_id non-empty-string]
     [:note_id non-empty-string]
     [:title :string]
     [:summary :string]
     [:topics {:optional true} [:sequential :string]]
     [:conversation_id {:optional true} [:maybe :string]]
     [:evidence_quote {:optional true} [:maybe :string]]
     [:confidence {:optional true} number?]]
    {:context :digital-twin})
  (grain/register-command! :CorrectNoteEvidence
    [:map [:type [:= :CorrectNoteEvidence]]
     [:owner_id non-empty-string]
     [:note_id non-empty-string]
     [:quote non-empty-string]
     [:start {:optional true} :int]
     [:end {:optional true} :int]]
    {:context :digital-twin})
  (grain/register-command! :ApproveNote
    [:map [:type [:= :ApproveNote]]
     [:owner_id non-empty-string]
     [:note_id non-empty-string]]
    {:context :digital-twin})
  (grain/register-command! :RejectNote
    [:map [:type [:= :RejectNote]]
     [:owner_id non-empty-string]
     [:note_id non-empty-string]]
    {:context :digital-twin})
  (grain/register-command! :SupersedeNote
    [:map [:type [:= :SupersedeNote]]
     [:owner_id non-empty-string]
     [:note_id non-empty-string]
     [:new_note_id non-empty-string]
     [:title :string]
     [:summary :string]
     [:auto_confirm {:optional true} :boolean]]
    {:context :digital-twin})
  (grain/register-command! :AttributeNoteSource
    [:map [:type [:= :AttributeNoteSource]]
     [:owner_id non-empty-string]
     [:note_id non-empty-string]
     [:person :string]
     [:source :string]
     [:url :string]
     [:avatar_url {:optional true} [:maybe :string]]
     [:conference {:optional true} [:maybe :string]]]
    {:context :digital-twin})
  (grain/register-command! :SelectAudioFilter
    [:map [:type [:= :SelectAudioFilter]]
     [:owner_id non-empty-string]
     [:filter_mode [:enum "raw" "voxlock" "rnnoise"]]]
    {:context :diagnostics})

  ;; Events
  (doseq [[etype schema]
          [[:ConversationStarted [:map [:type [:= :ConversationStarted]] [:conversation_id :string] [:owner_id :string] [:title :string]]]
           [:TurnRecorded [:map [:type [:= :TurnRecorded]] [:turn_id :string] [:conversation_id :string] [:owner_id :string] [:author :string] [:modality :string] [:message :string]]]
           [:ToolActivityRecorded [:map [:type [:= :ToolActivityRecorded]] [:conversation_id :string] [:owner_id :string] [:tool_name :string] [:status :string]]]
           [:TurnMarkedUncertain [:map [:type [:= :TurnMarkedUncertain]] [:conversation_id :string] [:owner_id :string] [:turn_id :string] [:message {:optional true} :string]]]
           [:TurnAborted [:map [:type [:= :TurnAborted]] [:conversation_id :string] [:owner_id :string] [:turn_id :string]]]
           [:ContextCompacted [:map [:type [:= :ContextCompacted]] [:conversation_id :string] [:owner_id :string] [:command_id :string]]]
           [:ContextCompactionHeld [:map [:type [:= :ContextCompactionHeld]] [:conversation_id :string] [:owner_id :string] [:command_id :string] [:reason :string]]]
           [:CompactionHoldCleared [:map [:type [:= :CompactionHoldCleared]] [:conversation_id :string] [:owner_id :string] [:command_id :string]]]
           [:VoiceSessionStarted [:map [:type [:= :VoiceSessionStarted]] [:voice_session_id :string] [:conversation_id :string] [:owner_id :string] [:state :string]]]
           [:VoiceMuteToggled [:map [:type [:= :VoiceMuteToggled]] [:voice_session_id :string] [:owner_id :string] [:muted :boolean]]]
           [:SpokenTurnRecorded [:map [:type [:= :SpokenTurnRecorded]] [:turn_id :string] [:voice_session_id :string] [:conversation_id :string] [:owner_id :string] [:author :string] [:modality :string] [:transcript :string]]]
           [:VisualPresentationRendered [:map [:type [:= :VisualPresentationRendered]] [:conversation_id :string] [:owner_id :string] [:modality :string] [:content :string]]]
           [:VoiceTurnInterrupted [:map [:type [:= :VoiceTurnInterrupted]] [:voice_session_id :string] [:owner_id :string]]]
           [:VoiceSessionStopped [:map [:type [:= :VoiceSessionStopped]] [:voice_session_id :string] [:owner_id :string] [:reason :string]]]
           [:ModalityTransformed [:map [:type [:= :ModalityTransformed]] [:conversation_id :string] [:owner_id :string] [:modality :string] [:source_ref :string]]]
           [:CanvasEditRecorded [:map [:type [:= :CanvasEditRecorded]] [:conversation_id :string] [:owner_id :string] [:summary :string]]]
           [:TaskAdmitted [:map [:type [:= :TaskAdmitted]] [:task_id :string] [:owner_id :string] [:request_id :string] [:workspace :string] [:instruction :string]]]
           [:TaskReused [:map [:type [:= :TaskReused]] [:task_id :string] [:owner_id :string] [:request_id :string]]]
           [:TaskConflictRefused [:map [:type [:= :TaskConflictRefused]] [:owner_id :string] [:request_id :string] [:message :string]]]
           [:TaskRoutingAttached [:map [:type [:= :TaskRoutingAttached]] [:owner_id :string] [:task_id :string]]]
           [:TaskRoutingDetached [:map [:type [:= :TaskRoutingDetached]] [:owner_id :string] [:task_id :string]]]
           [:TaskProgressRecorded [:map [:type [:= :TaskProgressRecorded]] [:owner_id :string] [:task_id :string] [:message :string]]]
           [:TaskCompleted [:map [:type [:= :TaskCompleted]] [:owner_id :string] [:task_id :string] [:summary {:optional true} :string]]]
           [:TaskCanceled [:map [:type [:= :TaskCanceled]] [:owner_id :string] [:task_id :string]]]
           [:AgentActionTraceRecorded [:map [:type [:= :AgentActionTraceRecorded]] [:owner_id :string] [:task_id :string] [:summary :string]]]
           [:KnowledgeNoteCaptured [:map [:type [:= :KnowledgeNoteCaptured]] [:note_id :string] [:owner_id :string] [:title :string] [:summary :string] [:status :string]]]
           [:KnowledgeNoteEvidenceCorrected [:map [:type [:= :KnowledgeNoteEvidenceCorrected]] [:note_id :string] [:owner_id :string] [:quote :string]]]
           [:KnowledgeNoteConfirmed [:map [:type [:= :KnowledgeNoteConfirmed]] [:note_id :string] [:owner_id :string]]]
           [:KnowledgeNoteRejected [:map [:type [:= :KnowledgeNoteRejected]] [:note_id :string] [:owner_id :string]]]
           [:KnowledgeNoteSuperseded [:map [:type [:= :KnowledgeNoteSuperseded]] [:note_id :string] [:owner_id :string] [:superseded_by :string] [:valid_to :string]]]
           [:NoteAttributionRecorded [:map [:type [:= :NoteAttributionRecorded]] [:note_id :string] [:owner_id :string] [:person :string] [:source :string] [:url :string]]]
           [:AudioFilterSelected [:map [:type [:= :AudioFilterSelected]] [:owner_id :string] [:filter_mode :string]]]
           [:AudioDiagnosticRecorded [:map [:type [:= :AudioDiagnosticRecorded]] [:diag_id :string] [:owner_id :string] [:voice_session_id {:optional true} :string] [:filter_mode :string] [:dropped_chunks :int]]]
           [:AudioDiagnosticEvicted [:map [:type [:= :AudioDiagnosticEvicted]] [:diag_id :string] [:owner_id :string]]]]]
    (grain/register-event! etype schema)))

(register-all-schemas!)

;; ---------------------------------------------------------------------------
;; Pure Helpers & Canonicalization
;; ---------------------------------------------------------------------------

(defn normalize-owner [s]
  (when (string? s)
    (let [v (str/lower-case (str/trim s))]
      (when-not (str/blank? v) v))))

(defn eligible-workspace? [ws]
  (let [w (str/trim (str ws))]
    (and (not (str/blank? w))
         (boolean (re-matches #"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$" w))
         (not (contains? #{"ineligible" "forbidden" "blocked"} (str/lower-case w))))))

(defn valid-external-url? [u]
  (let [s (str/trim (str u))]
    (boolean (re-matches #"^https?://[^\s/$.?#].[^\s]*$" s))))

(defn canonical-task-input [workspace instruction]
  [(str/trim (str workspace))
   (str/trim (str instruction))])

(defn bounded-reply
  "Deterministic, calm, bounded companion reply grounded in the owner's prompt."
  [modality text & [{:keys [workspace-summary]}]]
  (let [t (str/trim (str text))
        lower (str/lower-case t)]
    (cond
      (str/includes? lower "task")
      (str "Noted (" modality "): \"" t "\". "
           (or workspace-summary "Use Tasks to delegate bounded work with a stable request ID."))
      (str/includes? lower "knowledge")
      (str "Captured context (" modality "): \"" t "\". You can distill insights into proposed notes in Journal & knowledge.")
      :else
      (str "Heard (" modality "): \"" t "\". Ready to explore next steps, diagrams, or delegate a bounded task."))))

;; ---------------------------------------------------------------------------
;; Pure State Evolution (Event Sourcing)
;; ---------------------------------------------------------------------------

(def initial-state
  {:conversations {}
   :voice-sessions {}
   :tasks {}
   :tasks-by-request {}
   :active-route-by-owner {}
   :notes {}
   :attributions-by-note {}
   :diagnostics-by-owner {}
   :audio-filter-by-owner {}
   :compaction-commands {}})

(defn evolve
  [state evt]
  (case (:type evt)
    :ConversationStarted
    (assoc-in state [:conversations (:conversation_id evt)]
              {:id (:conversation_id evt)
               :owner_id (:owner_id evt)
               :title (:title evt)
               :turns []
               :uncertain_turn nil
               :compaction_held nil})

    :TurnRecorded
    (update-in state [:conversations (:conversation_id evt) :turns]
               (fnil conj [])
               {:id (:turn_id evt)
                :author (:author evt)
                :modality (:modality evt)
                :message (:message evt)})

    :ToolActivityRecorded
    (update-in state [:conversations (:conversation_id evt) :turns]
               (fnil conj [])
               {:author "tool"
                :modality "tool"
                :tool_name (:tool_name evt)
                :status (:status evt)})

    :TurnMarkedUncertain
    (assoc-in state [:conversations (:conversation_id evt) :uncertain_turn]
              {:turn_id (:turn_id evt) :message (:message evt)})

    :TurnAborted
    (assoc-in state [:conversations (:conversation_id evt) :uncertain_turn] nil)

    :ContextCompacted
    (-> state
        (assoc-in [:compaction-commands [(:owner_id evt) (:conversation_id evt) (:command_id evt)]]
                  {:status :compacted})
        (assoc-in [:conversations (:conversation_id evt) :compaction_held] nil))

    :ContextCompactionHeld
    (-> state
        (assoc-in [:compaction-commands [(:owner_id evt) (:conversation_id evt) (:command_id evt)]]
                  {:status :held :reason (:reason evt)})
        (assoc-in [:conversations (:conversation_id evt) :compaction_held]
                  {:command_id (:command_id evt) :reason (:reason evt)}))

    :CompactionHoldCleared
    (-> state
        (assoc-in [:compaction-commands [(:owner_id evt) (:conversation_id evt) (:command_id evt)]]
                  {:status :cleared})
        (assoc-in [:conversations (:conversation_id evt) :compaction_held] nil))

    :VoiceSessionStarted
    (assoc-in state [:voice-sessions (:voice_session_id evt)]
              {:id (:voice_session_id evt)
               :conversation_id (:conversation_id evt)
               :owner_id (:owner_id evt)
               :state "listening"
               :muted false
               :playback_active false})

    :VoiceMuteToggled
    (assoc-in state [:voice-sessions (:voice_session_id evt) :muted] (:muted evt))

    :SpokenTurnRecorded
    (-> state
        (update-in [:conversations (:conversation_id evt) :turns]
                   (fnil conj [])
                   {:id (:turn_id evt)
                    :author (:author evt)
                    :modality "voice"
                    :message (:transcript evt)})
        (assoc-in [:voice-sessions (:voice_session_id evt) :playback_active] true))

    :VoiceTurnInterrupted
    (-> state
        (assoc-in [:voice-sessions (:voice_session_id evt) :playback_active] false)
        (assoc-in [:voice-sessions (:voice_session_id evt) :state] "listening"))

    :VoiceSessionStopped
    (-> state
        (assoc-in [:voice-sessions (:voice_session_id evt) :state] "stopped")
        (assoc-in [:voice-sessions (:voice_session_id evt) :stop_reason] (:reason evt))
        (assoc-in [:voice-sessions (:voice_session_id evt) :playback_active] false))

    :TaskAdmitted
    (-> state
        (assoc-in [:tasks (:task_id evt)]
                  {:id (:task_id evt)
                   :owner_id (:owner_id evt)
                   :request_id (:request_id evt)
                   :workspace (:workspace evt)
                   :instruction (:instruction evt)
                   :status "accepted"
                   :traces []})
        (assoc-in [:tasks-by-request [(:owner_id evt) (:request_id evt)]]
                  (:task_id evt)))

    :TaskRoutingAttached
    (assoc-in state [:active-route-by-owner (:owner_id evt)] (:task_id evt))

    :TaskRoutingDetached
    (if (= (get-in state [:active-route-by-owner (:owner_id evt)]) (:task_id evt))
      (assoc-in state [:active-route-by-owner (:owner_id evt)] nil)
      state)

    :TaskCompleted
    (assoc-in state [:tasks (:task_id evt) :status] "completed")

    :TaskCanceled
    (assoc-in state [:tasks (:task_id evt) :status] "canceled")

    :AgentActionTraceRecorded
    (update-in state [:tasks (:task_id evt) :traces]
               (fnil conj []) {:summary (:summary evt)})

    :KnowledgeNoteCaptured
    (assoc-in state [:notes (:note_id evt)]
              {:id (:note_id evt)
               :owner_id (:owner_id evt)
               :title (:title evt)
               :summary (:summary evt)
               :topics (or (:topics evt) [])
               :conversation_id (:source_conversation_id evt)
               :evidence_quote (:evidence_quote evt)
               :status (or (:status evt) "proposed")
               :supersedes_note_id (:supersedes_note_id evt)
               :superseded_by nil
               :valid_to nil})

    :KnowledgeNoteEvidenceCorrected
    (assoc-in state [:notes (:note_id evt) :evidence_quote] (:quote evt))

    :KnowledgeNoteConfirmed
    (assoc-in state [:notes (:note_id evt) :status] "confirmed")

    :KnowledgeNoteRejected
    (assoc-in state [:notes (:note_id evt) :status] "rejected")

    :KnowledgeNoteSuperseded
    (-> state
        (assoc-in [:notes (:note_id evt) :status] "superseded")
        (assoc-in [:notes (:note_id evt) :superseded_by] (:superseded_by evt))
        (assoc-in [:notes (:note_id evt) :valid_to] (:valid_to evt)))

    :NoteAttributionRecorded
    (update-in state [:attributions-by-note (:note_id evt)]
               (fnil conj [])
               {:person (:person evt)
                :source (:source evt)
                :url (:url evt)})

    :AudioFilterSelected
    (assoc-in state [:audio-filter-by-owner (:owner_id evt)] (:filter_mode evt))

    :AudioDiagnosticRecorded
    (update-in state [:diagnostics-by-owner (:owner_id evt)]
               (fnil conj [])
               {:id (:diag_id evt)
                :voice_session_id (:voice_session_id evt)
                :filter_mode (:filter_mode evt)
                :dropped_chunks (:dropped_chunks evt)})

    :AudioDiagnosticEvicted
    (update-in state [:diagnostics-by-owner (:owner_id evt)]
               (fn [xs] (vec (remove #(= (:id %) (:diag_id evt)) xs))))

    state))

(defn replay-events
  [events]
  (reduce evolve initial-state events))

;; ---------------------------------------------------------------------------
;; Pure Decider (Given State + When Command -> {:ok true :events [...]} | {:ok false :error ...})
;; ---------------------------------------------------------------------------

(defn- refuse
  [status code message & [extra]]
  (merge {:ok false :status status :code code :error code :message message :events []}
         extra))

(defn decide
  [state {:keys [type owner_id] :as cmd}]
  (if (str/blank? (str owner_id))
    (refuse 401 "Unauthenticated" "Sign in as the workspace owner to perform this action.")
    (case type
      :StartConversation
      (let [cid (:conversation_id cmd)
            title (let [t (str/trim (str (:title cmd)))]
                    (if (str/blank? t) "Untitled conversation" t))]
        {:ok true
         :events [{:type :ConversationStarted
                   :conversation_id cid
                   :owner_id owner_id
                   :title title}]})

      :SubmitTurn
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])
            msg (str (:message cmd))
            trimmed (str/trim msg)]
        (cond
          (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))

          (str/blank? trimmed)
          (refuse 400 "EmptyMessage"
                  "Enter a nonempty message before sending.")

          (and (:uncertain_turn conv)
               (not= trimmed (str/trim (str (get-in conv [:uncertain_turn :message])))))
          (refuse 409 "PendingTurnUnresolved"
                  "An uncertain turn is awaiting retry or abort on this conversation.")

          :else
          (let [turn-id (or (:turn_id cmd) (str "turn-" (random-uuid)))
                reply-id (or (:reply_id cmd) (str "reply-" (random-uuid)))
                reply-text (bounded-reply "text" trimmed)]
            {:ok true
             :events (cond-> []
                       (:uncertain_turn conv)
                       (conj {:type :TurnAborted
                              :conversation_id cid
                              :owner_id owner_id
                              :turn_id (get-in conv [:uncertain_turn :turn_id])})
                       true
                       (conj {:type :TurnRecorded
                              :turn_id turn-id
                              :conversation_id cid
                              :owner_id owner_id
                              :author "owner"
                              :modality "text"
                              :message trimmed}
                             {:type :TurnRecorded
                              :turn_id reply-id
                              :conversation_id cid
                              :owner_id owner_id
                              :author "assistant"
                              :modality "text"
                              :message reply-text}))})))

      :AbortTurn
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])]
        (cond
          (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))
          :else
          {:ok true
           :events [{:type :TurnAborted
                     :conversation_id cid
                     :owner_id owner_id
                     :turn_id (:turn_id cmd)}]}))

      :CompactContext
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])
            cmd-id (:command_id cmd)
            prior (get-in state [:compaction-commands [owner_id cid cmd-id]])]
        (cond
          (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))
          prior
          {:ok true :reused true :events []}
          (:compaction_held conv)
          (refuse 409 "CompactionHeld"
                  "Context compaction is held pending owner acknowledgement.")
          (:interrupted cmd)
          {:ok true
           :events [{:type :ContextCompactionHeld
                     :conversation_id cid
                     :owner_id owner_id
                     :command_id cmd-id
                     :reason "service-restarted"}]}
          :else
          {:ok true
           :events [{:type :ContextCompacted
                     :conversation_id cid
                     :owner_id owner_id
                     :command_id cmd-id}]}))

      :AcknowledgeCompactionHold
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])]
        (if (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))
          {:ok true
           :events [{:type :CompactionHoldCleared
                     :conversation_id cid
                     :owner_id owner_id
                     :command_id (:command_id cmd)}]}))

      :StartVoiceSession
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])]
        (if (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))
          {:ok true
           :events [{:type :VoiceSessionStarted
                     :voice_session_id (:voice_session_id cmd)
                     :conversation_id cid
                     :owner_id owner_id
                     :state "listening"}]}))

      :SubmitSpokenTurn
      (let [vsid (:voice_session_id cmd)
            vs (get-in state [:voice-sessions vsid])
            conv (when vs (get-in state [:conversations (:conversation_id vs)]))
            trimmed (str/trim (str (:transcript cmd)))]
        (cond
          (or (nil? vs) (not= owner_id (:owner_id vs)))
          (refuse 404 "UnknownVoiceSession"
                  (str "Voice session " vsid " was not found for this owner."))

          (= "stopped" (:state vs))
          (refuse 409 "VoiceSessionStopped"
                  (str "Voice session " vsid " is stopped. Start a new voice session to continue."))

          (str/blank? trimmed)
          (refuse 400 "EmptyTranscript"
                  "Speak or enter a nonempty transcript before sending.")

          (and conv (:uncertain_turn conv)
               (not= trimmed (str/trim (str (get-in conv [:uncertain_turn :message])))))
          (refuse 409 "PendingTurnUnresolved"
                  "An uncertain turn is awaiting retry or abort on this conversation.")

          :else
          (let [turn-id (or (:turn_id cmd) (str "vturn-" (random-uuid)))]
            {:ok true
             :events [{:type :SpokenTurnRecorded
                       :turn_id turn-id
                       :voice_session_id vsid
                       :conversation_id (:conversation_id vs)
                       :owner_id owner_id
                       :author "owner"
                       :modality "voice"
                       :transcript trimmed}]})))

      :InterruptVoice
      (let [vsid (:voice_session_id cmd)
            vs (get-in state [:voice-sessions vsid])]
        (cond
          (or (nil? vs) (not= owner_id (:owner_id vs)))
          (refuse 404 "UnknownVoiceSession"
                  (str "Voice session " vsid " was not found for this owner."))

          (= "stopped" (:state vs))
          (refuse 409 "VoiceSessionStopped"
                  (str "Voice session " vsid " is stopped. Start a new voice session to continue."))

          :else
          {:ok true
           :events [{:type :VoiceTurnInterrupted
                     :voice_session_id vsid
                     :owner_id owner_id}]}))

      :ToggleVoiceMute
      (let [vsid (:voice_session_id cmd)
            vs (get-in state [:voice-sessions vsid])]
        (cond
          (or (nil? vs) (not= owner_id (:owner_id vs)))
          (refuse 404 "UnknownVoiceSession"
                  (str "Voice session " vsid " was not found for this owner."))

          (= "stopped" (:state vs))
          (refuse 409 "VoiceSessionStopped"
                  (str "Voice session " vsid " is stopped. Start a new voice session to continue."))

          :else
          {:ok true
           :events [{:type :VoiceMuteToggled
                     :voice_session_id vsid
                     :owner_id owner_id
                     :muted (not (boolean (:muted vs)))}]}))

      :StopVoiceSession
      (let [vsid (:voice_session_id cmd)
            vs (get-in state [:voice-sessions vsid])]
        (if (or (nil? vs) (not= owner_id (:owner_id vs)))
          (refuse 404 "UnknownVoiceSession"
                  (str "Voice session " vsid " was not found for this owner."))
          (let [reason (let [r (str/trim (str (:reason cmd)))]
                         (if (str/blank? r) "owner-stop" r))
                diag-id (str "diag-" vsid)
                filter-mode (get-in state [:audio-filter-by-owner owner_id] "voxlock")
                existing (get-in state [:diagnostics-by-owner owner_id] [])
                evict-events (if (>= (count existing) 5)
                               (mapv (fn [d] {:type :AudioDiagnosticEvicted
                                              :diag_id (:id d)
                                              :owner_id owner_id})
                                     (take (- (count existing) 4) existing))
                               [])]
            {:ok true
             :events (into [{:type :VoiceSessionStopped
                             :voice_session_id vsid
                             :owner_id owner_id
                             :reason reason}
                            {:type :AudioDiagnosticRecorded
                             :diag_id diag-id
                             :owner_id owner_id
                             :voice_session_id vsid
                             :filter_mode filter-mode
                             :dropped_chunks 0}]
                           evict-events)})))

      :TransformModality
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])]
        (if (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))
          {:ok true
           :events [{:type :ModalityTransformed
                     :conversation_id cid
                     :owner_id owner_id
                     :modality (:modality cmd)
                     :source_ref (:source_ref cmd)}]}))

      :SubmitCanvasEdit
      (let [cid (:conversation_id cmd)
            conv (get-in state [:conversations cid])]
        (if (or (nil? conv) (not= owner_id (:owner_id conv)))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))
          {:ok true
           :events [{:type :CanvasEditRecorded
                     :conversation_id cid
                     :owner_id owner_id
                     :summary (:summary cmd)}]}))

      :AdmitTask
      (let [req-id (str/trim (str (:request_id cmd)))
            ws (str/trim (str (:workspace cmd)))
            instr (str/trim (str (:instruction cmd)))]
        (cond
          (not (eligible-workspace? ws))
          (refuse 422 "IneligibleWorkspace"
                  (str "Workspace " ws " is not eligible for task admission."))

          (or (str/blank? req-id) (str/blank? instr))
          (refuse 400 "InvalidTaskInput"
                  "Provide a nonempty Request ID, Workspace, and Instruction.")

          :else
          (let [existing-id (get-in state [:tasks-by-request [owner_id req-id]])
                existing (when existing-id (get-in state [:tasks existing-id]))]
            (cond
              (nil? existing)
              (let [tid (or (:task_id cmd) (str "task-" (random-uuid)))]
                {:ok true
                 :reused false
                 :task_id tid
                 :events [{:type :TaskAdmitted
                           :task_id tid
                           :owner_id owner_id
                           :request_id req-id
                           :workspace ws
                           :instruction instr}]})

              (= (canonical-task-input (:workspace existing) (:instruction existing))
                 (canonical-task-input ws instr))
              {:ok true
               :reused true
               :task_id (:id existing)
               :events [{:type :TaskReused
                         :task_id (:id existing)
                         :owner_id owner_id
                         :request_id req-id}]}

              :else
              {:ok false
               :status 409
               :code "ConflictingRequestId"
               :error "ConflictingRequestId"
               :message (str "Request ID " req-id " was already used with different input. Submit a fresh request ID for new work.")
               :events [{:type :TaskConflictRefused
                         :owner_id owner_id
                         :request_id req-id
                         :message (str "Conflicting request ID " req-id)}]}))))

      :AttachTaskRouting
      (let [tid (:task_id cmd)
            task (get-in state [:tasks tid])
            prev-tid (get-in state [:active-route-by-owner owner_id])]
        (if (or (nil? task) (not= owner_id (:owner_id task)))
          (refuse 404 "UnknownTask" (str "Task " tid " was not found for this owner."))
          {:ok true
           :events (cond-> []
                     (and prev-tid (not= prev-tid tid))
                     (conj {:type :TaskRoutingDetached :owner_id owner_id :task_id prev-tid})
                     true
                     (conj {:type :TaskRoutingAttached :owner_id owner_id :task_id tid}))}))

      :DetachTaskRouting
      (let [tid (:task_id cmd)
            task (get-in state [:tasks tid])]
        (if (or (nil? task) (not= owner_id (:owner_id task)))
          (refuse 404 "UnknownTask" (str "Task " tid " was not found for this owner."))
          {:ok true
           :events [{:type :TaskRoutingDetached :owner_id owner_id :task_id tid}]}))

      :CancelTask
      (let [tid (:task_id cmd)
            task (get-in state [:tasks tid])]
        (cond
          (or (nil? task) (not= owner_id (:owner_id task)))
          (refuse 404 "UnknownTask" (str "Task " tid " was not found for this owner."))

          (contains? #{"completed" "failed" "canceled"} (:status task))
          (refuse 409 "TaskAlreadyTerminal"
                  (str "Task " tid " is already " (:status task) " and cannot be canceled."))

          :else
          {:ok true
           :events [{:type :TaskCanceled :owner_id owner_id :task_id tid}]}))

      :CompleteTask
      (let [tid (:task_id cmd)
            task (get-in state [:tasks tid])]
        (if (or (nil? task) (not= owner_id (:owner_id task)))
          (refuse 404 "UnknownTask" (str "Task " tid " was not found for this owner."))
          {:ok true
           :events [{:type :TaskCompleted :owner_id owner_id :task_id tid :summary (or (:summary cmd) "Completed")}]}))

      :RecordAgentActionTrace
      (let [tid (:task_id cmd)
            task (get-in state [:tasks tid])]
        (if (or (nil? task) (not= owner_id (:owner_id task)))
          (refuse 404 "UnknownTask" (str "Task " tid " was not found for this owner."))
          {:ok true
           :events [{:type :AgentActionTraceRecorded :owner_id owner_id :task_id tid :summary (:summary cmd)}]}))

      :CaptureNote
      (let [title (str/trim (str (:title cmd)))
            summary (str/trim (str (:summary cmd)))
            cid (when-not (str/blank? (str (:conversation_id cmd)))
                  (str/trim (str (:conversation_id cmd))))]
        (cond
          (or (str/blank? title) (str/blank? summary))
          (refuse 400 "EmptyNote"
                  "Provide a nonempty title and summary to capture a knowledge note.")

          (and cid (not= owner_id (get-in state [:conversations cid :owner_id])))
          (refuse 404 "UnknownConversation"
                  (str "Conversation " cid " was not found for this owner."))

          :else
          {:ok true
           :events [{:type :KnowledgeNoteCaptured
                     :note_id (:note_id cmd)
                     :owner_id owner_id
                     :title title
                     :summary summary
                     :topics (vec (or (:topics cmd) []))
                     :source_conversation_id cid
                     :evidence_quote (:evidence_quote cmd)
                     :status "proposed"}]}))

      :CorrectNoteEvidence
      (let [nid (:note_id cmd)
            note (get-in state [:notes nid])]
        (cond
          (or (nil? note) (not= owner_id (:owner_id note)))
          (refuse 404 "UnknownNote"
                  (str "Knowledge note " nid " was not found for this owner."))

          (not= "proposed" (:status note))
          (refuse 409 "NoteAlreadyReviewed"
                  (str "Knowledge note " nid " has already been reviewed."))

          :else
          {:ok true
           :events [{:type :KnowledgeNoteEvidenceCorrected
                     :note_id nid
                     :owner_id owner_id
                     :quote (:quote cmd)}]}))

      :ApproveNote
      (let [nid (:note_id cmd)
            note (get-in state [:notes nid])]
        (cond
          (or (nil? note) (not= owner_id (:owner_id note)))
          (refuse 404 "UnknownNote"
                  (str "Knowledge note " nid " was not found for this owner."))

          (not= "proposed" (:status note))
          (refuse 409 "NoteAlreadyReviewed"
                  (str "Knowledge note " nid " has already been reviewed."))

          :else
          {:ok true
           :events [{:type :KnowledgeNoteConfirmed
                     :note_id nid
                     :owner_id owner_id}]}))

      :RejectNote
      (let [nid (:note_id cmd)
            note (get-in state [:notes nid])]
        (cond
          (or (nil? note) (not= owner_id (:owner_id note)))
          (refuse 404 "UnknownNote"
                  (str "Knowledge note " nid " was not found for this owner."))

          (not= "proposed" (:status note))
          (refuse 409 "NoteAlreadyReviewed"
                  (str "Knowledge note " nid " has already been reviewed."))

          :else
          {:ok true
           :events [{:type :KnowledgeNoteRejected
                     :note_id nid
                     :owner_id owner_id}]}))

      :SupersedeNote
      (let [nid (:note_id cmd)
            note (get-in state [:notes nid])
            new-id (:new_note_id cmd)
            title (str/trim (str (:title cmd)))
            summary (str/trim (str (:summary cmd)))]
        (cond
          (or (nil? note) (not= owner_id (:owner_id note)))
          (refuse 404 "UnknownNote"
                  (str "Knowledge note " nid " was not found for this owner."))

          (not= "confirmed" (:status note))
          (refuse 409 "NoteNotConfirmed"
                  "Only confirmed notes can be superseded.")

          (or (str/blank? title) (str/blank? summary))
          (refuse 400 "EmptyNote"
                  "Provide a nonempty replacement title and summary.")

          :else
          (let [now-str (str (java.time.Instant/now))
                evts [{:type :KnowledgeNoteSuperseded
                       :note_id nid
                       :owner_id owner_id
                       :superseded_by new-id
                       :valid_to now-str}
                      {:type :KnowledgeNoteCaptured
                       :note_id new-id
                       :owner_id owner_id
                       :title title
                       :summary summary
                       :topics (vec (or (:topics note) []))
                       :supersedes_note_id nid
                       :status "proposed"}]
                evts (if (false? (:auto_confirm cmd))
                       evts
                       (conj evts {:type :KnowledgeNoteConfirmed
                                   :note_id new-id
                                   :owner_id owner_id}))]
            {:ok true :events evts})))

      :AttributeNoteSource
      (let [nid (:note_id cmd)
            note (get-in state [:notes nid])
            person (str/trim (str (:person cmd)))
            source (str/trim (str (:source cmd)))
            url (str/trim (str (:url cmd)))]
        (cond
          (or (nil? note) (not= owner_id (:owner_id note)))
          (refuse 404 "UnknownNote"
                  (str "Knowledge note " nid " was not found for this owner."))

          (or (str/blank? person) (str/blank? source) (not (valid-external-url? url)))
          (refuse 400 "InvalidSource"
                  "Provide a person name, source title, and valid external link.")

          :else
          {:ok true
           :events [{:type :NoteAttributionRecorded
                     :note_id nid
                     :owner_id owner_id
                     :person person
                     :source source
                     :url url}]}))

      :SelectAudioFilter
      {:ok true
       :events [{:type :AudioFilterSelected
                 :owner_id owner_id
                 :filter_mode (:filter_mode cmd)}]})))
