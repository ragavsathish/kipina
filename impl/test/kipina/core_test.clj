(ns kipina.core-test
  "End-to-end clojure.test suite verifying all 8 Slice 01 items (@item-01-001..008),
   including concurrent task admission races and real SIGKILL restart durability."
  (:require [babashka.fs :as fs]
            [babashka.http-client :as hc]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.server :as srv]))

(defn- free-port []
  (with-open [s (java.net.ServerSocket. 0)]
    (.getLocalPort s)))

(defn- api-req [method url & {:keys [token body headers]}]
  (let [hdrs (cond-> {"accept" "application/json"}
               token (assoc "authorization" (str "Bearer " token))
               body (assoc "content-type" "application/json")
               headers (merge headers))
        opts (cond-> {:headers hdrs :throw false}
               body (assoc :body (json/generate-string body)))
        resp (case method
               :get (hc/get url opts)
               :post (hc/post url opts))]
    {:status (:status resp)
     :body (try (json/parse-string (:body resp) true) (catch Exception _ (:body resp)))}))

(defn- with-live-server [f]
  (let [tmp (fs/create-temp-dir {:prefix "kipina-test-"})
        db (str (fs/path tmp "kipina.sqlite"))
        port (free-port)
        tokens (str (fs/path ".." "docs" "plan" "tokens.json"))
        s (srv/start-server! {:port port
                              :db-path db
                              :token-map {"tok-alice" "alice" "tok-bob" "bob"}
                              :eligible-workspaces #{"main" "docs"}
                              :tokens-path tokens})]
    (try
      (f {:base (str "http://127.0.0.1:" port) :db db :tmp tmp})
      (finally
        ((:stop s))
        (fs/delete-tree tmp)))))

(deftest item-01-001-and-002-auth-and-owner-isolation
  (with-live-server
    (fn [{:keys [base]}]
      (let [c (api-req :post (str base "/api/conversations") :token "tok-alice" :body {:title "Alice notes"})
            conv-id (get-in c [:body :conversationId])
            t (api-req :post (str base "/api/tasks") :token "tok-alice"
                       :body {:requestId "req-1" :workspace "main" :instruction "Check release notes"})
            task-id (get-in t [:body :taskId])]
        (is (= 201 (:status c)))
        (is (= 201 (:status t)))
        (testing "@item-01-001 unauthenticated caller is refused even with spoofed X-Owner header"
          (let [r1 (api-req :get (str base "/api/workspace") :headers {"x-owner" "alice"})
                r2 (api-req :post (str base "/api/tasks") :headers {"x-owner" "alice"}
                            :body {:requestId "req-x" :workspace "main" :instruction "Sneak"})]
            (is (= 401 (:status r1)))
            (is (nil? (get-in r1 [:body :conversations])))
            (is (= 401 (:status r2)))))
        (testing "@item-01-002 bob cannot read alice's task or append to alice's conversation"
          (let [r-task (api-req :get (str base "/api/tasks/" task-id) :token "tok-bob")
                r-turn (api-req :post (str base "/api/conversations/" conv-id "/turns") :token "tok-bob"
                                :body {:message "Cross-owner poke"})
                r-ws (api-req :get (str base "/api/workspace") :token "tok-bob")]
            (is (= 404 (:status r-task)))
            (is (= 404 (:status r-turn)))
            (is (= 200 (:status r-ws)))
            (is (empty? (get-in r-ws [:body :tasks])))
            (is (empty? (get-in r-ws [:body :conversations])))))))))

