(ns kipina.service.voice
  "Live Voice & Canvas Bounded Context (C3 Component: service/voice).
   Enforces explicit opt-in start, owner isolation, shared conversation history,
   barge-in keeping :listening open (Q1/SR-02.1), explicit stop + diagnostic capture."
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.decider :as decider]
            [kipina.grain :as grain]
            [kipina.service.conversation :as conv-svc]
            [kipina.service.diagnostics :as diag-svc]))

(defn- format-vs [vs]
  {:id (:id vs)
   :ownerId (:owner_id vs)
   :conversationId (:conversation_id vs)
   :state (:state vs)
   :muted (= 1 (:muted vs))
   :playbackActive (= 1 (:playback_active vs))
   :stopReason (:stop_reason vs)
   :createdAt (:created_at vs)
   :updatedAt (:updated_at vs)})

(defn get-voice-session [ds owner-id voice-session-id]
  (when-let [vs (db/query-one ds ["SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?" voice-session-id owner-id])]
    (let [conv (conv-svc/get-conversation ds owner-id (:conversation_id vs))]
      (assoc (format-vs vs) :turns (or (:turns conv) [])))))

(defn list-voice-sessions [ds owner-id]
  (let [rows (db/query ds ["SELECT * FROM voice_sessions WHERE owner_id = ? ORDER BY created_at DESC, rowid DESC" owner-id])]
    (mapv format-vs rows)))

