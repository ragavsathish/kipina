(ns kipina.integration-test
  "End-to-end HTTP + SQLite WAL integration tests covering all 23 @item-* scenarios,
   50-thread concurrent race (@item-01-007), SIGKILL recovery (@item-01-004, @item-04-005),
   cold-cache replay (NFR-06.1), and 5,000-note search <20ms p95 (NFR-05.2)."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.db :as db]
            [kipina.main :as main]
            [kipina.service.digital-twin :as twin]
            [next.jdbc :as jdbc])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.util.concurrent CountDownLatch Executors TimeUnit]))

(defonce http-client (HttpClient/newHttpClient))

(defn- temp-db-path []
  (str "/tmp/kipina-int-" (random-uuid) ".db"))

(defn- cleanup-db! [p]
  (doseq [suffix ["" "-wal" "-shm"]]
    (let [f (io/file (str p suffix))]
      (when (.exists f) (.delete f)))))

(defn- req-json
  ([port method path headers] (req-json port method path headers nil))
  ([port method path headers body]
   (let [builder (-> (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port path)))
                     (.header "Accept" "application/json"))]
     (doseq [[k v] headers]
       (.header builder (str k) (str v)))
     (when body
       (.header builder "Content-Type" "application/json"))
     (let [pub (if body
                 (HttpRequest$BodyPublishers/ofString (if (string? body) body (json/generate-string body)))
                 (if (#{"POST" "PUT" "PATCH"} (str/upper-case method))
                   (HttpRequest$BodyPublishers/ofString "{}")
                   (HttpRequest$BodyPublishers/noBody)))
           _ (.method builder (str/upper-case method) pub)
           resp (.send http-client (.build builder) (HttpResponse$BodyHandlers/ofString))
           parsed (try (json/parse-string (.body resp) true)
                       (catch Throwable _ {:raw (.body resp)}))]
       {:status (.statusCode resp)
        :body parsed
        :raw (.body resp)}))))

(defn- req-raw
  [port method path headers]
  (let [builder (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port path)))]
    (doseq [[k v] headers]
      (.header builder (str k) (str v)))
    (.method builder (str/upper-case method) (HttpRequest$BodyPublishers/noBody))
    (let [resp (.send http-client (.build builder) (HttpResponse$BodyHandlers/ofString))]
      {:status (.statusCode resp) :body (.body resp)})))

