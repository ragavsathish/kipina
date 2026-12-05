(ns kipina.decider-test
  (:require [clojure.test :refer [deftest is testing]]
            [kipina.decider :as d]
            [kipina.grain :as grain]))

(defn- given-events [evts]
  (d/replay-events evts))

(deftest discovery-ur01-conversations-and-recovery
  (testing "@01-001-unauth: Unauthenticated StartConversation refused"
    (let [res (d/decide (given-events []) {:type :StartConversation :owner_id "" :conversation_id "c1" :title "Sneak"})]
      (is (false? (:ok res)))
      (is (= "Unauthenticated" (:code res)))))

  (testing "@01-003-start-and-turn & @01-002-cross-owner-turn"
    (let [st (given-events [{:type :ConversationStarted :conversation_id "conv-1" :owner_id "alice" :title "Release prep"}])
          ok-res (d/decide st {:type :SubmitTurn :owner_id "alice" :conversation_id "conv-1" :message "Summarize today's open tasks"})
          bob-res (d/decide st {:type :SubmitTurn :owner_id "bob" :conversation_id "conv-1" :message "Intrusion"})]
      (is (:ok ok-res))
      (is (= :TurnRecorded (:type (first (:events ok-res)))))
      (is (false? (:ok bob-res)))
      (is (= "UnknownConversation" (:code bob-res)))))

  (testing "@04-uncertain-turn-blocks-new-message & abort clears gate"
    (let [st (given-events [{:type :ConversationStarted :conversation_id "conv-1" :owner_id "alice" :title "Recovery"}
                            {:type :TurnMarkedUncertain :conversation_id "conv-1" :owner_id "alice" :turn_id "t-1" :message "Retry me"}])
          blocked (d/decide st {:type :SubmitTurn :owner_id "alice" :conversation_id "conv-1" :message "Different message"})
          aborted (d/decide st {:type :AbortTurn :owner_id "alice" :conversation_id "conv-1" :turn_id "t-1"})
          st2 (d/replay-events (into [{:type :ConversationStarted :conversation_id "conv-1" :owner_id "alice" :title "Recovery"}
                                      {:type :TurnMarkedUncertain :conversation_id "conv-1" :owner_id "alice" :turn_id "t-1" :message "Retry me"}]
                                     (:events aborted)))
          after-abort (d/decide st2 {:type :SubmitTurn :owner_id "alice" :conversation_id "conv-1" :message "Different message"})]
      (is (false? (:ok blocked)))
      (is (= "PendingTurnUnresolved" (:code blocked)))
      (is (= :TurnAborted (:type (first (:events aborted)))))
      (is (:ok after-abort))))

  (testing "@04-screen1-compaction-hold & hold exit"
    (let [st (given-events [{:type :ConversationStarted :conversation_id "conv-1" :owner_id "alice" :title "Deep dive"}])
          held (d/decide st {:type :CompactContext :owner_id "alice" :conversation_id "conv-1" :command_id "cmp-1" :interrupted true})
          st2 (reduce d/evolve st (:events held))
          cleared (d/decide st2 {:type :AcknowledgeCompactionHold :owner_id "alice" :conversation_id "conv-1" :command_id "cmp-1"})]
      (is (= :ContextCompactionHeld (:type (first (:events held)))))
      (is (= :CompactionHoldCleared (:type (first (:events cleared))))))))

(deftest discovery-ur02-voice-and-barge-in
  (testing "Explicit voice start, spoken turn, barge-in keeping :listening, and stop refusal"
    (let [e0 [{:type :ConversationStarted :conversation_id "conv-1" :owner_id "alice" :title "Standup"}]
          r1 (d/decide (given-events e0) {:type :StartVoiceSession :owner_id "alice" :conversation_id "conv-1" :voice_session_id "vs-1"})
          s1 (reduce d/evolve (given-events e0) (:events r1))
          r2 (d/decide s1 {:type :SubmitSpokenTurn :owner_id "alice" :voice_session_id "vs-1" :transcript "Draft release checklist"})
          s2 (reduce d/evolve s1 (:events r2))
          r3 (d/decide s2 {:type :InterruptVoice :owner_id "alice" :voice_session_id "vs-1"})
          s3 (reduce d/evolve s2 (:events r3))
          r4 (d/decide s3 {:type :SubmitSpokenTurn :owner_id "alice" :voice_session_id "vs-1" :transcript "Continue after barge-in"})
          r5 (d/decide s3 {:type :StopVoiceSession :owner_id "alice" :voice_session_id "vs-1" :reason "owner-stop"})
          s5 (reduce d/evolve s3 (:events r5))
          r6 (d/decide s5 {:type :SubmitSpokenTurn :owner_id "alice" :voice_session_id "vs-1" :transcript "Too late"})]
      (is (= "listening" (get-in s1 [:voice-sessions "vs-1" :state])))
      (is (= :SpokenTurnRecorded (:type (first (:events r2)))))
      (is (= :VoiceTurnInterrupted (:type (first (:events r3)))))
      (is (= "listening" (get-in s3 [:voice-sessions "vs-1" :state])))
      (is (:ok r4))
      (is (= "stopped" (get-in s5 [:voice-sessions "vs-1" :state])))
      (is (= "VoiceSessionStopped" (:code r6))))))