(defn start-voice-session! [ds owner-id conversation-id]
  (let [cid (str/trim (str conversation-id))
        conv (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (if (nil? conv)
      {:ok false
       :status 404
       :code "UnknownConversation"
       :error "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}
      (let [vsid (str "vs-" (subs (str (random-uuid)) 0 8))]
        (grain/validate-command! {:type :StartVoiceSession
                                  :owner_id owner-id
                                  :conversation_id cid
                                  :voice_session_id vsid})
        (db/commit-events! ds [{:type :VoiceSessionStarted
                                :voice_session_id vsid
                                :conversation_id cid
                                :owner_id owner-id
                                :state "listening"}]
                           {:aggregate-type :voice :aggregate-id vsid})
        (let [vs (get-voice-session ds owner-id vsid)]
          {:ok true
           :status 201
           :voiceSessionId vsid
           :conversationId cid
           :state "listening"
           :voiceSession vs
           :turns (:turns vs)
           :message (str "Voice session " vsid " listening on " cid ".")})))))

(defn submit-spoken-turn! [ds owner-id voice-session-id {:keys [transcript]}]
  (let [vsid (str/trim (str voice-session-id))
        raw-tr (str (or transcript ""))
        trimmed (str/trim raw-tr)
        vs (db/query-one ds ["SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?" vsid owner-id])]
    (cond
      (nil? vs)
      {:ok false
       :status 404
       :code "UnknownVoiceSession"
       :error "UnknownVoiceSession"
       :offers ["StartVoiceSession"]
       :message (str "Voice session " vsid " was not found for this owner.")}

      (= "stopped" (:state vs))
      {:ok false
       :status 409
       :code "VoiceSessionStopped"
       :error "VoiceSessionStopped"
       :offers ["StartVoiceSession"]
       :message (str "Voice session " vsid " is stopped. Start a new voice session to continue.")}

      (str/blank? trimmed)
      {:ok false
       :status 400
       :code "EmptyTranscript"
       :error "EmptyTranscript"
       :message "Speak or enter a nonempty transcript before sending."}

      :else
      (let [cid (:conversation_id vs)
            conv (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
        (if (and (:pending_uncertain_turn_id conv)
                 (not= trimmed (str/trim (str (:pending_uncertain_message conv)))))
          {:ok false
           :status 409
           :code "PendingTurnUnresolved"
           :error "PendingTurnUnresolved"
           :message "An uncertain turn is awaiting retry or abort on this conversation."}
          (let [turn-id (str "vturn-" (random-uuid))
                reply-id (str "vreply-" (random-uuid))
                reply-text (decider/bounded-reply "voice" trimmed)
                canvas-md (str "flowchart TD\n  Owner[\"Spoken: " (subs trimmed 0 (min 32 (count trimmed))) "\"] --> Kipina[\"Kipina Voice\"] --> Next[\"Ready for follow-up\"]")
                events (cond-> []
                         (:pending_uncertain_turn_id conv)
                         (conj {:type :TurnAborted
                                :conversation_id cid
                                :owner_id owner-id
                                :turn_id (:pending_uncertain_turn_id conv)})
                         true
                         (conj {:type :SpokenTurnRecorded
                                :turn_id turn-id
                                :voice_session_id vsid
                                :conversation_id cid
                                :owner_id owner-id
                                :author "owner"
                                :modality "voice"
                                :transcript trimmed}
                               {:type :TurnRecorded
                                :turn_id reply-id
                                :conversation_id cid
                                :owner_id owner-id
                                :author "assistant"
                                :modality "voice"
                                :message reply-text}
                               {:type :VisualPresentationRendered
                                :conversation_id cid
                                :owner_id owner-id
                                :modality "mermaid"
                                :content canvas-md}))]
            (db/commit-events! ds events {:aggregate-type :voice :aggregate-id vsid})
            (let [updated (get-voice-session ds owner-id vsid)]
              {:ok true
               :status 200
               :voiceSessionId vsid
               :conversationId cid
               :state "listening"
               :voiceSession updated
               :turns (:turns updated)
               :canvas {:modality "mermaid" :content canvas-md}
               :message (str "Recorded spoken turn in conversation " cid ".")})))))))

(defn interrupt-voice!
  "Barge-in interruption: cancels active speech playback while keeping :listening open (Q1 / SR-02.1)."
  [ds owner-id voice-session-id]
  (let [vsid (str/trim (str voice-session-id))
        vs (db/query-one ds ["SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?" vsid owner-id])]
    (cond
      (nil? vs)
      {:ok false :status 404 :code "UnknownVoiceSession"
       :message (str "Voice session " vsid " was not found for this owner.")}

      (= "stopped" (:state vs))
      {:ok false :status 409 :code "VoiceSessionStopped"
       :message (str "Voice session " vsid " is stopped. Start a new voice session to continue.")}

      :else
      (do
        (db/commit-events! ds [{:type :VoiceTurnInterrupted
                                :voice_session_id vsid
                                :owner_id owner-id}]
                           {:aggregate-type :voice :aggregate-id vsid})
        (let [updated (get-voice-session ds owner-id vsid)]
          {:ok true
           :status 200
           :voiceSessionId vsid
           :conversationId (:conversation_id updated)
           :state "listening"
           :playbackActive false
           :interrupted true
           :voiceSession updated
           :message (str "Interrupted playback; voice session " vsid " remains listening.")})))))

(defn toggle-mute! [ds owner-id voice-session-id]
  (let [vsid (str/trim (str voice-session-id))
        vs (db/query-one ds ["SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?" vsid owner-id])]
    (cond
      (nil? vs)
      {:ok false :status 404 :code "UnknownVoiceSession"
       :message (str "Voice session " vsid " was not found for this owner.")}

      (= "stopped" (:state vs))
      {:ok false :status 409 :code "VoiceSessionStopped"
       :message (str "Voice session " vsid " is stopped. Start a new voice session to continue.")}

      :else
      (let [new-muted (zero? (:muted vs))]
        (db/commit-events! ds [{:type :VoiceMuteToggled
                                :voice_session_id vsid
                                :owner_id owner-id
                                :muted new-muted}]
                           {:aggregate-type :voice :aggregate-id vsid})
        (let [updated (get-voice-session ds owner-id vsid)]
          {:ok true
           :status 200
           :voiceSessionId vsid
           :state (:state updated)
           :muted (:muted updated)
           :voiceSession updated})))))

(defn stop-voice-session! [ds owner-id voice-session-id {:keys [reason]}]
  (let [vsid (str/trim (str voice-session-id))
        stop-reason (let [r (str/trim (str reason))]
                      (if (str/blank? r) "owner-stop" r))]
    (db/with-write-tx ds
      (fn [conn]
        (let [vs (db/query-one-tx conn ["SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?" vsid owner-id])]
          (if (nil? vs)
            {:ok false
             :status 404
             :code "UnknownVoiceSession"
             :error "UnknownVoiceSession"
             :message (str "Voice session " vsid " was not found for this owner.")}
            (let [filter-mode (or (:audio_filter (db/query-one-tx conn ["SELECT audio_filter FROM owner_prefs WHERE owner_id = ?" owner-id]))
                                  "voxlock")
                  existing-diags (db/query-tx conn ["SELECT id FROM audio_diagnostics WHERE owner_id = ? ORDER BY seq ASC" owner-id])
                  diag-id (str "diag-" vsid "-" (subs (str (random-uuid)) 0 6))]
              (db/append-event-in-tx! conn {:type :VoiceSessionStopped
                                            :voice_session_id vsid
                                            :owner_id owner-id
                                            :reason stop-reason}
                                      {:aggregate-type :voice :aggregate-id vsid})
              (db/append-event-in-tx! conn {:type :AudioDiagnosticRecorded
                                            :diag_id diag-id
                                            :owner_id owner-id
                                            :voice_session_id vsid
                                            :filter_mode filter-mode
                                            :dropped_chunks 0}
                                      {:aggregate-type :diagnostics :aggregate-id diag-id})
              (let [total (inc (count existing-diags))]
                (when (> total 5)
                  (doseq [evict (take (- total 5) existing-diags)]
                    (db/append-event-in-tx! conn {:type :AudioDiagnosticEvicted
                                                  :diag_id (:id evict)
                                                  :owner_id owner-id}
                                            {:aggregate-type :diagnostics :aggregate-id (:id evict)}))))
              (let [updated (db/query-one-tx conn ["SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?" vsid owner-id])]
                {:ok true
                 :status 200
                 :voiceSessionId vsid
                 :conversationId (:conversation_id updated)
                 :state "stopped"
                 :reason stop-reason
                 :diagnosticId diag-id
                 :voiceSession (format-vs updated)
                 :message (str "Stopped voice session " vsid ".")}))))))))

(defn transform-modality! [ds owner-id conversation-id {:keys [modality sourceRef content]}]
  (let [cid (str/trim (str conversation-id))
        conv (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (if (nil? conv)
      {:ok false :status 404 :code "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}
      (let [mod-str (if (str/blank? (str modality)) "diagram" (str/trim (str modality)))
            src (if (str/blank? (str sourceRef)) cid (str/trim (str sourceRef)))
            rendered (or content (str "Modality[" mod-str "] for " src))]
        (db/commit-events! ds [{:type :ModalityTransformed
                                :conversation_id cid
                                :owner_id owner-id
                                :modality mod-str
                                :source_ref src
                                :content rendered}]
                           {:aggregate-type :voice :aggregate-id cid})
        {:ok true :status 200 :conversationId cid :modality mod-str :sourceRef src :content rendered}))))

(defn submit-canvas-edit! [ds owner-id conversation-id {:keys [summary sourceRef]}]
  (let [cid (str/trim (str conversation-id))
        conv (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (cond
      (nil? conv)
      {:ok false :status 404 :code "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}

      (str/blank? (str summary))
      {:ok false :status 400 :code "EmptyEdit" :message "Provide a canvas edit summary."}

      :else
      (do
        (db/commit-events! ds [{:type :CanvasEditRecorded
                                :conversation_id cid
                                :owner_id owner-id
                                :source_ref sourceRef
                                :summary (str/trim (str summary))}]
                           {:aggregate-type :voice :aggregate-id cid})
        {:ok true :status 200 :conversationId cid :summary (str/trim (str summary))}))))
