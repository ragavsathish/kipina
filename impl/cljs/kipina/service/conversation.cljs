(ns kipina.service.conversation
  (:require [kipina.llm :as llm]
            [kipina.store :as store]))

(defn row->turn [r]
  {:turnId (.-id r)
   :id (.-id r)
   :conversationId (.-conversation_id r)
   :seq (.-seq r)
   :author (.-author r)
   :modality (.-modality r)
   :message (.-message r)
   :toolActivity (when (.-tool_activity r) (store/parse-json-safe (.-tool_activity r) nil))
   :uncertain (= (.-uncertain r) 1)
   :aborted (= (.-aborted r) 1)
   :createdAt (.-created_at r)})

(defn row->conversation [r turns]
  {:conversationId (.-id r)
   :id (.-id r)
   :ownerId (.-owner_id r)
   :title (.-title r)
   :compactionHeld (= (.-compaction_held r) 1)
   :compactionCommandId (.-compaction_command_id r)
   :compactionReason (.-compaction_reason r)
   :compactionSummary (.-compaction_summary r)
   :uncertainTurnId (.-uncertain_turn_id r)
   :createdAt (.-created_at r)
   :updatedAt (.-updated_at r)
   :turns (or turns [])})

(defn list-conversations [store owner-id]
  (let [db (.-db store)
        rows (.all (.prepare db "SELECT * FROM conversations WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC") owner-id)]
    (.map rows (fn [r]
                 (let [trows (.all (.prepare db "SELECT * FROM turns WHERE conversation_id = ? AND owner_id = ? ORDER BY seq ASC") (.-id r) owner-id)]
                   (row->conversation r (.map trows row->turn)))))))

(defn get-conversation [store owner-id conversation-id]
  (let [db (.-db store)
        cid (.trim (str (or conversation-id "")))
        row (when (not= cid "")
              (.get (.prepare db "SELECT * FROM conversations WHERE id = ? AND owner_id = ?") cid owner-id))]
    (when row
      (let [trows (.all (.prepare db "SELECT * FROM turns WHERE conversation_id = ? AND owner_id = ? ORDER BY seq ASC") cid owner-id)]
        (row->conversation row (.map trows row->turn))))))

(defn build-bounded-reply [db owner-id conversation-id user-msg modality]
  (let [tasks-count (.-cnt (.get (.prepare db "SELECT COUNT(*) AS cnt FROM tasks WHERE owner_id = ?") owner-id))
        notes-count (.-cnt (.get (.prepare db "SELECT COUNT(*) AS cnt FROM knowledge_notes WHERE owner_id = ? AND status != 'superseded'") owner-id))
        snippet (if (> (.-length user-msg) 120)
                  (str (.slice user-msg 0 117) "...")
                  user-msg)]
    (str "Acknowledged (" modality "): \"" snippet "\" — workspace context has " tasks-count " task(s) and " notes-count " active knowledge note(s) in conversation " conversation-id ".")))