(deftest discovery-ur03-and-ur04-modality-and-tasks
  (testing "Modality transformation and collaborative canvas edit"
    (let [st (given-events [{:type :ConversationStarted :conversation_id "conv-1" :owner_id "alice" :title "PR Review"}])
          r1 (d/decide st {:type :TransformModality :owner_id "alice" :conversation_id "conv-1" :modality "slides" :source_ref "pr-42"})
          r2 (d/decide st {:type :SubmitCanvasEdit :owner_id "alice" :conversation_id "conv-1" :summary "Split voice transport"})]
      (is (= :ModalityTransformed (:type (first (:events r1)))))
      (is (= :CanvasEditRecorded (:type (first (:events r2)))))))

  (testing "Idempotent task admit, canonical reuse, conflict refusal, atomic route replace, terminal cancel refusal, trace"
    (let [r1 (d/decide (given-events []) {:type :AdmitTask :owner_id "alice" :request_id "req-1" :workspace "main" :instruction "Check release notes" :task_id "task-1"})
          s1 (given-events (:events r1))
          r2 (d/decide s1 {:type :AdmitTask :owner_id "alice" :request_id "req-1" :workspace " main " :instruction "  Check release notes  "})
          r3 (d/decide s1 {:type :AdmitTask :owner_id "alice" :request_id "req-1" :workspace "main" :instruction "Deploy to staging"})
          s2 (given-events [{:type :TaskAdmitted :task_id "t1" :owner_id "alice" :request_id "r1" :workspace "kipina" :instruction "First"}
                            {:type :TaskAdmitted :task_id "t2" :owner_id "alice" :request_id "r2" :workspace "kipina" :instruction "Second"}
                            {:type :TaskRoutingAttached :owner_id "alice" :task_id "t1"}])
          r4 (d/decide s2 {:type :AttachTaskRouting :owner_id "alice" :task_id "t2"})
          s3 (given-events [{:type :TaskAdmitted :task_id "t1" :owner_id "alice" :request_id "r1" :workspace "kipina" :instruction "Verify"}
                            {:type :TaskCompleted :owner_id "alice" :task_id "t1" :summary "done"}])
          r5 (d/decide s3 {:type :CancelTask :owner_id "alice" :task_id "t1"})
          r6 (d/decide s3 {:type :RecordAgentActionTrace :owner_id "alice" :task_id "t1" :summary "Opened staging checkout"})]
      (is (= :TaskAdmitted (:type (first (:events r1)))))
      (is (= :TaskReused (:type (first (:events r2)))))
      (is (false? (:ok r3)))
      (is (= :TaskConflictRefused (:type (first (:events r3)))))
      (is (= [:TaskRoutingDetached :TaskRoutingAttached] (mapv :type (:events r4))))
      (is (= "TaskAlreadyTerminal" (:code r5)))
      (is (= :AgentActionTraceRecorded (:type (first (:events r6))))))))

(deftest discovery-ur05-06-07-09-knowledge-and-diagnostics
  (testing "Knowledge capture, evidence edit, approve, cross-owner refuse, re-review refuse, supersede, attribution"
    (let [r1 (d/decide (given-events []) {:type :CaptureNote :owner_id "alice" :note_id "n1" :title "Labels" :summary "Review first"})
          s1 (given-events (:events r1))
          r2 (d/decide s1 {:type :CorrectNoteEvidence :owner_id "alice" :note_id "n1" :quote "Use reviewed labels"})
          r3 (d/decide s1 {:type :ApproveNote :owner_id "bob" :note_id "n1"})
          r4 (d/decide s1 {:type :ApproveNote :owner_id "alice" :note_id "n1"})
          s2 (reduce d/evolve s1 (:events r4))
          r5 (d/decide s2 {:type :RejectNote :owner_id "alice" :note_id "n1"})
          r6 (d/decide s2 {:type :SupersedeNote :owner_id "alice" :note_id "n1" :new_note_id "n2" :title "Updated" :summary "New rule" :auto_confirm false})
          r7 (d/decide s2 {:type :AttributeNoteSource :owner_id "alice" :note_id "n1" :person "Chad Fowler" :source "Phoenix Architecture" :url "https://youtube.com/watch?v=phoenix"})]
      (is (= :KnowledgeNoteCaptured (:type (first (:events r1)))))
      (is (= :KnowledgeNoteEvidenceCorrected (:type (first (:events r2)))))
      (is (= "UnknownNote" (:code r3)))
      (is (= :KnowledgeNoteConfirmed (:type (first (:events r4)))))
      (is (= "NoteAlreadyReviewed" (:code r5)))
      (is (= [:KnowledgeNoteSuperseded :KnowledgeNoteCaptured] (mapv :type (:events r6))))
      (is (= :NoteAttributionRecorded (:type (first (:events r7)))))))

  (testing "6th voice session stop evicts oldest diagnostic (UR-09)"
    (let [evts (into [{:type :ConversationStarted :conversation_id "c1" :owner_id "alice" :title "Audio"}
                      {:type :VoiceSessionStarted :voice_session_id "vs-6" :conversation_id "c1" :owner_id "alice" :state "listening"}]
                     (for [i (range 1 6)]
                       {:type :AudioDiagnosticRecorded :diag_id (str "d" i) :owner_id "alice" :voice_session_id (str "vs-" i) :filter_mode "voxlock" :dropped_chunks 0}))
          res (d/decide (given-events evts) {:type :StopVoiceSession :owner_id "alice" :voice_session_id "vs-6" :reason "done"})]
      (is (= [:VoiceSessionStopped :AudioDiagnosticRecorded :AudioDiagnosticEvicted]
             (mapv :type (:events res))))
      (is (= "d1" (:diag_id (nth (:events res) 2)))))))

(deftest nfr-06-3-malli-schema-enforcement
  (testing "Invalid command or event payload raises :SchemaViolation"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Schema validation failed"
          (grain/validate-command! {:type :StartConversation :owner_id "" :conversation_id "c1" :title "x"})))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Schema validation failed"
          (grain/validate-event! {:type :TaskAdmitted :task_id "t1"})))))
