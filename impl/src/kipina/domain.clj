(ns kipina.domain
  "Core domain rules for Kipinä Slice 01 (01-owner-session-task-core).
   Enforces all 5 Allium @guarantees:
     - AuthenticatedOwnerOnly (@item-01-001)
     - StrictOwnerIsolation (@item-01-002)
     - DurableOrderedConversations (@item-01-003, @item-01-004)
     - IdempotentTaskAdmission (@item-01-005..@item-01-007)
     - UsableConflictRefusal (@item-01-008)"
  (:require [clojure.string :as str]
            [kipina.store :as store]))

(defn normalize-owner [s]
  (some-> s str str/trim str/lower-case not-empty))

(defn authenticate
  "Verify Bearer token against configured token->owner map.
   Caller-supplied X-Owner headers are never trusted as authority."
  [token-map auth-header]
  (when (and (string? auth-header) (str/starts-with? auth-header "Bearer "))
    (let [tok (str/trim (subs auth-header 7))]
      (some-> (get token-map tok) normalize-owner))))

(defn authenticate-request
  "Authenticate via Bearer token or, when trust-tailscale? is enabled (loopback
   behind Tailscale Serve), via the Tailscale-User-Login header.
   Arbitrary X-Owner headers are never trusted."
  [token-map trust-tailscale? headers]
  (or (authenticate token-map (get headers "authorization"))
      (when trust-tailscale?
        (some-> (get headers "tailscale-user-login") normalize-owner))))

(defn read-workspace [st owner]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to view this workspace."}}
    {:status 200
     :body {:ok true
            :owner owner
            :message "Workspace loaded."
            :conversations (store/list-conversations st owner)
            :tasks (store/list-tasks st owner)}}))