(defn start-conversation [store owner-id title]
  (let [clean-title (let [t (.trim (str (or title "")))]
                      (if (= t "") "Untitled conversation" t))
        conv-id (store/new-id "conv")
        ts (store/now-iso)]
    ((.-withTx store)
     (fn [tx-db]
       (.run (.prepare tx-db "INSERT INTO conversations (id, owner_id, title, compaction_held, uncertain_turn_id, created_at, updated_at) VALUES (?, ?, ?, 0, NULL, ?, ?)")
             conv-id owner-id clean-title ts ts)
       ((.-appendEvent store) owner-id "conversation" conv-id "ConversationStarted"
                              #js {:conversationId conv-id :title clean-title})))
    {:ok true
     :status 201
     :conversationId conv-id
     :title clean-title
     :conversation {:conversationId conv-id
                    :id conv-id
                    :ownerId owner-id
                    :title clean-title
                    :compactionHeld false
                    :uncertainTurnId nil
                    :turns []
                    :createdAt ts
                    :updatedAt ts}
     :message (str "Started conversation " conv-id ".")}))

(defn ^:async submit-turn [store owner-id conversation-id message opts]
  (let [cid (.trim (str (or conversation-id "")))
        msg (.trim (str (or message "")))
        options (or opts #js {})]
    (if (= msg "")
      {:ok false
       :status 400
       :error "EmptyMessage"
       :message "Enter a nonempty message before sending."}
      (let [conv (.get (.prepare (.-db store) "SELECT * FROM conversations WHERE id = ? AND owner_id = ?") cid owner-id)]
        (if-not conv
          {:ok false
           :status 404
           :error "UnknownConversation"
           :message (str "Conversation " cid " was not found for this owner.")}
          (let [uncertain-id (.-uncertain_turn_id conv)]
            (if (and uncertain-id
                     (let [ut (.get (.prepare (.-db store) "SELECT message FROM turns WHERE id = ? AND owner_id = ?") uncertain-id owner-id)]
                       (and ut (not= (.trim (.-message ut)) msg))))
              {:ok false
               :status 409
               :error "PendingTurnUnresolved"
               :message (str "Uncertain turn " uncertain-id " is unresolved. Retry the same message or abort it first.")}
              (let [mark-uncertain? (= (.-uncertain options) true)
                    llm-res (when-not mark-uncertain?
                              (js-await (llm/generate-reply
                                         (.-db store) owner-id cid msg "text"
                                         (fn [] (build-bounded-reply (.-db store) owner-id cid msg "text")))))]
                ((.-withTx store)
                 (fn [tx-db]
                   (let [ts (store/now-iso)
                         max-seq-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM turns WHERE conversation_id = ? AND owner_id = ?") cid owner-id)
                         base-seq (.-m max-seq-row)]
                     (if mark-uncertain?
                       (let [turn-id (store/new-id "turn")
                             turn-seq (inc base-seq)]
                         (.run (.prepare tx-db "INSERT INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, 'owner', 'text', ?, NULL, 1, 0, ?)")
                               turn-id cid owner-id turn-seq msg ts)
                         (.run (.prepare tx-db "UPDATE conversations SET uncertain_turn_id = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                               turn-id ts cid owner-id)
                         ((.-appendEvent store) owner-id "conversation" cid "TurnMarkedUncertain"
                                                #js {:conversationId cid :turnId turn-id :message msg})
                         {:ok true
                          :status 202
                          :conversationId cid
                          :uncertain true
                          :turnId turn-id
                          :message (str "Turn " turn-id " marked uncertain pending completion.")})
                       (let [retrying? (boolean uncertain-id)
                             owner-turn-id (if retrying? uncertain-id (store/new-id "turn"))
                             owner-seq (if retrying?
                                         (.-seq (.get (.prepare tx-db "SELECT seq FROM turns WHERE id = ?") owner-turn-id))
                                         (inc base-seq))
                             asst-turn-id (store/new-id "turn")
                             asst-seq (if retrying? (inc base-seq) (+ base-seq 2))
                             reply (:reply llm-res)
                             tool-act (if (:live llm-res)
                                        #js [#js {:tool "workspace.read" :status "completed" :summary "Read private workspace state"}
                                             #js {:tool (str "pi-ai:" (:provider llm-res)) :status "completed" :summary (str "Generated reply via " (:model llm-res))}]
                                        #js [#js {:tool "workspace.read" :status "completed" :summary "Read private workspace state"}])
                             owner-turn-obj #js {:id owner-turn-id :seq owner-seq :author "owner" :modality "text" :message msg :createdAt ts}
                             asst-turn-obj #js {:id asst-turn-id :seq asst-seq :author "assistant" :modality "text" :message reply :toolActivity tool-act :createdAt ts}]
                         (if retrying?
                           (do
                             (.run (.prepare tx-db "UPDATE turns SET uncertain = 0 WHERE id = ? AND owner_id = ?") owner-turn-id owner-id)
                             (.run (.prepare tx-db "UPDATE conversations SET uncertain_turn_id = NULL, updated_at = ? WHERE id = ? AND owner_id = ?") ts cid owner-id))
                           (.run (.prepare tx-db "INSERT INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, 'owner', 'text', ?, NULL, 0, 0, ?)")
                                 owner-turn-id cid owner-id owner-seq msg ts))
                         (.run (.prepare tx-db "INSERT INTO turns (id, conversation_id, owner_id, seq, author, modality, message, tool_activity, uncertain, aborted, created_at) VALUES (?, ?, ?, ?, 'assistant', 'text', ?, ?, 0, 0, ?)")
                               asst-turn-id cid owner-id asst-seq reply (js/JSON.stringify tool-act) ts)
                         (.run (.prepare tx-db "UPDATE conversations SET updated_at = ? WHERE id = ? AND owner_id = ?") ts cid owner-id)
                         ((.-appendEvent store) owner-id "conversation" cid "TurnRecorded"
                                                #js {:conversationId cid
                                                     :modality "text"
                                                     :ownerTurn (when-not retrying? owner-turn-obj)
                                                     :assistantTurn asst-turn-obj})
                         (let [trows (.all (.prepare tx-db "SELECT * FROM turns WHERE conversation_id = ? AND owner_id = ? ORDER BY seq ASC") cid owner-id)
                               turns (.map trows row->turn)]
                           {:ok true
                            :status 201
                            :conversationId cid
                            :turn {:turnId owner-turn-id :seq owner-seq :author "owner" :modality "text" :message msg :createdAt ts}
                            :assistantTurn {:turnId asst-turn-id :seq asst-seq :author "assistant" :modality "text" :message reply :toolActivity tool-act :createdAt ts}
                            :turns turns
                            :message (str "Recorded turn in conversation " cid ".")}))))))))))))))

(defn abort-turn [store owner-id conversation-id turn-id]
  (let [cid (.trim (str (or conversation-id "")))
        tid (.trim (str (or turn-id "")))
        conv (.get (.prepare (.-db store) "SELECT * FROM conversations WHERE id = ? AND owner_id = ?") cid owner-id)]
    (if-not conv
      {:ok false :status 404 :error "UnknownConversation" :message (str "Conversation " cid " was not found for this owner.")}
      (let [turn (.get (.prepare (.-db store) "SELECT * FROM turns WHERE id = ? AND conversation_id = ? AND owner_id = ?") tid cid owner-id)]
        (if-not turn
          {:ok false :status 404 :error "UnknownTurn" :message (str "Turn " tid " was not found.")}
          ((.-withTx store)
           (fn [tx-db]
             (let [ts (store/now-iso)]
               (.run (.prepare tx-db "UPDATE turns SET uncertain = 0, aborted = 1 WHERE id = ? AND owner_id = ?") tid owner-id)
               (.run (.prepare tx-db "UPDATE conversations SET uncertain_turn_id = NULL, updated_at = ? WHERE id = ? AND owner_id = ?") ts cid owner-id)
               ((.-appendEvent store) owner-id "conversation" cid "TurnAborted"
                                      #js {:conversationId cid :turnId tid})
               {:ok true :status 200 :conversationId cid :turnId tid :message (str "Aborted turn " tid ".")}))))))))

(defn compact-context [store owner-id conversation-id command-id opts]
  (let [cid (.trim (str (or conversation-id "")))
        cmd-id (let [c (.trim (str (or command-id "")))]
                 (if (= c "") (store/new-id "cmp") c))
        options (or opts #js {})
        conv (.get (.prepare (.-db store) "SELECT * FROM conversations WHERE id = ? AND owner_id = ?") cid owner-id)]
    (if-not conv
      {:ok false :status 404 :error "UnknownConversation" :message (str "Conversation " cid " was not found for this owner.")}
      (let [existing (.get (.prepare (.-db store) "SELECT * FROM compaction_commands WHERE owner_id = ? AND conversation_id = ? AND command_id = ?") owner-id cid cmd-id)]
        (if existing
          {:ok (not= (.-status existing) "held")
           :status (if (= (.-status existing) "held") 409 200)
           :conversationId cid
           :commandId cmd-id
           :compactionStatus (.-status existing)
           :held (= (.-status existing) "held")
           :summary (.-summary existing)
           :reused true
           :message (if (= (.-status existing) "held")
                      (str "Compaction " cmd-id " is held pending owner acknowledgement.")
                      (str "Compaction " cmd-id " already completed."))}
          (if (= (.-compaction_held conv) 1)
            {:ok false
             :status 409
             :error "CompactionHeld"
             :message "Context compaction is currently held. Acknowledge the hold before compacting again."}
            ((.-withTx store)
             (fn [tx-db]
               (let [ts (store/now-iso)]
                 (if (= (.-interrupted options) true)
                   (do
                     (.run (.prepare tx-db "INSERT INTO compaction_commands (owner_id, conversation_id, command_id, status, summary, created_at) VALUES (?, ?, ?, 'held', NULL, ?)")
                           owner-id cid cmd-id ts)
                     (.run (.prepare tx-db "UPDATE conversations SET compaction_held = 1, compaction_command_id = ?, compaction_reason = 'service-restarted', updated_at = ? WHERE id = ? AND owner_id = ?")
                           cmd-id ts cid owner-id)
                     ((.-appendEvent store) owner-id "conversation" cid "ContextCompactionHeld"
                                            #js {:conversationId cid :commandId cmd-id :reason "service-restarted"})
                     {:ok true :status 202 :conversationId cid :commandId cmd-id :held true :reason "service-restarted"
                      :message "Context compaction interrupted and placed in held state."})
                   (let [tcount (.-cnt (.get (.prepare tx-db "SELECT COUNT(*) AS cnt FROM turns WHERE conversation_id = ? AND owner_id = ?") cid owner-id))
                         summary (str "Compacted " tcount " turns in conversation " cid " at " ts)]
                     (.run (.prepare tx-db "INSERT INTO compaction_commands (owner_id, conversation_id, command_id, status, summary, created_at) VALUES (?, ?, ?, 'completed', ?, ?)")
                           owner-id cid cmd-id summary ts)
                     (.run (.prepare tx-db "UPDATE conversations SET compaction_held = 0, compaction_summary = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
                           summary ts cid owner-id)
                     ((.-appendEvent store) owner-id "conversation" cid "ContextCompacted"
                                            #js {:conversationId cid :commandId cmd-id :summary summary})
                     {:ok true :status 200 :conversationId cid :commandId cmd-id :held false :summary summary
                      :message (str "Compacted conversation " cid ".")})))))))))))

(defn acknowledge-compaction-hold [store owner-id conversation-id command-id]
  (let [cid (.trim (str (or conversation-id "")))
        conv (.get (.prepare (.-db store) "SELECT * FROM conversations WHERE id = ? AND owner_id = ?") cid owner-id)]
    (if-not conv
      {:ok false :status 404 :error "UnknownConversation" :message (str "Conversation " cid " was not found for this owner.")}
      (let [cmd-id (let [c (.trim (str (or command-id "")))]
                     (if (not= c "") c (or (.-compaction_command_id conv) "latest")))]
        ((.-withTx store)
         (fn [tx-db]
           (let [ts (store/now-iso)]
             (.run (.prepare tx-db "UPDATE compaction_commands SET status = 'cleared' WHERE owner_id = ? AND conversation_id = ? AND command_id = ?")
                   owner-id cid cmd-id)
             (.run (.prepare tx-db "UPDATE conversations SET compaction_held = 0, compaction_command_id = NULL, compaction_reason = NULL, updated_at = ? WHERE id = ? AND owner_id = ?")
                   ts cid owner-id)
             ((.-appendEvent store) owner-id "conversation" cid "CompactionHoldCleared"
                                    #js {:conversationId cid :commandId cmd-id})
             {:ok true :status 200 :conversationId cid :commandId cmd-id :held false
              :message (str "Cleared compaction hold on conversation " cid ".")})))))))
