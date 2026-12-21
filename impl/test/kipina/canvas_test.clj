(ns kipina.canvas-test
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kipina.db :as db]
            [kipina.server :as server])
  (:import [java.io ByteArrayInputStream File]
           [java.sql DriverManager]))

(defn- req
  ([method uri headers body-bytes]
   (req method uri headers body-bytes nil))
  ([method uri headers body-bytes query-string]
   {:request-method method
    :uri uri
    :query-string query-string
    :remote-addr "127.0.0.1"
    :headers headers
    :body (when body-bytes (ByteArrayInputStream. ^bytes body-bytes))}))

(defn- auth-headers [owner]
  {"tailscale-user-login" owner})

(defn- json-bytes [payload]
  (.getBytes (json/generate-string payload) "UTF-8"))

(defn- parse-json [resp]
  (json/parse-string (:body resp) true))

(defn- post-json [owner uri payload]
  (server/route (req :post uri
                     (assoc (auth-headers owner) "content-type" "application/json")
                     (json-bytes payload))))

(defn- get-authed
  ([owner uri] (get-authed owner uri nil))
  ([owner uri qs] (server/route (req :get uri (auth-headers owner) nil qs))))

(defn- with-canvas-db [f]
  (let [tmp (File/createTempFile "kipina-canvas-test-" ".sqlite")
        prev-conn @db/conn]
    (try
      (let [c (DriverManager/getConnection (str "jdbc:sqlite:" (.getAbsolutePath tmp)))]
        (reset! db/conn c)
        (doseq [sql ["CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,owner TEXT,title TEXT)"
                     "CREATE TABLE IF NOT EXISTS turns(id INTEGER PRIMARY KEY AUTOINCREMENT,conversation_id TEXT,role TEXT,content TEXT,modality TEXT DEFAULT 'text')"
                     "CREATE TABLE IF NOT EXISTS knowledge_notes(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,title TEXT NOT NULL,summary TEXT NOT NULL,topics TEXT NOT NULL,person TEXT,source_conversation_id TEXT,status TEXT NOT NULL DEFAULT 'proposed',created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
                     "CREATE TABLE IF NOT EXISTS canvases(id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,conversation_id TEXT,modality TEXT NOT NULL,resource_uri TEXT NOT NULL,title TEXT NOT NULL,current_version INTEGER NOT NULL,created_at TEXT NOT NULL,updated_at TEXT NOT NULL)"
                     "CREATE TABLE IF NOT EXISTS canvas_versions(id INTEGER PRIMARY KEY AUTOINCREMENT,canvas_id TEXT NOT NULL,version INTEGER NOT NULL,content TEXT NOT NULL,summary TEXT,created_at TEXT NOT NULL,UNIQUE(canvas_id,version))"
                     "CREATE TABLE IF NOT EXISTS domain_events(id INTEGER PRIMARY KEY AUTOINCREMENT,owner_id TEXT NOT NULL,aggregate_id TEXT NOT NULL,event_type TEXT NOT NULL,payload TEXT NOT NULL,created_at TEXT NOT NULL)"]]
          (with-open [st (.createStatement c)] (.execute st sql)))
        (db/ensure-knowledge-note-columns! c)
        (db/ensure-knowledge-note-columns! c)
        (try
          (f)
          (finally
            (.close c)
            (reset! db/conn prev-conn))))
      (finally
        (.delete tmp)))))

(defn- create-conv! [owner title]
  (:id (parse-json (post-json owner "/api/conversations" {:title title}))))