(defn start-conversation [st owner {:keys [title]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to start a conversation."}}
    (let [clean-title (or (some-> title str str/trim not-empty) "Untitled conversation")
          conv (store/create-conversation! st owner clean-title)]
      {:status 201
       :body {:ok true
              :conversation conv
              :conversationId (:id conv)
              :message (str "Started conversation " (:id conv) ".")}})))

(defn submit-turn [st owner conv-id {:keys [message]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to send a turn."}}
    (let [msg (some-> message str str/trim)]
      (if (str/blank? msg)
        {:status 400
         :body {:ok false :error "EmptyMessage"
                :message "Enter a nonempty message before sending."}}
        (let [conv (store/get-conversation st conv-id)]
          (if (or (nil? conv) (not= (:owner_id conv) owner))
            {:status 404
             :body {:ok false :error "UnknownConversation"
                    :message (str "Conversation " conv-id " was not found for this owner.")}}
            (let [reply (str "Recorded for " owner ": " msg)
                  turns (store/append-turn-pair! st owner conv-id msg reply)]
              {:status 201
               :body {:ok true
                      :conversationId conv-id
                      :turns turns
                      :message (str "Recorded turn in conversation " conv-id ".")}})))))))

(defn admit-task [st eligible-workspaces owner {:keys [requestId workspace instruction]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to admit a task."}}
    (let [req-id (some-> requestId str str/trim)
          ws (some-> workspace str str/trim)
          instr (some-> instruction str str/trim)]
      (cond
        (str/blank? req-id)
        {:status 400
         :body {:ok false :error "MissingRequestId"
                :message "Provide a stable request ID (for example, req-1) to admit a task."}}

        (str/blank? instr)
        {:status 400
         :body {:ok false :error "EmptyInstruction"
                :message "Provide a nonempty instruction for the task."}}

        (not (contains? eligible-workspaces ws))
        {:status 400
         :body {:ok false :error "IneligibleWorkspace"
                :message (str "Workspace " ws " is not eligible for task admission. Eligible workspaces: "
                              (str/join ", " (sort eligible-workspaces)) ".")}}

        :else
        (let [{:keys [status task]} (store/admit-task-atomic! st owner req-id ws instr)]
          (case status
            :created
            {:status 201
             :body {:ok true :reused false :task task :taskId (:id task)
                    :message (str "Accepted task " (:id task) " for workspace " ws ".")}}
            :reused
            {:status 200
             :body {:ok true :reused true :task task :taskId (:id task)
                    :message (str "Accepted task " (:id task) " for workspace " ws ".")}}
            :conflict
            {:status 409
             :body {:ok false :error "ConflictingRequestId"
                    :message (str "Request ID " req-id
                                  " was already used with different input. Submit a fresh request ID for new work.")}}))))))

(defn read-task [st owner task-id]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to inspect tasks."}}
    (let [t (store/get-task st task-id)]
      (if (or (nil? t) (not= (:owner_id t) owner))
        {:status 404
         :body {:ok false :error "NotFound"
                :message (str "Task " task-id " was not found for this owner.")}}
        {:status 200
         :body {:ok true :task t}}))))

(defn start-voice-session [st owner conv-id]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to start a voice session."}}
    (let [conv (store/get-conversation st conv-id)]
      (if (or (nil? conv) (not= (:owner_id conv) owner))
        {:status 404
         :body {:ok false :error "UnknownConversation"
                :message (str "Conversation " conv-id " was not found for this owner.")}}
        (let [vs (store/create-voice-session! st owner conv-id)]
          {:status 201
           :body {:ok true
                  :voiceSession vs
                  :voiceSessionId (:id vs)
                  :conversationId conv-id
                  :message (str "Voice session " (:id vs) " listening on " conv-id ".")}})))))

(defn submit-spoken-turn [st owner vs-id {:keys [transcript]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to send a spoken turn."}}
    (let [text (some-> transcript str str/trim)]
      (if (str/blank? text)
        {:status 400
         :body {:ok false :error "EmptyTranscript"
                :message "Speak or enter a nonempty transcript before sending."}}
        (let [vs (store/get-voice-session st vs-id)]
          (cond
            (or (nil? vs) (not= (:owner_id vs) owner))
            {:status 404
             :body {:ok false :error "UnknownVoiceSession"
                    :message (str "Voice session " vs-id " was not found for this owner.")}}

            (= "stopped" (:state vs))
            {:status 409
             :body {:ok false :error "VoiceSessionStopped"
                    :message (str "Voice session " vs-id " is stopped. Start a new voice session to continue.")}}

            :else
            (let [conv-id (:conversation_id vs)
                  reply (str "Heard (" owner "): " text)
                  turns (store/append-turn-pair! st owner conv-id text reply "voice")]
              {:status 201
               :body {:ok true
                      :voiceSessionId vs-id
                      :conversationId conv-id
                      :turns turns
                      :message (str "Recorded spoken turn in conversation " conv-id ".")}})))))))

(defn stop-voice-session [st owner vs-id {:keys [reason]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to stop a voice session."}}
    (let [vs (store/get-voice-session st vs-id)]
      (if (or (nil? vs) (not= (:owner_id vs) owner))
        {:status 404
         :body {:ok false :error "UnknownVoiceSession"
                :message (str "Voice session " vs-id " was not found for this owner.")}}
        (let [clean-reason (or (some-> reason str str/trim not-empty) "owner-stop")
              stopped (store/stop-voice-session! st vs-id clean-reason)]
          {:status 200
           :body {:ok true
                  :voiceSession stopped
                  :voiceSessionId vs-id
                  :message (str "Stopped voice session " vs-id ".")}})))))

(defn- parse-topics [raw]
  (cond
    (sequential? raw) (->> raw (map #(some-> % str str/trim)) (remove str/blank?) distinct vec)
    (string? raw) (->> (str/split raw #",") (map str/trim) (remove str/blank?) distinct vec)
    :else []))

(defn capture-note [st owner {:keys [title summary topics conversationId]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to capture knowledge notes."}}
    (let [t (some-> title str str/trim)
          s (some-> summary str str/trim)
          cid (some-> conversationId str str/trim not-empty)]
      (cond
        (or (str/blank? t) (str/blank? s))
        {:status 400
         :body {:ok false :error "EmptyNote"
                :message "Provide a nonempty title and summary to capture a knowledge note."}}

        (and cid (let [c (store/get-conversation st cid)]
                   (or (nil? c) (not= (:owner_id c) owner))))
        {:status 404
         :body {:ok false :error "UnknownConversation"
                :message (str "Conversation " cid " was not found for this owner.")}}

        :else
        (let [note (store/create-note! st owner t s (parse-topics topics) cid)]
          {:status 201
           :body {:ok true
                  :note note
                  :noteId (:id note)
                  :message (str "Captured proposed note " (:id note) ".")}})))))

(defn- review-note [st owner note-id new-status verb]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to review knowledge notes."}}
    (let [note (store/get-note st note-id)]
      (if (or (nil? note) (not= (:owner_id note) owner))
        {:status 404
         :body {:ok false :error "UnknownNote"
                :message (str "Knowledge note " note-id " was not found for this owner.")}}
        (let [updated (store/set-note-status! st note-id new-status)]
          {:status 200
           :body {:ok true
                  :note updated
                  :noteId note-id
                  :message (str verb " note " note-id ".")}})))))

(defn approve-note [st owner note-id]
  (review-note st owner note-id "confirmed" "Confirmed"))

(defn reject-note [st owner note-id]
  (review-note st owner note-id "rejected" "Rejected"))

(defn search-knowledge [st owner {:keys [q topic status person includeSuperseded]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to search knowledge notes."}}
    (let [all-notes (store/list-notes st owner)
          inc-sup? (= "true" (some-> includeSuperseded str str/trim str/lower-case))
          ql (some-> q str str/trim not-empty str/lower-case)
          tl (some-> topic str str/trim not-empty str/lower-case)
          sl (some-> status str str/trim not-empty str/lower-case)
          pl (some-> person str str/trim not-empty str/lower-case)
          visible (if inc-sup? all-notes (vec (remove :valid_to all-notes)))
          topic-counts (frequencies (mapcat :topics visible))
          matched (vec
                   (filter
                    (fn [n]
                      (and (or (nil? sl) (= sl (str/lower-case (:status n))))
                           (or (nil? tl) (some #(= tl (str/lower-case %)) (:topics n)))
                           (or (nil? pl) (some #(= pl (str/lower-case (or (:person %) ""))) (:attributions n)))
                           (or (nil? ql)
                               (str/includes? (str/lower-case (:title n)) ql)
                               (str/includes? (str/lower-case (:summary n)) ql)
                               (some #(str/includes? (str/lower-case %) ql) (:topics n))
                               (some #(str/includes? (str/lower-case (or (:person %) "")) ql) (:attributions n)))))
                    visible))]
      {:status 200
       :body {:ok true
              :owner owner
              :notes matched
              :topics topic-counts
              :total (count visible)
              :message "Loaded personal knowledge notes."}})))

(defn supersede-note [st owner note-id {:keys [title summary topics]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to supersede knowledge notes."}}
    (let [t (some-> title str str/trim)
          s (some-> summary str str/trim)
          existing (store/get-note st note-id)]
      (cond
        (or (nil? existing) (not= (:owner_id existing) owner))
        {:status 404
         :body {:ok false :error "UnknownNote"
                :message (str "Knowledge note " note-id " was not found for this owner.")}}

        (not= "confirmed" (:status existing))
        {:status 409
         :body {:ok false :error "NoteNotConfirmed"
                :message "Only confirmed notes can be superseded."}}

        (or (str/blank? t) (str/blank? s))
        {:status 400
         :body {:ok false :error "EmptyNote"
                :message "Provide a nonempty title and summary to supersede a knowledge note."}}

        :else
        (let [merged-topics (if (seq (parse-topics topics)) (parse-topics topics) (:topics existing))
              {:keys [prior note]} (store/supersede-note! st owner note-id t s merged-topics)]
          {:status 201
           :body {:ok true
                  :prior prior
                  :note note
                  :newNoteId (:id note)
                  :message (str "Superseded note " note-id " with " (:id note) ".")}})))))

(defn- valid-url? [u]
  (boolean (and (string? u) (re-matches #"^https?://\S+$" u))))

(defn attribute-note-source [st owner note-id {:keys [person avatarUrl source conference url]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to credit sources."}}
    (let [p (some-> person str str/trim)
          s (some-> source str str/trim)
          u (some-> url str str/trim)
          av (some-> avatarUrl str str/trim not-empty)
          conf (some-> conference str str/trim not-empty)
          existing (store/get-note st note-id)]
      (cond
        (or (nil? existing) (not= (:owner_id existing) owner))
        {:status 404
         :body {:ok false :error "UnknownNote"
                :message (str "Knowledge note " note-id " was not found for this owner.")}}

        (or (str/blank? p) (str/blank? s) (not (valid-url? u)))
        {:status 400
         :body {:ok false :error "InvalidSource"
                :message "Provide a person name, source title, and valid external link."}}

        :else
        (let [updated (store/attribute-note-source! st owner note-id
                                                    {:person p :avatar-url av :source s
                                                     :conference conf :url u})]
          {:status 201
           :body {:ok true
                  :note updated
                  :noteId note-id
                  :message (str "Credited " p " on note " note-id ".")}})))))

(defn read-catch-up-briefing [st owner {:keys [since]}]
  (if-not owner
    {:status 401
     :body {:ok false :error "Unauthenticated"
            :message "Sign in as the workspace owner to read your catch-up briefing."}}
    (let [clean-since (some-> since str str/trim not-empty)
          convs (store/list-conversations st owner)
          tasks (store/list-tasks st owner)
          notes (store/list-notes st owner)
          events (store/list-domain-events st owner clean-since)
          confirmed (vec (filter #(and (= "confirmed" (:status %)) (nil? (:valid_to %))) notes))
          superseded (vec (filter :valid_to notes))
          attributions (->> notes (mapcat :attributions) distinct vec)]
      {:status 200
       :body {:ok true
              :owner owner
              :since clean-since
              :conversations convs
              :tasks tasks
              :confirmedNotes confirmed
              :supersededNotes superseded
              :attributions attributions
              :events events
              :message "Loaded catch-up briefing."}})))
