(ns kipina.service.voice
  (:require [kipina.llm :as llm]
            [kipina.store :as store]
            [kipina.service.conversation :as conv]
            [kipina.service.diagnostics :as diag]))

(defn row->voice-session [r]
  {:voiceSessionId (.-id r)
   :id (.-id r)
   :ownerId (.-owner_id r)
   :conversationId (.-conversation_id r)
   :state (.-state r)
   :muted (= (.-muted r) 1)
   :stopReason (.-stop_reason r)
   :startedAt (.-started_at r)
   :stoppedAt (.-stopped_at r)})

(defn list-voice-sessions [store owner-id]
  (let [rows (.all (.prepare (.-db store) "SELECT * FROM voice_sessions WHERE owner_id = ? ORDER BY started_at DESC, rowid DESC") owner-id)]
    (.map rows row->voice-session)))

(defn get-voice-session [store owner-id voice-session-id]
  (let [vsid (.trim (str (or voice-session-id "")))
        row (when (not= vsid "")
              (.get (.prepare (.-db store) "SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?") vsid owner-id))]
    (when row (row->voice-session row))))

(defn start-voice-session [store owner-id conversation-id]
  (let [cid (.trim (str (or conversation-id "")))
        c (conv/get-conversation store owner-id cid)]
    (if-not c
      {:ok false
       :status 404
       :error "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}
      (let [vs-id (store/new-id "vs")
            ts (store/now-iso)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "INSERT INTO voice_sessions (id, owner_id, conversation_id, state, muted, stop_reason, started_at, stopped_at) VALUES (?, ?, ?, 'listening', 0, NULL, ?, NULL)")
                 vs-id owner-id cid ts)
           ((.-appendEvent store) owner-id "voice" vs-id "VoiceSessionStarted"
                                  #js {:voiceSessionId vs-id :conversationId cid :state "listening"})))
        {:ok true
         :status 201
         :voiceSessionId vs-id
         :conversationId cid
         :state "listening"
         :voiceSession {:voiceSessionId vs-id :id vs-id :ownerId owner-id :conversationId cid :state "listening" :muted false :startedAt ts}
         :message (str "Voice session " vs-id " listening on " cid ".")}))))

(defn ^:async submit-spoken-turn [store owner-id voice-session-id transcript]
  (let [vsid (.trim (str (or voice-session-id "")))
        txt (.trim (str (or transcript "")))
        vs (.get (.prepare (.-db store) "SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?") vsid owner-id)]
    (cond
      (not vs)
      {:ok false
       :status 404
       :error "UnknownVoiceSession"
       :message (str "Voice session " vsid " was not found for this owner.")}

      (= (.-state vs) "stopped")
      {:ok false
       :status 409
       :error "VoiceSessionStopped"
       :message (str "Voice session " vsid " is stopped. Start a new voice session to continue.")}

      (= txt "")
      {:ok false
       :status 400
       :error "EmptyTranscript"
       :message "Speak or enter a nonempty transcript before sending."}

      :else
      (let [cid (.-conversation_id vs)
            c (.get (.prepare (.-db store) "SELECT * FROM conversations WHERE id = ? AND owner_id = ?") cid owner-id)]
        (if-not c
          {:ok false :status 404 :error "UnknownConversation" :message (str "Conversation " cid " was not found for this owner.")}
          (if (.-uncertain_turn_id c)
            {:ok false
             :status 409
             :error "PendingTurnUnresolved"
             :message (str "Uncertain turn " (.-uncertain_turn_id c) " is unresolved. Retry or abort it first.")}
            (let [llm-res (js-await (llm/generate-reply
                                     (.-db store) owner-id cid txt "voice"
                                     (fn [] (conv/build-bounded-reply (.-db store) owner-id cid txt "voice"))))]
              ((.-withTx store)
               (fn [tx-db]
                 (let [ts (store/now-iso)
                       max-seq-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM turns WHERE conversation_id = ? AND owner_id = ?") cid owner-id)
                       base-seq (.-m max-seq-row)
                       owner-turn-id (store/new-id "turn")
                       asst-turn-id (store/new-id "turn")
                       owner-seq (inc base-seq)
                       asst-seq (+ base-seq 2)
                       reply (:reply llm-res)
                       owner-turn-obj #js {:id owner-turn-id :seq owner-seq :author "owner" :modality "voice" :message txt :createdAt ts}
                       asst-turn-obj #js {:id asst-turn-id :seq asst-seq :author "assistant" :modality "voice" :message reply :createdAt ts}]
                   (.run (.prepare tx-db "INSERT INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, 'owner', 'voice', ?, NULL, 0, 0, ?)")
                         owner-turn-id cid owner-id owner-seq txt ts)
                   (.run (.prepare tx-db "INSERT INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, 'assistant', 'voice', ?, NULL, 0, 0, ?)")
                         asst-turn-id cid owner-id asst-seq reply ts)
                   (.run (.prepare tx-db "UPDATE conversations SET updated_at = ? WHERE id = ? AND owner_id = ?") ts cid owner-id)
                   ((.-appendEvent store) owner-id "voice" vsid "SpokenTurnRecorded"
                                          #js {:voiceSessionId vsid
                                               :conversationId cid
                                               :modality "voice"
                                               :transcript txt
                                               :ownerTurn owner-turn-obj
                                               :assistantTurn asst-turn-obj})
                   (let [trows (.all (.prepare tx-db "SELECT * FROM turns WHERE conversation_id = ? AND owner_id = ? ORDER BY seq ASC") cid owner-id)]
                     {:ok true
                      :status 201
                      :voiceSessionId vsid
                      :conversationId cid
                      :turn {:turnId owner-turn-id :seq owner-seq :author "owner" :modality "voice" :message txt :createdAt ts}
                      :assistantTurn {:turnId asst-turn-id :seq asst-seq :author "assistant" :modality "voice" :message reply :createdAt ts}
                      :turns (.map trows conv/row->turn)
                      :message (str "Recorded spoken turn in conversation " cid ".")})))))))))))

(defn interrupt-voice-session [store owner-id voice-session-id]
  (let [vsid (.trim (str (or voice-session-id "")))
        vs (.get (.prepare (.-db store) "SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?") vsid owner-id)]
    (cond
      (not vs)
      {:ok false :status 404 :error "UnknownVoiceSession" :message (str "Voice session " vsid " was not found for this owner.")}

      (= (.-state vs) "stopped")
      {:ok false :status 409 :error "VoiceSessionStopped" :message (str "Voice session " vsid " is stopped. Start a new voice session to continue.")}

      :else
      ((.-withTx store)
       (fn [_tx-db]
         ((.-appendEvent store) owner-id "voice" vsid "VoiceTurnInterrupted"
                                #js {:voiceSessionId vsid :conversationId (.-conversation_id vs) :state "listening"})
         {:ok true
          :status 200
          :voiceSessionId vsid
          :conversationId (.-conversation_id vs)
          :state "listening"
          :message (str "Interrupted playback; voice session " vsid " remains listening.")})))))

(defn toggle-voice-mute [store owner-id voice-session-id]
  (let [vsid (.trim (str (or voice-session-id "")))
        vs (.get (.prepare (.-db store) "SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?") vsid owner-id)]
    (if-not vs
      {:ok false :status 404 :error "UnknownVoiceSession" :message (str "Voice session " vsid " was not found for this owner.")}
      (let [next-muted (if (= (.-muted vs) 1) 0 1)]
        ((.-withTx store)
         (fn [tx-db]
           (.run (.prepare tx-db "UPDATE voice_sessions SET muted = ? WHERE id = ? AND owner_id = ?") next-muted vsid owner-id)
           ((.-appendEvent store) owner-id "voice" vsid "VoiceMuteToggled"
                                  #js {:voiceSessionId vsid :muted (= next-muted 1)})))
        {:ok true :status 200 :voiceSessionId vsid :muted (= next-muted 1)}))))

(defn stop-voice-session [store owner-id voice-session-id reason]
  (let [vsid (.trim (str (or voice-session-id "")))
        vs (.get (.prepare (.-db store) "SELECT * FROM voice_sessions WHERE id = ? AND owner_id = ?") vsid owner-id)]
    (if-not vs
      {:ok false
       :status 404
       :error "UnknownVoiceSession"
       :message (str "Voice session " vsid " was not found for this owner.")}
      (let [clean-reason (let [r (.trim (str (or reason "")))]
                           (if (= r "") "owner-stop" r))
            ts (store/now-iso)
            already-stopped? (= (.-state vs) "stopped")
            dur-ms (max 250 (- (.getTime (js/Date. ts)) (.getTime (js/Date. (.-started_at vs)))))]
        (if already-stopped?
          {:ok true
           :status 200
           :voiceSessionId vsid
           :conversationId (.-conversation_id vs)
           :state "stopped"
           :reason (or (.-stop_reason vs) clean-reason)
           :message (str "Stopped voice session " vsid ".")}
          (let [diag-id ((.-withTx store)
                         (fn [tx-db]
                           (.run (.prepare tx-db "UPDATE voice_sessions SET state = 'stopped', stop_reason = ?, stopped_at = ? WHERE id = ? AND owner_id = ?")
                                 clean-reason ts vsid owner-id)
                           ((.-appendEvent store) owner-id "voice" vsid "VoiceSessionStopped"
                                                  #js {:voiceSessionId vsid :conversationId (.-conversation_id vs) :reason clean-reason})
                           (diag/record-on-voice-stop-tx! store tx-db owner-id vsid (.-conversation_id vs) dur-ms)))]
            {:ok true
             :status 200
             :voiceSessionId vsid
             :conversationId (.-conversation_id vs)
             :state "stopped"
             :reason clean-reason
             :diagnosticId diag-id
             :message (str "Stopped voice session " vsid ".")}))))))