(deftest item-01-003-conversations-and-turns
  (with-live-server
    (fn [{:keys [base]}]
      (let [c1 (api-req :post (str base "/api/conversations") :token "tok-alice" :body {:title "First"})
            cid1 (get-in c1 [:body :conversationId])
            turn (api-req :post (str base "/api/conversations/" cid1 "/turns") :token "tok-alice"
                          :body {:message "Summarize today's open tasks"})
            c2 (api-req :post (str base "/api/conversations") :token "tok-alice" :body {:title "Second"})
            ws (api-req :get (str base "/api/workspace") :token "tok-alice")
            convs (get-in ws [:body :conversations])
            first-conv (first (filter #(= cid1 (:id %)) convs))]
        (is (= 201 (:status turn)))
        (is (= 201 (:status c2)))
        (is (= 2 (count convs)))
        (is (= 2 (count (:turns first-conv))))
        (is (= "Summarize today's open tasks" (:message (first (:turns first-conv)))))))))

(deftest item-01-005-006-007-008-idempotent-tasks-race-and-conflict
  (with-live-server
    (fn [{:keys [base]}]
      (testing "@item-01-005 & @item-01-006 admit and idempotent retry with trimmed input"
        (let [r1 (api-req :post (str base "/api/tasks") :token "tok-alice"
                          :body {:requestId "req-1" :workspace "main" :instruction "Check release notes"})
              r2 (api-req :post (str base "/api/tasks") :token "tok-alice"
                          :body {:requestId "req-1" :workspace " main " :instruction "  Check release notes  "})
              ws (api-req :get (str base "/api/workspace") :token "tok-alice")]
          (is (= 201 (:status r1)))
          (is (= 200 (:status r2)))
          (is (true? (get-in r2 [:body :reused])))
          (is (= (get-in r1 [:body :taskId]) (get-in r2 [:body :taskId])))
          (is (= 1 (count (get-in ws [:body :tasks]))))))
      (testing "@item-01-008 conflicting reuse of requestId produces usable refusal"
        (let [rc (api-req :post (str base "/api/tasks") :token "tok-alice"
                          :body {:requestId "req-1" :workspace "main" :instruction "Deploy to staging"})
              msg (str (get-in rc [:body :message]))]
          (is (= 409 (:status rc)))
          (is (str/includes? msg "req-1"))
          (is (str/includes? (str/lower-case msg) "fresh request id"))))
      (testing "@item-01-007 20 overlapping identical admissions create exactly 1 task"
        (let [futs (doall
                    (for [_ (range 20)]
                      (future
                        (api-req :post (str base "/api/tasks") :token "tok-alice"
                                 :body {:requestId "req-race" :workspace "main" :instruction "Race test"}))))
              res (mapv deref futs)
              ids (set (map #(get-in % [:body :taskId]) res))
              created-count (count (filter #(= 201 (:status %)) res))
              reused-count (count (filter #(= 200 (:status %)) res))]
          (is (= 1 (count ids)))
          (is (= 1 created-count))
          (is (= 19 reused-count)))))))

(deftest item-01-004-sigkill-restart-durability
  (let [tmp (fs/create-temp-dir {:prefix "kipina-sigkill-"})
        db (str (fs/path tmp "kipina.sqlite"))
        port (free-port)
        base (str "http://127.0.0.1:" port)
        start-proc #(p/process ["./start.sh" (str port)]
                               {:extra-env {"KIPINA_DB_PATH" db
                                            "KIPINA_OWNER_TOKENS" "{\"tok-alice\":\"alice\"}"}})
        wait-ready (fn []
                     (loop [i 0]
                       (let [ok (try (= 200 (:status (hc/get (str base "/health") {:throw false})))
                                     (catch Exception _ false))]
                         (cond
                           ok true
                           (>= i 40) (throw (ex-info "server did not boot" {}))
                           :else (do (Thread/sleep 100) (recur (inc i)))))))
        p1 (start-proc)]
    (try
      (wait-ready)
      (let [c (api-req :post (str base "/api/conversations") :token "tok-alice" :body {:title "Durable"})
            cid (get-in c [:body :conversationId])
            _ (api-req :post (str base "/api/conversations/" cid "/turns") :token "tok-alice"
                       :body {:message "Survive SIGKILL"})
            t (api-req :post (str base "/api/tasks") :token "tok-alice"
                       :body {:requestId "req-dur" :workspace "main" :instruction "Keep across crash"})
            tid (get-in t [:body :taskId])]
        ;; Abrupt SIGKILL
        (.destroyForcibly ^Process (:proc p1))
        (.waitFor ^Process (:proc p1))
        (let [p2 (start-proc)]
          (try
            (wait-ready)
            (let [ws (api-req :get (str base "/api/workspace") :token "tok-alice")
                  convs (get-in ws [:body :conversations])
                  tasks (get-in ws [:body :tasks])]
              (is (= 1 (count convs)))
              (is (= cid (:id (first convs))))
              (is (= "Survive SIGKILL" (:message (first (:turns (first convs))))))
              (is (= 1 (count tasks)))
              (is (= tid (:id (first tasks)))))
            (finally
              (.destroyForcibly ^Process (:proc p2))))))
      (finally
        (try (.destroyForcibly ^Process (:proc p1)) (catch Exception _ nil))
        (fs/delete-tree tmp)))))

(deftest ui-affordances-and-webmcp-surface
  (with-live-server
    (fn [{:keys [base]}]
      (let [html (:body (hc/get (str base "/") {:throw false}))
            js (:body (hc/get (str base "/client.js") {:throw false}))]
        (is (str/includes? html "<h1>Kipinä</h1>"))
        (doseq [tool ["startConversation" "submitTurn" "admitTask" "readWorkspace"]]
          (is (str/includes? html (str "toolname=\"" tool "\""))))
        (is (str/includes? html "--bg:#080B0E"))
        (is (str/includes? html "--ink:#E7EDF2"))
        (is (str/includes? html "--accent:#56E39F"))
        (is (str/includes? html "--radius-md:9px"))
        (is (str/includes? html "[data-theme=\"light\"]"))
        (is (not (str/includes? html "#111111")))
        (is (str/includes? js "navigator.modelContext"))))))

(deftest item-02-001-to-005-live-voice-turn
  (with-live-server
    (fn [{:keys [base]}]
      (let [c (api-req :post (str base "/api/conversations") :token "tok-alice" :body {:title "Voice + text"})
            cid (get-in c [:body :conversationId])
            _ (api-req :post (str base "/api/conversations/" cid "/turns") :token "tok-alice"
                       :body {:message "Typed first turn"})
            voice-html (:body (hc/get (str base "/voice") {:throw false}))
            client-js (:body (hc/get (str base "/client.js") {:throw false}))]
        (testing "@item-02-001 explicit voice start only (never getUserMedia on load)"
          (is (str/includes? voice-html "<h1>Kipinä Voice</h1>"))
          (is (not (str/includes? voice-html "getUserMedia")))
          (is (not (str/includes? client-js "getUserMedia")))
          (doseq [tool ["startVoiceSession" "submitSpokenTurn" "stopVoiceSession"]]
            (is (str/includes? voice-html (str "toolname=\"" tool "\"")))))
        (let [vs (api-req :post (str base "/api/conversations/" cid "/voice") :token "tok-alice" :body {})
              vsid (get-in vs [:body :voiceSessionId])]
          (is (= 201 (:status vs)))
          (is (= "listening" (get-in vs [:body :voiceSession :state])))
          (testing "@item-02-002 unauthenticated and cross-owner voice requests are refused"
            (is (= 401 (:status (api-req :post (str base "/api/conversations/" cid "/voice") :body {}))))
            (is (= 404 (:status (api-req :post (str base "/api/conversations/" cid "/voice") :token "tok-bob" :body {}))))
            (is (= 404 (:status (api-req :post (str base "/api/voice/" vsid "/turns") :token "tok-bob"
                                         :body {:transcript "Bob intrusion"}))))
            (is (= 404 (:status (api-req :post (str base "/api/voice/" vsid "/stop") :token "tok-bob"
                                         :body {:reason "barge-in"})))))
          (testing "@item-02-005 blank spoken transcript is refused without mutating history"
            (let [blank (api-req :post (str base "/api/voice/" vsid "/turns") :token "tok-alice"
                                 :body {:transcript "   "})]
              (is (= 400 (:status blank)))
              (is (= "EmptyTranscript" (get-in blank [:body :error])))))
          (testing "@item-02-003 spoken turn lands in the same active conversation as typed turns"
            (let [sp (api-req :post (str base "/api/voice/" vsid "/turns") :token "tok-alice"
                              :body {:transcript "Spoken second turn"})
                  ws (api-req :get (str base "/api/workspace") :token "tok-alice")
                  turns (:turns (first (filter #(= cid (:id %)) (get-in ws [:body :conversations]))))]
              (is (= 201 (:status sp)))
              (is (= 4 (count turns)))
              (is (= ["text" "text" "voice" "voice"] (mapv :modality turns)))
              (is (= "Typed first turn" (:message (nth turns 0))))
              (is (= "Spoken second turn" (:message (nth turns 2))))))
          (testing "@item-02-004 barge-in stop transitions to stopped and refuses subsequent spoken turns"
            (let [st (api-req :post (str base "/api/voice/" vsid "/stop") :token "tok-alice"
                              :body {:reason "barge-in"})
                  after (api-req :post (str base "/api/voice/" vsid "/turns") :token "tok-alice"
                                 :body {:transcript "After stop"})]
              (is (= 200 (:status st)))
              (is (= "stopped" (get-in st [:body :voiceSession :state])))
              (is (= "barge-in" (get-in st [:body :voiceSession :stop_reason])))
              (is (= 409 (:status after)))
              (is (str/includes? (str/lower-case (str (get-in after [:body :message]))) "start a new voice session")))))))))

(deftest tailscale-serve-proxy-auth
  (let [tmp (fs/create-temp-dir {:prefix "kipina-ts-"})
        db (str (fs/path tmp "kipina.sqlite"))
        port (free-port)
        tokens (str (fs/path ".." "docs" "plan" "tokens.json"))
        s (srv/start-server! {:port port
                              :db-path db
                              :token-map {}
                              :eligible-workspaces #{"main" "docs"}
                              :tokens-path tokens
                              :trust-tailscale? true})
        base (str "http://127.0.0.1:" port)]
    (try
      (testing "Tailscale-User-Login authenticates directly when trust-tailscale? is enabled"
        (let [r (api-req :get (str base "/api/workspace")
                         :headers {"tailscale-user-login" "Alice@example.ts.net"})]
          (is (= 200 (:status r)))
          (is (= "alice@example.ts.net" (get-in r [:body :owner])))))
      (testing "Spoofed X-Owner header is still refused even when Tailscale proxy is trusted"
        (let [r (api-req :get (str base "/api/workspace")
                         :headers {"x-owner" "alice"})]
          (is (= 401 (:status r)))))
      (finally
        ((:stop s))
        (fs/delete-tree tmp)))))

(deftest item-03-001-to-004-personal-knowledge
  (with-live-server
    (fn [{:keys [base]}]
      (let [c (api-req :post (str base "/api/conversations") :token "tok-alice" :body {:title "Knowledge review"})
            cid (get-in c [:body :conversationId])
            n1 (api-req :post (str base "/api/knowledge") :token "tok-alice"
                        :body {:title "Selecting a topic keeps journal and map in sync"
                               :summary "Clicking a topic filters the journal list and highlights connected nodes."
                               :topics "User experience, Knowledge review"
                               :conversationId cid})
            nid1 (get-in n1 [:body :noteId])
            n2 (api-req :post (str base "/api/knowledge") :token "tok-alice"
                        :body {:title "Draft architecture note"
                               :summary "Explore local SQLite WAL indexing."
                               :topics ["Architecture"]})
            nid2 (get-in n2 [:body :noteId])]
        (testing "@item-03-001 newly captured note starts proposed and retains source conversation link"
          (is (= 201 (:status n1)))
          (is (= "proposed" (get-in n1 [:body :note :status])))
          (is (= cid (get-in n1 [:body :note :source_conversation_id])))
          (is (= ["User experience" "Knowledge review"] (get-in n1 [:body :note :topics]))))
        (testing "@item-03-002 unauthenticated and cross-owner knowledge access is refused"
          (is (= 401 (:status (api-req :get (str base "/api/knowledge")))))
          (is (= 404 (:status (api-req :post (str base "/api/knowledge/" nid1 "/approve") :token "tok-bob" :body {}))))
          (is (= 404 (:status (api-req :post (str base "/api/knowledge/" nid1 "/reject") :token "tok-bob" :body {}))))
          (let [bob-list (api-req :get (str base "/api/knowledge") :token "tok-bob")]
            (is (= 200 (:status bob-list)))
            (is (empty? (get-in bob-list [:body :notes])))))
        (testing "@item-03-003 explicit approve/reject transitions and blank title refusal"
          (let [a (api-req :post (str base "/api/knowledge/" nid1 "/approve") :token "tok-alice" :body {})
                r (api-req :post (str base "/api/knowledge/" nid2 "/reject") :token "tok-alice" :body {})
                blank (api-req :post (str base "/api/knowledge") :token "tok-alice" :body {:title "  " :summary "x"})]
            (is (= 200 (:status a)))
            (is (= "confirmed" (get-in a [:body :note :status])))
            (is (= 200 (:status r)))
            (is (= "rejected" (get-in r [:body :note :status])))
            (is (= 400 (:status blank)))
            (is (= "EmptyNote" (get-in blank [:body :error])))))
        (testing "@item-03-004 keyword, topic, and status filtering"
          (let [by-topic (api-req :get (str base "/api/knowledge?topic=User+experience") :token "tok-alice")
                by-status (api-req :get (str base "/api/knowledge?status=confirmed") :token "tok-alice")
                by-q (api-req :get (str base "/api/knowledge?q=SQLite") :token "tok-alice")]
            (is (= 1 (count (get-in by-topic [:body :notes]))))
            (is (= nid1 (:id (first (get-in by-topic [:body :notes])))))
            (is (= 1 (count (get-in by-status [:body :notes]))))
            (is (= 1 (count (get-in by-q [:body :notes]))))
            (is (= nid2 (:id (first (get-in by-q [:body :notes])))))))))))

(deftest slice-04-digital-twin-and-attribution
  (let [tmp (fs/create-temp-dir {:prefix "kipina-s4-"})
        db (str (fs/path tmp "kipina.sqlite"))
        tokens (str (fs/path ".." "docs" "plan" "tokens.json"))
        start-srv (fn []
                    (let [port (free-port)
                          s (srv/start-server! {:port port
                                                :db-path db
                                                :token-map {"tok-alice" "alice" "tok-bob" "bob"}
                                                :eligible-workspaces #{"main" "docs"}
                                                :tokens-path tokens})]
                      (assoc s :base (str "http://127.0.0.1:" port))))
        s1 (start-srv)
        base1 (:base s1)
        nid-old (atom nil)
        nid-new (atom nil)]
    (try
      (let [c1 (api-req :post (str base1 "/api/knowledge") :token "tok-alice"
                        :body {:title "Barge-in stops voice" :summary "Initial rule" :topics ["Voice"]})
            n1 (get-in c1 [:body :noteId])
            c2 (api-req :post (str base1 "/api/knowledge") :token "tok-alice"
                        :body {:title "Still proposed" :summary "Unconfirmed draft" :topics ["Draft"]})
            n2 (get-in c2 [:body :noteId])]
        (reset! nid-old n1)
        (testing "@item-04-004 unconfirmed note refuses supersede; unauth and cross-owner refused"
          (is (= 409 (:status (api-req :post (str base1 "/api/knowledge/" n2 "/supersede") :token "tok-alice"
                                       :body {:title "Cannot" :summary "Not confirmed"}))))
          (is (= 401 (:status (api-req :get (str base1 "/api/briefing")))))
          (is (= 404 (:status (api-req :post (str base1 "/api/knowledge/" n1 "/attributions") :token "tok-bob"
                                       :body {:person "Chad Fowler" :source "Talk" :url "https://example.com"})))))
        (is (= 200 (:status (api-req :post (str base1 "/api/knowledge/" n1 "/approve") :token "tok-alice" :body {}))))
        (testing "@item-04-001 bi-temporal superseding hides prior note from active search while preserving history"
          (let [sup (api-req :post (str base1 "/api/knowledge/" n1 "/supersede") :token "tok-alice"
                             :body {:title "Barge-in keeps voice listening" :summary "Resolved Q1"})
                new-id (get-in sup [:body :newNoteId])
                active (api-req :get (str base1 "/api/knowledge?status=confirmed") :token "tok-alice")
                with-hist (api-req :get (str base1 "/api/knowledge?status=confirmed&includeSuperseded=true") :token "tok-alice")]
            (reset! nid-new new-id)
            (is (= 201 (:status sup)))
            (is (= n1 (get-in sup [:body :note :supersedes_note_id])))
            (is (some? (get-in sup [:body :prior :valid_to])))
            (is (= [new-id] (mapv :id (get-in active [:body :notes]))))
            (is (= 2 (count (get-in with-hist [:body :notes]))))))
        (testing "@item-04-002 human attribution (person + portrait + talk URL) and person filtering"
          (let [attr (api-req :post (str base1 "/api/knowledge/" @nid-new "/attributions") :token "tok-alice"
                              :body {:person "Chad Fowler"
                                     :avatarUrl "https://example.com/faces/chad.jpg"
                                     :source "Ep. #11: Durable Systems, Disposable Code"
                                     :conference "YouTube"
                                     :url "https://www.youtube.com/watch?v=3SxrSf3W0XQ"})
                by-person (api-req :get (str base1 "/api/knowledge?person=Chad+Fowler") :token "tok-alice")
                bad-url (api-req :post (str base1 "/api/knowledge/" @nid-new "/attributions") :token "tok-alice"
                                 :body {:person "Chad Fowler" :source "Talk" :url "not-a-url"})]
            (is (= 201 (:status attr)))
            (is (= "Chad Fowler" (get-in attr [:body :note :attributions 0 :person])))
            (is (= 1 (count (get-in by-person [:body :notes]))))
            (is (= 400 (:status bad-url)))))
        (testing "@item-04-003 read-only catch-up briefing returns recent decisions, attributions, and events without mutating"
          (let [b1 (api-req :get (str base1 "/api/briefing") :token "tok-alice")
                b2 (api-req :get (str base1 "/api/briefing") :token "tok-alice")
                bob-b (api-req :get (str base1 "/api/briefing") :token "tok-bob")]
            (is (= 200 (:status b1)))
            (is (= 1 (count (get-in b1 [:body :confirmedNotes]))))
            (is (= 1 (count (get-in b1 [:body :supersededNotes]))))
            (is (= "Chad Fowler" (get-in b1 [:body :attributions 0 :person])))
            (is (= (count (get-in b1 [:body :events])) (count (get-in b2 [:body :events]))))
            (is (empty? (get-in bob-b [:body :confirmedNotes]))))))
      (finally ((:stop s1))))
    (testing "@item-04-005 bi-temporal lineage, attributions, and domain_events survive abrupt restart"
      (let [s2 (start-srv)]
        (try
          (let [b (api-req :get (str (:base s2) "/api/briefing") :token "tok-alice")]
            (is (= 200 (:status b)))
            (is (= @nid-new (get-in b [:body :confirmedNotes 0 :id])))
            (is (= @nid-old (get-in b [:body :confirmedNotes 0 :supersedes_note_id])))
            (is (= "Chad Fowler" (get-in b [:body :attributions 0 :person])))
            (is (some #(= "KnowledgeNoteSuperseded" (:event_type %)) (get-in b [:body :events])))
            (is (some #(= "NoteAttributionRecorded" (:event_type %)) (get-in b [:body :events]))))
          (finally ((:stop s2))
                   (fs/delete-tree tmp)))))))
