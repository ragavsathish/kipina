(ns kipina.service.conversation
  "Conversation & Context Bounded Context (C3 Component: service/conversation)."
  (:require [clojure.string :as str]
            [kipina.db :as db]
            [kipina.decider :as decider]
            [kipina.grain :as grain]))

(defn- format-turn [t]
  {:id (:id t)
   :conversationId (:conversation_id t)
   :author (:author t)
   :modality (:modality t)
   :message (:message t)
   :toolName (:tool_name t)
   :status (:status t)
   :createdAt (:created_at t)})

(defn- format-conv [c turns]
  {:id (:id c)
   :ownerId (:owner_id c)
   :title (:title c)
   :pendingUncertainTurnId (:pending_uncertain_turn_id c)
   :compactionHeldCmdId (:compaction_held_cmd_id c)
   :compactionHeldReason (:compaction_held_reason c)
   :turns (mapv format-turn turns)
   :turnCount (count turns)
   :createdAt (:created_at c)
   :updatedAt (:updated_at c)})

(defn list-conversations [ds owner-id]
  (let [convs (db/query ds ["SELECT * FROM conversations WHERE owner_id = ? ORDER BY updated_at DESC, rowid DESC" owner-id])
        turns (db/query ds ["SELECT * FROM turns WHERE owner_id = ? ORDER BY seq ASC" owner-id])
        by-conv (group-by :conversation_id turns)]
    (mapv #(format-conv % (get by-conv (:id %) [])) convs)))

(defn get-conversation [ds owner-id conversation-id]
  (when-let [c (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" conversation-id owner-id])]
    (let [turns (db/query ds ["SELECT * FROM turns WHERE conversation_id = ? AND owner_id = ? ORDER BY seq ASC" conversation-id owner-id])]
      (format-conv c turns))))

(defn start-conversation! [ds owner-id {:keys [title]}]
  (let [cid (str "conv-" (subs (str (random-uuid)) 0 8))
        title-clean (let [t (str/trim (str title))]
                      (if (str/blank? t) "Untitled conversation" t))
        cmd {:type :StartConversation
             :owner_id owner-id
             :conversation_id cid
             :title title-clean}]
    (grain/validate-command! cmd)
    (db/commit-events! ds [{:type :ConversationStarted
                            :conversation_id cid
                            :owner_id owner-id
                            :title title-clean}]
                       {:aggregate-type :conversation :aggregate-id cid})
    (let [conv (get-conversation ds owner-id cid)
          convs (list-conversations ds owner-id)]
      {:ok true
       :status 201
       :conversationId cid
       :conversation conv
       :conversations convs
       :message (str "Started conversation " cid ".")})))

(defn submit-turn! [ds owner-id conversation-id {:keys [message]}]
  (let [cid (str/trim (str conversation-id))
        msg (str (or message ""))
        trimmed (str/trim msg)]
    (grain/validate-command! {:type :SubmitTurn
                              :owner_id owner-id
                              :conversation_id (if (str/blank? cid) "_missing" cid)
                              :message msg})
    (let [conv-row (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
      (cond
        (nil? conv-row)
        {:ok false
         :status 404
         :code "UnknownConversation"
         :error "UnknownConversation"
         :offers ["StartConversation"]
         :message (str "Conversation " cid " was not found for this owner.")}

        (str/blank? trimmed)
        {:ok false
         :status 400
         :code "EmptyMessage"
         :error "EmptyMessage"
         :message "Enter a nonempty message before sending."}

        (and (:pending_uncertain_turn_id conv-row)
             (not= trimmed (str/trim (str (:pending_uncertain_message conv-row)))))
        {:ok false
         :status 409
         :code "PendingTurnUnresolved"
         :error "PendingTurnUnresolved"
         :message "An uncertain turn is awaiting retry or abort on this conversation."}

        :else
        (let [turn-id (str "turn-" (random-uuid))
              reply-id (str "reply-" (random-uuid))
              tasks (db/query ds ["SELECT status FROM tasks WHERE owner_id = ?" owner-id])
              task-count (count tasks)
              ws-summary (when (pos? task-count)
                           (str "You currently have " task-count " task(s) in your workspace."))
              reply-text (decider/bounded-reply "text" trimmed {:workspace-summary ws-summary})
              events (cond-> []
                       (:pending_uncertain_turn_id conv-row)
                       (conj {:type :TurnAborted
                              :conversation_id cid
                              :owner_id owner-id
                              :turn_id (:pending_uncertain_turn_id conv-row)})
                       true
                       (conj {:type :TurnRecorded
                              :turn_id turn-id
                              :conversation_id cid
                              :owner_id owner-id
                              :author "owner"
                              :modality "text"
                              :message trimmed}
                             {:type :TurnRecorded
                              :turn_id reply-id
                              :conversation_id cid
                              :owner_id owner-id
                              :author "assistant"
                              :modality "text"
                              :message reply-text}))]
          (db/commit-events! ds events {:aggregate-type :conversation :aggregate-id cid})
          (let [conv (get-conversation ds owner-id cid)
                convs (list-conversations ds owner-id)]
            {:ok true
             :status 200
             :conversationId cid
             :turn (last (drop-last (:turns conv)))
             :reply (last (:turns conv))
             :turns (:turns conv)
             :conversation conv
             :conversations convs
             :message (str "Recorded turn in conversation " cid ".")}))))))

(defn mark-turn-uncertain! [ds owner-id conversation-id {:keys [turnId message]}]
  (let [cid (str/trim (str conversation-id))
        conv-row (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (if (nil? conv-row)
      {:ok false :status 404 :code "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}
      (let [tid (or turnId (str "uncertain-" (random-uuid)))]
        (db/commit-events! ds [{:type :TurnMarkedUncertain
                                :conversation_id cid
                                :owner_id owner-id
                                :turn_id tid
                                :message (str (or message ""))}]
                           {:aggregate-type :conversation :aggregate-id cid})
        {:ok true :status 200 :conversationId cid :turnId tid
         :conversation (get-conversation ds owner-id cid)}))))

(defn abort-turn! [ds owner-id conversation-id {:keys [turnId]}]
  (let [cid (str/trim (str conversation-id))
        conv-row (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (if (nil? conv-row)
      {:ok false :status 404 :code "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}
      (let [tid (or turnId (:pending_uncertain_turn_id conv-row) "pending")]
        (db/commit-events! ds [{:type :TurnAborted
                                :conversation_id cid
                                :owner_id owner-id
                                :turn_id tid}]
                           {:aggregate-type :conversation :aggregate-id cid})
        {:ok true :status 200 :conversationId cid :turnId tid
         :conversation (get-conversation ds owner-id cid)}))))

(defn compact-context! [ds owner-id conversation-id {:keys [commandId interrupted]}]
  (let [cid (str/trim (str conversation-id))
        cmd-id (str/trim (str (or commandId (str "cmp-" (random-uuid)))))
        conv-row (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (cond
      (nil? conv-row)
      {:ok false :status 404 :code "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}

      :else
      (let [prior (db/query-one ds ["SELECT * FROM compaction_commands WHERE owner_id = ? AND conversation_id = ? AND command_id = ?"
                                    owner-id cid cmd-id])]
        (cond
          prior
          {:ok true :status 200 :reused true :conversationId cid :commandId cmd-id
           :holdState (:status prior) :conversation (get-conversation ds owner-id cid)}

          (:compaction_held_cmd_id conv-row)
          {:ok false :status 409 :code "CompactionHeld"
           :message "Context compaction is held pending owner acknowledgement."}

          (true? interrupted)
          (do
            (db/commit-events! ds [{:type :ContextCompactionHeld
                                    :conversation_id cid
                                    :owner_id owner-id
                                    :command_id cmd-id
                                    :reason "service-restarted"}]
                               {:aggregate-type :conversation :aggregate-id cid})
            {:ok true :status 200 :held true :conversationId cid :commandId cmd-id
             :conversation (get-conversation ds owner-id cid)})

          :else
          (do
            (db/commit-events! ds [{:type :ContextCompacted
                                    :conversation_id cid
                                    :owner_id owner-id
                                    :command_id cmd-id}]
                               {:aggregate-type :conversation :aggregate-id cid})
            {:ok true :status 200 :held false :conversationId cid :commandId cmd-id
             :conversation (get-conversation ds owner-id cid)}))))))

(defn acknowledge-hold! [ds owner-id conversation-id {:keys [commandId]}]
  (let [cid (str/trim (str conversation-id))
        conv-row (db/query-one ds ["SELECT * FROM conversations WHERE id = ? AND owner_id = ?" cid owner-id])]
    (if (nil? conv-row)
      {:ok false :status 404 :code "UnknownConversation"
       :message (str "Conversation " cid " was not found for this owner.")}
      (let [cmd-id (or commandId (:compaction_held_cmd_id conv-row) "hold")]
        (db/commit-events! ds [{:type :CompactionHoldCleared
                                :conversation_id cid
                                :owner_id owner-id
                                :command_id cmd-id}]
                           {:aggregate-type :conversation :aggregate-id cid})
        {:ok true :status 200 :conversationId cid :commandId cmd-id
         :conversation (get-conversation ds owner-id cid)}))))

(defn read-workspace [ds owner-id tasks-fn]
  (let [convs (list-conversations ds owner-id)
        tasks (tasks-fn ds owner-id)
        active-route (some #(when (:routed %) (:id %)) tasks)]
    {:ok true
     :status 200
     :owner owner-id
     :conversations convs
     :activeConversation (first convs)
     :tasks tasks
     :activeRouteTaskId active-route
     :message "Workspace loaded."}))