(defn- assert-bad-modality [bad-mod]
  (let [bad-err (:error (parse-json bad-mod))]
    (is (= 400 (:status bad-mod)))
    (is (every? #(str/includes? bad-err %) ["diagram" "slides" "canvas" "audio_transform"]))))

(defn- assert-zero-state [alice-summary bob-summary]
  (is (= 0 (count (:canvases alice-summary))))
  (is (= 0 (:eventCount alice-summary)))
  (is (= 0 (:eventCount bob-summary))))

(deftest canvas-refusals-append-zero-records-or-events
  (with-canvas-db
    (fn []
      (let [conv-id (create-conv! "alice" "Refusals")
            bad-mod (post-json "alice" "/api/canvas"
                               {:conversationId conv-id :modality "hologram" :title "T" :content "A -> B"})
            blank (post-json "alice" "/api/canvas"
                             {:conversationId conv-id :modality "diagram" :title "  " :content "  "})
            foreign-conv (post-json "bob" "/api/canvas"
                                    {:conversationId conv-id :modality "diagram" :title "T" :content "X"})]
        (assert-bad-modality bad-mod)
        (is (= 400 (:status blank)))
        (is (= 404 (:status foreign-conv)))
        (assert-zero-state (parse-json (get-authed "alice" "/api/canvas"))
                           (parse-json (get-authed "bob" "/api/canvas")))))))

(defn- assert-promoted-knowledge-readback [canvas-id conv-id note-id]
  (let [listed (parse-json (get-authed "alice" "/api/knowledge" "status=proposed"))
        listed-note (first (filter #(= note-id (:id %)) (:notes listed)))
        fetched (get-authed "alice" (str "/api/knowledge/" note-id))
        bob-get (get-authed "bob" (str "/api/knowledge/" note-id))]
    (is (= canvas-id (:sourceCanvasId listed-note)))
    (is (= conv-id (:conversationId listed-note)))
    (is (= 200 (:status fetched)))
    (is (= canvas-id (:sourceCanvasId (parse-json fetched))))
    (is (= conv-id (:conversationId (parse-json fetched))))
    (is (= 404 (:status bob-get)))))

(defn- assert-canvas-events [canvas-id]
  (let [detail (parse-json (get-authed "alice" (str "/api/canvas/" canvas-id)))
        summary (parse-json (get-authed "alice" "/api/canvas"))]
    (is (= [1 2] (map :version (:versions detail))))
    (is (= ["CanvasCreated" "CanvasVersionSaved" "CanvasInsightPromoted"]
           (map :eventType (:events detail))))
    (is (= 3 (:eventCount summary)))))

(defn- assert-created-canvas [unauth created]
  (let [body (parse-json created)]
    (is (= 401 (:status unauth)))
    (is (= 201 (:status created)))
    (is (= 1 (:version body)))
    (is (= "ui://diagram/main" (:resourceUri body)))))

(defn- assert-bob-blocked [canvas-id]
  (is (= 404 (:status (get-authed "bob" (str "/api/canvas/" canvas-id)))))
  (is (= 404 (:status (post-json "bob" (str "/api/canvas/" canvas-id "/edits") {:content "hack"}))))
  (is (= 404 (:status (post-json "bob" (str "/api/canvas/" canvas-id "/promote") {:title "X" :summary "Y"})))))

(defn- assert-edit-and-promotion [canvas-id conv-id]
  (let [blank-edit (post-json "alice" (str "/api/canvas/" canvas-id "/edits") {:content "   "})
        edited (post-json "alice" (str "/api/canvas/" canvas-id "/edits") {:content "A -> B -> C" :summary "Step C"})
        promoted (post-json "alice" (str "/api/canvas/" canvas-id "/promote")
                            {:title "Key insight" :summary "Keep iframe opaque-origin."})
        body (parse-json promoted)]
    (is (= 400 (:status blank-edit)))
    (is (= 201 (:status edited)))
    (is (= 2 (:version (parse-json edited))))
    (is (= 201 (:status promoted)))
    (is (= "proposed" (:status body)))
    (is (= canvas-id (:sourceCanvasId body)))
    (is (= conv-id (:sourceConversationId body)))
    (:id body)))

(deftest canvas-lifecycle-isolation-events-and-knowledge-linkage
  (with-canvas-db
    (fn []
      (let [conv-id (create-conv! "alice" "Canvas lifecycle")
            unauth (server/route (req :post "/api/canvas" {"content-type" "application/json"}
                                      (json-bytes {:conversationId conv-id :modality "diagram" :title "T" :content "A -> B"})))
            created (post-json "alice" "/api/canvas"
                               {:conversationId conv-id :modality "diagram" :title "Flow" :content "A -> B"})
            canvas-id (:canvasId (parse-json created))]
        (assert-created-canvas unauth created)
        (assert-bob-blocked canvas-id)
        (let [note-id (assert-edit-and-promotion canvas-id conv-id)]
          (assert-promoted-knowledge-readback canvas-id conv-id note-id)
          (assert-canvas-events canvas-id))))))

(defn- assert-app-resource [uri]
  (let [res (get-authed "alice" "/api/mcp-apps/resource" (str "uri=" uri))
        body (:body res)]
    (is (= 200 (:status res)))
    (is (= "no-store" (get-in res [:headers "Cache-Control"])))
    (is (= "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;"
           (get-in res [:headers "Content-Security-Policy"])))
    (is (every? #(str/includes? body %)
                ["ui/initialize" "ui/notifications/tool-result" "ui/notifications/host-context-changed"]))))

(defn- assert-resource-refusals []
  (let [bad (get-authed "alice" "/api/mcp-apps/resource" "uri=https://evil.example/app")
        missing (get-authed "alice" "/api/mcp-apps/resource")
        unknown (get-authed "alice" "/api/mcp-apps/resource" "uri=ui://missing/main")]
    (is (= 400 (:status bad)))
    (is (str/includes? (:error (parse-json bad)) "GET /api/mcp-apps"))
    (is (= 400 (:status missing)))
    (is (= 404 (:status unknown)))))

(deftest mcp-apps-auth-csp-and-guidance
  (testing "unauthenticated callers are refused with 401"
    (is (= 401 (:status (server/route (req :get "/api/mcp-apps" {} nil)))))
    (is (= 401 (:status (server/route (req :get "/api/mcp-apps/resource" {} nil "uri=ui://diagram/main"))))))

  (testing "catalog exposes all four ui:// resources"
    (let [res (get-authed "alice" "/api/mcp-apps")
          uris (set (map :resourceUri (:apps (parse-json res))))]
      (is (= 200 (:status res)))
      (is (= #{"ui://diagram/main" "ui://slides/main" "ui://canvas/main" "ui://audio-transform/main"} uris))))

  (testing "non-ui URI returns 400 guiding callers to GET /api/mcp-apps and unknown ui URI returns 404"
    (assert-resource-refusals))

  (testing "valid ui:// resources serve strict CSP and MCP Apps handshake"
    (doseq [uri ["ui://diagram/main" "ui://slides/main" "ui://canvas/main" "ui://audio-transform/main"]]
      (assert-app-resource uri)))

  (testing "canvas page and host JS assets render 200"
    (is (= 200 (:status (server/route (req :get "/canvas" {} nil)))))
    (is (= 200 (:status (server/route (req :get "/assets/mcp-app-host.js" {} nil)))))
    (is (= 200 (:status (server/route (req :get "/assets/canvas.js" {} nil)))))))

(defn- assert-single-header-chrome [body]
  (is (every? #(str/includes? body %)
              ["util-bar" "id='verMeta' hidden" "id='promoteBtn' hidden"
               "<details class='source-toggle'" "<summary>Source</summary>" "<pre class='source-pre'"]))
  (is (not (str/includes? body "id='appTitle'")))
  (is (not (str/includes? body "class='bar'")))
  (is (= 1 (count (re-seq #"</script>" body)))))

(deftest mcp-apps-awp-single-header-diagram-and-slides
  (testing "ui://diagram/main serves strict CSP, single-header chrome, Source toggle, and SVG flowchart parser"
    (let [res (get-authed "alice" "/api/mcp-apps/resource" "uri=ui://diagram/main")
          body (:body res)]
      (is (= 200 (:status res)))
      (is (= "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;"
             (get-in res [:headers "Content-Security-Policy"])))
      (assert-single-header-chrome body)
      (is (every? #(str/includes? body %) ["parseMermaid" "viewBox" "tspan" "flowchart"]))))

  (testing "ui://slides/main serves strict CSP, 16:9 stage, embedded mermaid renderer, and Arrow keyboard nav"
    (let [res (get-authed "alice" "/api/mcp-apps/resource" "uri=ui://slides/main")
          body (:body res)]
      (is (= 200 (:status res)))
      (is (= "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;"
             (get-in res [:headers "Content-Security-Policy"])))
      (assert-single-header-chrome body)
      (is (every? #(str/includes? body %)
                  ["slide-stage" "ArrowLeft" "ArrowRight" "Prev" "Next" "KipinaDiagram"]))))

  (testing "ui://canvas/main and ui://audio-transform/main use single-header chrome"
    (doseq [uri ["ui://canvas/main" "ui://audio-transform/main"]]
      (assert-single-header-chrome (:body (get-authed "alice" "/api/mcp-apps/resource" (str "uri=" uri)))))))

(defn- html-section [html start-marker end-marker]
  (let [start (str/index-of html start-marker)
        end (when start (str/index-of html end-marker start))]
    (when (and start end) (subs html start end))))

(defn- assert-filter-in-drawer [voice]
  (let [canvas-head (html-section voice "class=\"canvas-head\"" "id=\"voiceMcpHost\"")
        dock (html-section voice "class=\"voice-dock\"" "</section>")
        drawer (html-section voice "id=\"diagnosticsDrawer\"" "</details>")]
    (is (and canvas-head dock drawer))
    (is (every? #(not (str/includes? canvas-head %)) ["inputFilterSelect" "filterReadinessBadge"]))
    (is (every? #(not (str/includes? dock %)) ["inputFilterSelect" "filterReadinessBadge" "voice-dock-footer"]))
    (is (every? #(str/includes? drawer %) ["id=\"inputFilterSelect\"" "id=\"filterReadinessBadge\""]))))

(defn- hidden-button? [html id-attr]
  (let [tag (html-section html (str "id=\"" id-attr "\"") ">")]
    (and tag (str/includes? tag "hidden"))))

(deftest voice-page-awp-canvas-header
  (let [root (:body (server/route (req :get "/" {} nil)))
        voice (:body (server/route (req :get "/voice" {} nil)))
        activity-tag (html-section voice "id=\"voiceActivity\"" ">")]
    (is (= root voice))
    (is (every? #(str/includes? voice %)
                ["LIVE RESPONSE" "Live response" "MCP APP" "id=\"voiceMcpHost\""
                 "id=\"restoreLastVisualBtn\"" "id=\"resetVisualBtn\""
                 "id=\"filterReadinessBadge\"" "id=\"inputFilterSelect\""]))
    (is (not (str/includes? voice "id=\"voiceFlow\"")))
    (assert-filter-in-drawer voice)
    (is (hidden-button? voice "restoreLastVisualBtn"))
    (is (hidden-button? voice "resetVisualBtn"))
    (is (and activity-tag (str/includes? activity-tag "hidden")))))

(defn- assert-bottom-utility-order [body]
  (let [host-idx (str/index-of body "id='viewHost'")
        util-idx (str/index-of body "class='util-bar' hidden")
        src-idx (str/index-of body "class='source-toggle' id='sourceToggle' hidden")]
    (is (and host-idx util-idx src-idx))
    (is (< host-idx util-idx src-idx))))

(defn- assert-borderless-and-no-truncation [body]
  (is (every? #(str/includes? body %)
              ["background: transparent;" "border: none;"
               "rx: 4" "stroke: \"var(--muted)\"" "M 1 1 L 8 5 L 1 9"]))
  (is (not (str/includes? body "+ \"…\"")))
  (is (not (str/includes? body "+ \"...\""))))

(deftest mcp-apps-seamless-idle-golden
  (let [body (:body (get-authed "alice" "/api/mcp-apps/resource" "uri=ui://diagram/main"))]
    (assert-single-header-chrome body)
    (assert-bottom-utility-order body)
    (assert-borderless-and-no-truncation body)
    (is (every? #(str/includes? body %)
                ["data-idle" ":root[data-idle='true']" "utilBar.hidden" "sourceToggle.hidden"]))))