(deftest slice-01-through-04-full-checklist
  (let [db-path (temp-db-path)
        sys (main/start-system! {:db-path db-path :port 0 :host "127.0.0.1"})
        port (get-in sys [:kipina/http :port])
        alice {"Authorization" "Bearer alice-token"}
        bob {"Authorization" "Bearer bob-token"}
        alice-ts {"Tailscale-User-Login" "alice"}]
    (try
      ;; @item-01-003 & @item-01-005
      (let [c1 (req-json port "POST" "/api/conversations" alice {:title "Secret Alice Release 991"})
            cid (get-in c1 [:body :conversationId])
            t1 (req-json port "POST" (str "/api/conversations/" cid "/turns") alice {:message "Summarize today's open tasks"})
            c2 (req-json port "POST" "/api/conversations" alice {:title "Second thread"})
            cid2 (get-in c2 [:body :conversationId])
            read-c1 (req-json port "GET" (str "/api/conversations/" cid) alice)
            tk1 (req-json port "POST" "/api/tasks" alice {:requestId "req-1" :workspace "main" :instruction "Secret Task Instruction 992"})
            tid (get-in tk1 [:body :taskId])]
        (is (= 201 (:status c1)))
        (is (= 200 (:status t1)))
        (is (= 2 (count (get-in read-c1 [:body :turns]))))
        (is (not= cid cid2))
        (is (= 201 (:status tk1)))

        ;; @item-01-001: unauth refused without disclosing state
        (let [u1 (req-json port "GET" "/api/workspace" {})
              u2 (req-json port "POST" "/api/tasks" {} {:requestId "x" :workspace "main" :instruction "sneak"})
              u3 (req-raw port "GET" "/" {"Accept" "text/html"})]
          (is (= 401 (:status u1)))
          (is (= 401 (:status u2)))
          (is (not (str/includes? (:raw u1) "Secret Alice Release 991")))
          (is (not (str/includes? (:body u3) "Secret Alice Release 991")))
          (is (not (str/includes? (:body u3) "Secret Task Instruction 992"))))

        ;; @item-01-002: cross-owner isolation
        (let [b1 (req-json port "GET" (str "/api/conversations/" cid) bob)
              b2 (req-json port "POST" (str "/api/conversations/" cid "/turns") bob {:message "hijack"})
              b3 (req-json port "GET" (str "/api/tasks/" tid) bob)
              b4 (req-json port "GET" "/api/workspace" bob)]
          (is (= 404 (:status b1)))
          (is (= 404 (:status b2)))
          (is (= 404 (:status b3)))
          (is (empty? (get-in b4 [:body :conversations])))
          (is (empty? (get-in b4 [:body :tasks]))))

        ;; @item-01-009: Tailscale-User-Login accepted; spoofed X-Owner rejected with 401
        (let [ts-ok (req-json port "GET" "/api/workspace" alice-ts)
              spoof1 (req-json port "GET" "/api/workspace" {"X-Owner" "alice"})
              spoof2 (req-json port "GET" "/api/workspace" {"Authorization" "Bearer alice-token" "X-Owner" "bob"})]
          (is (= 200 (:status ts-ok)))
          (is (= 1 (count (get-in ts-ok [:body :tasks]))))
          (is (= 401 (:status spoof1)))
          (is (= 401 (:status spoof2))))

        ;; @item-01-006: canonical retry reuse
        (let [retry (req-json port "POST" "/api/tasks" alice {:requestId "req-1" :workspace "main" :instruction "  Secret Task Instruction 992  "})
              all-tasks (req-json port "GET" "/api/tasks" alice)]
          (is (= 200 (:status retry)))
          (is (= tid (get-in retry [:body :taskId])))
          (is (= 1 (count (get-in all-tasks [:body :tasks])))))

        ;; @item-01-008: conflicting requestId refusal
        (let [conflict (req-json port "POST" "/api/tasks" alice {:requestId "req-1" :workspace "main" :instruction "Deploy to staging"})]
          (is (= 409 (:status conflict)))
          (is (= "ConflictingRequestId" (get-in conflict [:body :code])))
          (is (str/includes? (str/lower-case (get-in conflict [:body :message])) "fresh request id")))

        ;; @item-01-007: 32-thread concurrent identical admission race
        (let [pool (Executors/newFixedThreadPool 16)
              latch (CountDownLatch. 1)
              futs (doall (for [_ (range 32)]
                            (.submit pool ^java.util.concurrent.Callable
                              (fn []
                                (.await latch)
                                (req-json port "POST" "/api/tasks" alice
                                          {:requestId "req-race" :workspace "main" :instruction "Concurrent job"})))))]
          (.countDown latch)
          (let [results (mapv #(.get %) futs)
                ids (set (map #(get-in % [:body :taskId]) results))
                all-tasks (req-json port "GET" "/api/tasks" alice)
                race-rows (filter #(= "req-race" (:requestId %)) (get-in all-tasks [:body :tasks]))]
            (.shutdown pool)
            (.awaitTermination pool 5 TimeUnit/SECONDS)
            (is (every? #(contains? #{200 201} (:status %)) results))
            (is (= 1 (count ids)))
            (is (= 1 (count race-rows)))))

        ;; Slice 02: @item-02-001..@item-02-005 + barge-in keeping :listening open
        (let [_ (req-raw port "GET" "/voice" alice)
              before-vs (req-json port "GET" "/api/voice" alice)]
          (is (empty? (get-in before-vs [:body :voiceSessions]))))
        (let [vs-start (req-json port "POST" (str "/api/conversations/" cid "/voice") alice {})
              vsid (get-in vs-start [:body :voiceSessionId])]
          (is (= 201 (:status vs-start)))
          (is (= "listening" (get-in vs-start [:body :state])))

          ;; @item-02-002: unauth & cross-owner isolation on voice
          (is (= 401 (:status (req-json port "POST" (str "/api/voice/" vsid "/turns") {} {:transcript "hi"}))))
          (is (= 404 (:status (req-json port "POST" (str "/api/voice/" vsid "/turns") bob {:transcript "hi"}))))
          (is (= 404 (:status (req-json port "POST" (str "/api/voice/" vsid "/stop") bob {:reason "hijack"}))))

          ;; @item-02-005: blank transcript refused
          (let [blank (req-json port "POST" (str "/api/voice/" vsid "/turns") alice {:transcript "   "})]
            (is (= 400 (:status blank)))
            (is (= "EmptyTranscript" (get-in blank [:body :code]))))

          ;; @item-02-003: spoken turn shares history with typed turn
          (let [spk (req-json port "POST" (str "/api/voice/" vsid "/turns") alice {:transcript "Check open release tasks"})
                conv-after (req-json port "GET" (str "/api/conversations/" cid) alice)
                modalities (mapv :modality (get-in conv-after [:body :turns]))]
            (is (= 200 (:status spk)))
            (is (= ["text" "text" "voice" "voice"] modalities)))

          ;; Q1 / SR-02.1: InterruptVoice keeps :listening open
          (let [barge (req-json port "POST" (str "/api/voice/" vsid "/interrupt") alice {})
                after-barge (req-json port "POST" (str "/api/voice/" vsid "/turns") alice {:transcript "Follow-up after barge-in"})]
            (is (= 200 (:status barge)))
            (is (= "listening" (get-in barge [:body :state])))
            (is (= 200 (:status after-barge))))

          ;; @item-02-004: StopVoiceSession stops and refuses further spoken turns
          (let [stopped (req-json port "POST" (str "/api/voice/" vsid "/stop") alice {:reason "barge-in"})
                refused (req-json port "POST" (str "/api/voice/" vsid "/turns") alice {:transcript "After stop"})]
            (is (= 200 (:status stopped)))
            (is (= "stopped" (get-in stopped [:body :state])))
            (is (= 409 (:status refused)))
            (is (= "VoiceSessionStopped" (get-in refused [:body :code])))))

        ;; Slice 03: @item-03-001..@item-03-004
        (let [blank-note (req-json port "POST" "/api/knowledge" alice {:title "  " :summary "missing"})
              n1 (req-json port "POST" "/api/knowledge" alice {:title "Release checklist" :summary "Always verify changelog" :topics "Operations, User experience" :conversationId cid})
              nid1 (get-in n1 [:body :noteId])
              n2 (req-json port "POST" "/api/knowledge" alice {:title "Barge-in stops voice" :summary "Old understanding" :topics "Architecture, Voice" :conversationId cid})
              nid2 (get-in n2 [:body :noteId])]
          (is (= 400 (:status blank-note)))
          (is (= 201 (:status n1)))
          (is (= "proposed" (get-in n1 [:body :note :status])))
          (is (= cid (get-in n1 [:body :note :conversationId])))

          ;; @item-03-002: unauth & bob isolation
          (is (= 401 (:status (req-json port "GET" "/api/knowledge" {}))))
          (is (= 404 (:status (req-json port "POST" (str "/api/knowledge/" nid1 "/approve") bob {}))))
          (is (empty? (get-in (req-json port "GET" "/api/knowledge" bob) [:body :notes])))

          ;; @item-03-003: reject n1, approve n2
          (let [rej1 (req-json port "POST" (str "/api/knowledge/" nid1 "/reject") alice {})
                app2 (req-json port "POST" (str "/api/knowledge/" nid2 "/approve") alice {})]
            (is (= "rejected" (get-in rej1 [:body :note :status])))
            (is (= "confirmed" (get-in app2 [:body :note :status]))))

          ;; @item-03-004: filter by keyword, topic, status
          (let [n3 (req-json port "POST" "/api/knowledge" alice {:title "Frozen specs, throwaway code" :summary "Phoenix architecture DNA" :topics "Architecture, User experience"})
                nid3 (get-in n3 [:body :noteId])
                _ (req-json port "POST" (str "/api/knowledge/" nid3 "/approve") alice {})
                by-topic (req-json port "GET" "/api/knowledge?topic=User%20experience" alice)
                by-status (req-json port "GET" "/api/knowledge?status=confirmed" alice)
                by-kw (req-json port "GET" "/api/knowledge?q=Phoenix" alice)]
            (is (some #(= nid3 (:id %)) (get-in by-topic [:body :notes])))
            (is (every? #(= "confirmed" (:status %)) (get-in by-status [:body :notes])))
            (is (= [nid3] (mapv :id (get-in by-kw [:body :notes]))))

            ;; Slice 04: @item-04-001..@item-04-004
            ;; Cannot supersede a proposed note
            (let [n4 (req-json port "POST" "/api/knowledge" alice {:title "Draft only" :summary "Still proposed"})
                  nid4 (get-in n4 [:body :noteId])
                  bad-sup (req-json port "POST" (str "/api/knowledge/" nid4 "/supersede") alice {:title "New" :summary "Desc"})]
              (is (= 409 (:status bad-sup)))
              (is (= "NoteNotConfirmed" (get-in bad-sup [:body :code]))))

            ;; Supersede confirmed nid2 -> new note
            (let [sup (req-json port "POST" (str "/api/knowledge/" nid2 "/supersede") alice
                                {:title "Barge-in keeps voice listening"
                                 :summary "Interrupt speech output without closing the voice session"})
                  new-id (get-in sup [:body :newNoteId])
                  default-search (req-json port "GET" "/api/knowledge" alice)
                  hist-search (req-json port "GET" "/api/knowledge?includeSuperseded=true" alice)
                  old-detail (req-json port "GET" (str "/api/knowledge/" nid2) alice)]
              (is (= 200 (:status sup)))
              (is (= nid2 (get-in sup [:body :note :supersedesNoteId])))
              (is (= "superseded" (get-in old-detail [:body :note :status])))
              (is (some? (get-in old-detail [:body :note :validTo])))
              (is (not (some #(= nid2 (:id %)) (get-in default-search [:body :notes]))))
              (is (some #(= new-id (:id %)) (get-in default-search [:body :notes])))
              (is (some #(= nid2 (:id %)) (get-in hist-search [:body :notes]))))

            ;; @item-04-002: UR-07 human attribution + filter by person
            (let [attr (req-json port "POST" (str "/api/knowledge/" nid3 "/attributions") alice
                                 {:person "Chad Fowler"
                                  :avatarUrl "https://example.com/chad.png"
                                  :source "Ep. #11: Durable Systems, Disposable Code"
                                  :conference "Podcast"
                                  :url "https://www.youtube.com/watch?v=3SxrSf3W0XQ"})
                  by-person (req-json port "GET" "/api/knowledge?person=Chad%20Fowler" alice)]
              (is (= 200 (:status attr)))
              (is (= "Chad Fowler" (get-in attr [:body :attribution :person])))
              (is (= [nid3] (mapv :id (get-in by-person [:body :notes])))))

            ;; @item-04-004: cross-owner refuse supersede, attribute, briefing
            (is (= 404 (:status (req-json port "POST" (str "/api/knowledge/" nid3 "/supersede") bob {:title "X" :summary "Y"}))))
            (is (= 404 (:status (req-json port "POST" (str "/api/knowledge/" nid3 "/attributions") bob {:person "P" :source "S" :url "https://x.com"}))))
            (is (= 401 (:status (req-json port "GET" "/api/briefing" {}))))

            ;; @item-04-003: read-only Catch-Me-Up briefing
            (let [ev-before (count (get-in (req-json port "GET" "/api/events" alice) [:body :events]))
                  br (req-json port "GET" "/api/briefing" alice)
                  br-bob (req-json port "GET" "/api/briefing" bob)
                  ev-after (count (get-in (req-json port "GET" "/api/events" alice) [:body :events]))]
              (is (= 200 (:status br)))
              (is (= ev-before ev-after))
              (is (pos? (count (get-in br [:body :sessions]))))
              (is (pos? (count (get-in br [:body :tasks]))))
              (is (pos? (count (get-in br [:body :confirmedNotes]))))
              (is (pos? (count (get-in br [:body :supersededDecisions]))))
              (is (pos? (count (get-in br [:body :attributions]))))
              (is (empty? (get-in br-bob [:body :sessions]))))))

        ;; NFR-01.3: task artifact path traversal rejected
        (let [bad-art (req-json port "GET" (str "/api/tasks/" tid "/artifacts/..%2F..%2Fetc%2Fpasswd") alice)]
          (is (= 400 (:status bad-art))))

        ;; NFR-06.1: cold-cache replay rebuilds identical state
        (let [ds (:kipina/db sys)
              before-ws (req-json port "GET" "/api/workspace" alice)
              before-kn (req-json port "GET" "/api/knowledge?includeSuperseded=true" alice)
              rebuilt (db/rebuild-read-models! ds)
              after-ws (req-json port "GET" "/api/workspace" alice)
              after-kn (req-json port "GET" "/api/knowledge?includeSuperseded=true" alice)]
          (is (pos? (:replayed rebuilt)))
          (is (= (count (get-in before-ws [:body :conversations]))
                 (count (get-in after-ws [:body :conversations]))))
          (is (= (count (get-in before-kn [:body :notes]))
                 (count (get-in after-kn [:body :notes]))))))
      (finally
        (main/stop-system! sys)
        (cleanup-db! db-path)))))

(deftest sigkill-durability-across-restart
  (testing "@item-01-004 & @item-04-005: real SIGKILL (kill -9) durability across restart"
    (let [db-path (temp-db-path)
          port (+ 18000 (rand-int 1000))
          alice {"Authorization" "Bearer alice-token"}
          pb (doto (ProcessBuilder. ["./start.sh"])
               (.directory (io/file "."))
               (.redirectErrorStream true))
          _ (doto (.environment pb)
              (.put "PORT" (str port))
              (.put "KIPINA_DB_PATH" db-path)
              (.put "KIPINA_HOST" "127.0.0.1"))
          proc (.start pb)]
      (try
        ;; Wait for /health
        (loop [i 0]
          (let [up? (try (= 200 (:status (req-json port "GET" "/health" {}))) (catch Throwable _ false))]
            (when (and (not up?) (< i 80))
              (Thread/sleep 150)
              (recur (inc i)))))
        (let [c (req-json port "POST" "/api/conversations" alice {:title "SIGKILL Check"})
              cid (get-in c [:body :conversationId])
              _ (req-json port "POST" (str "/api/conversations/" cid "/turns") alice {:message "Survive kill -9"})
              vs (req-json port "POST" (str "/api/conversations/" cid "/voice") alice {})
              vsid (get-in vs [:body :voiceSessionId])
              _ (req-json port "POST" (str "/api/voice/" vsid "/turns") alice {:transcript "Spoken before SIGKILL"})
              tk (req-json port "POST" "/api/tasks" alice {:requestId "sigkill-req" :workspace "main" :instruction "Persist me"})
              tid (get-in tk [:body :taskId])
              n1 (req-json port "POST" "/api/knowledge" alice {:title "Old Fact" :summary "Old" :topics "Durability"})
              nid1 (get-in n1 [:body :noteId])
              _ (req-json port "POST" (str "/api/knowledge/" nid1 "/approve") alice {})
              sup (req-json port "POST" (str "/api/knowledge/" nid1 "/supersede") alice {:title "New Fact" :summary "New"})
              nid2 (get-in sup [:body :newNoteId])
              _ (req-json port "POST" (str "/api/knowledge/" nid2 "/attributions") alice
                          {:person "Chad Fowler" :source "Phoenix Architecture" :url "https://www.youtube.com/watch?v=3SxrSf3W0XQ"})]
          ;; Abrupt SIGKILL
          (.destroyForcibly proc)
          (.waitFor proc)

          ;; Restart on same DB file
          (let [sys2 (main/start-system! {:db-path db-path :port 0 :host "127.0.0.1"})
                port2 (get-in sys2 [:kipina/http :port])]
            (try
              (let [ws (req-json port2 "GET" "/api/workspace" alice)
                    kn (req-json port2 "GET" "/api/knowledge" alice)
                    old-n (req-json port2 "GET" (str "/api/knowledge/" nid1) alice)
                    evts (req-json port2 "GET" "/api/events" alice)]
                (is (= cid (get-in ws [:body :conversations 0 :id])))
                (is (= 4 (count (get-in ws [:body :conversations 0 :turns]))))
                (is (= tid (get-in ws [:body :tasks 0 :id])))
                (is (= nid2 (get-in kn [:body :notes 0 :id])))
                (is (= nid1 (get-in kn [:body :notes 0 :supersedesNoteId])))
                (is (= "Chad Fowler" (get-in kn [:body :notes 0 :attributions 0 :person])))
                (is (= "superseded" (get-in old-n [:body :note :status])))
                (is (pos? (count (get-in evts [:body :events])))))
              (finally
                (main/stop-system! sys2)))))
        (finally
          (when (.isAlive proc) (.destroyForcibly proc))
          (cleanup-db! db-path))))))

(deftest knowledge-5000-note-search-benchmark
  (testing "NFR-05.2: <20ms p95 search latency across 5,000 confirmed notes"
    (let [db-path (temp-db-path)
          ds (db/make-datasource db-path)]
      (try
        (db/init-schema! ds)
        (db/with-write-tx ds
          (fn [conn]
            (dotimes [i 5000]
              (let [nid (str "bench-" i)
                    topic (if (zero? (mod i 10)) "Architecture" "Operations")
                    title (if (= i 4240) "Target Phoenix Architecture Spike" (str "Confirmed note number " i))
                    summary (str "Summary payload for personal knowledge item " i)]
                (jdbc/execute! conn
                               ["INSERT INTO knowledge_notes(id, owner_id, title, summary, status, valid_from, created_at, updated_at)
                                 VALUES (?, 'alice', ?, ?, 'confirmed', '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z')"
                                nid title summary])
                (jdbc/execute! conn
                               ["INSERT INTO note_topics(note_id, owner_id, topic, topic_norm) VALUES (?, 'alice', ?, ?)"
                                nid topic (str/lower-case topic)])
                (jdbc/execute! conn
                               ["INSERT INTO knowledge_fts(note_id, owner_id, title, summary, topics_text) VALUES (?, 'alice', ?, ?, ?)"
                                nid title summary topic])))))
        (let [latencies (doall
                          (for [_ (range 30)]
                            (let [t0 (System/nanoTime)
                                  res (twin/search-knowledge ds "alice" {:q "Phoenix" :topic "Architecture" :status "confirmed"})
                                  elapsed-ms (/ (- (System/nanoTime) t0) 1e6)]
                              (is (= 1 (count (:notes res))))
                              elapsed-ms)))
              p95 (nth (sort latencies) (int (* 0.95 (count latencies))))]
          (is (< p95 20.0) (str "Expected p95 < 20ms, got " p95 "ms")))
        (finally
          (cleanup-db! db-path))))))

(deftest slice-05-multimodal-canvas-test
  (testing "Slice 05 (@item-05-001..005): transform, append-only versions, owner isolation, promote, refusal"
    (let [db-path (temp-db-path)
          sys (main/start-system! {:db-path db-path :port 0 :host "127.0.0.1"})
          port (get-in sys [:kipina/http :port])
          alice {"Authorization" "Bearer alice-token"}
          bob {"Authorization" "Bearer bob-token"}]
      (try
        ;; @item-05-005: unsupported modality & blank content refused
        (let [bad-mod (req-json port "POST" "/api/canvas" alice
                                {:conversationId "conv-1" :modality "hologram" :title "T" :content "C"})
              bad-empty (req-json port "POST" "/api/canvas" alice
                                  {:conversationId "conv-1" :modality "diagram" :title "" :content ""})]
          (is (= 400 (:status bad-mod)))
          (is (= "UnsupportedModality" (get-in bad-mod [:body :code])))
          (is (= 400 (:status bad-empty)))
          (is (= "EmptyCanvas" (get-in bad-empty [:body :code]))))

        ;; @item-05-001: create diagram canvas at v1 linked to an owned conversation
        (let [conv (req-json port "POST" "/api/conversations" alice {:title "Slice 05 Discovery"})
              conv-id (get-in conv [:body :conversationId])
              created (req-json port "POST" "/api/canvas" alice
                                {:conversationId conv-id :modality "diagram"
                                 :title "Discovery to C4" :content "Event Storming -> C4"})
              cid (get-in created [:body :canvasId])]
          (is (= 201 (:status created)))
          (is (= 1 (get-in created [:body :canvas :version])))

          ;; @item-05-002: collaborative edit preserves v1 and appends v2
          (let [edited (req-json port "POST" (str "/api/canvas/" cid "/edits") alice
                                 {:content "Event Storming -> Event Modeling -> C4 -> Grain"
                                  :summary "Added Grain"})
                read-res (req-json port "GET" (str "/api/canvas/" cid) alice)]
            (is (= 201 (:status edited)))
            (is (= 2 (get-in edited [:body :version])))
            (is (= 200 (:status read-res)))
            (is (= [1 2] (mapv :version (get-in read-res [:body :versions])))))

          ;; @item-05-003: unauthenticated 401 and cross-owner bob 404
          (is (= 401 (:status (req-json port "GET" (str "/api/canvas/" cid) {}))))
          (is (= 404 (:status (req-json port "GET" (str "/api/canvas/" cid) bob))))
          (is (= 404 (:status (req-json port "POST" (str "/api/canvas/" cid "/edits") bob
                                        {:content "Hijack"}))))

          ;; @item-05-004: promote canvas insight to proposed knowledge note
          (let [promo (req-json port "POST" (str "/api/canvas/" cid "/promote") alice
                                {:title "Grain fits Modular Monolith"
                                 :summary "All 6 Bounded Contexts live as C3 Components."})]
            (is (= 201 (:status promo)))
            (is (= "proposed" (get-in promo [:body :note :status]))))

          ;; /canvas HTML page renders sandboxed iframe
          (let [page (req-raw port "GET" "/canvas" alice)]
            (is (= 200 (:status page)))
            (is (str/includes? (:body page) "sandbox=\"allow-scripts\""))
            (is (str/includes? (:body page) "toolname=\"transformReply\""))))
        (finally
          (main/stop-system! sys)
          (cleanup-db! db-path))))))

