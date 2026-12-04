(ns kipina.server
  "HTTP server for Kipinä Slice 01 (Babashka + http-kit)."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [kipina.domain :as dom]
            [kipina.store :as store]
            [kipina.ui :as ui]
            [org.httpkit.server :as http]))

(defn- parse-json-body [req]
  (if-let [body (:body req)]
    (let [s (str/trim (slurp body))]
      (if (str/blank? s)
        {}
        (try
          (json/parse-string s true)
          (catch Exception _ ::invalid-json))))
    {}))

(defn- json-resp [{:keys [status body]}]
  {:status status
   :headers {"content-type" "application/json; charset=utf-8"}
   :body (json/generate-string body)})

(defn make-handler [{:keys [store token-map eligible-workspaces tokens-path trust-tailscale?]
                     :or {trust-tailscale? false}}]
  (let [home-html (ui/render-home tokens-path)
        voice-html (ui/render-voice tokens-path)]
    (fn [req]
      (let [method (:request-method req)
            uri (:uri req)
            owner (dom/authenticate-request token-map trust-tailscale? (:headers req))]
        (cond
          (and (= method :get) (= uri "/health"))
          (json-resp {:status 200 :body {:ok true :slices ["01-owner-session-task-core" "02-live-voice-turn" "03-personal-knowledge-capture"]}})

          (and (= method :get) (= uri "/"))
          {:status 200
           :headers {"content-type" "text/html; charset=utf-8"}
           :body home-html}

          (and (= method :get) (= uri "/voice"))
          {:status 200
           :headers {"content-type" "text/html; charset=utf-8"}
           :body voice-html}

          (and (= method :get) (= uri "/client.js"))
          {:status 200
           :headers {"content-type" "application/javascript; charset=utf-8"}
           :body ui/client-js}

          (and (= method :get) (= uri "/api/workspace"))
          (json-resp (dom/read-workspace store owner))

          (and (= method :post) (= uri "/api/conversations"))
          (let [b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/start-conversation store owner b))))

          (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/turns$" uri))
          (let [[_ conv-id] (re-matches #"^/api/conversations/([^/]+)/turns$" uri)
                b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/submit-turn store owner conv-id b))))

          (and (= method :post) (re-matches #"^/api/conversations/([^/]+)/voice$" uri))
          (let [[_ conv-id] (re-matches #"^/api/conversations/([^/]+)/voice$" uri)]
            (json-resp (dom/start-voice-session store owner conv-id)))

          (and (= method :post) (re-matches #"^/api/voice/([^/]+)/turns$" uri))
          (let [[_ vs-id] (re-matches #"^/api/voice/([^/]+)/turns$" uri)
                b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/submit-spoken-turn store owner vs-id b))))

          (and (= method :post) (re-matches #"^/api/voice/([^/]+)/stop$" uri))
          (let [[_ vs-id] (re-matches #"^/api/voice/([^/]+)/stop$" uri)
                b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/stop-voice-session store owner vs-id b))))

          (and (= method :post) (= uri "/api/tasks"))
          (let [b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/admit-task store eligible-workspaces owner b))))

          (and (= method :get) (re-matches #"^/api/tasks/([^/]+)$" uri))
          (let [[_ task-id] (re-matches #"^/api/tasks/([^/]+)$" uri)]
            (json-resp (dom/read-task store owner task-id)))

          (and (= method :get) (= uri "/api/knowledge"))
          (let [qs (or (:query-string req) "")
                params (into {}
                             (for [part (remove str/blank? (str/split qs #"&"))
                                   :let [[k v] (str/split part #"=" 2)]]
                               [(keyword k) (java.net.URLDecoder/decode (or v "") "UTF-8")]))]
            (json-resp (dom/search-knowledge store owner params)))

          (and (= method :post) (= uri "/api/knowledge"))
          (let [b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/capture-note store owner b))))

          (and (= method :post) (re-matches #"^/api/knowledge/([^/]+)/approve$" uri))
          (let [[_ note-id] (re-matches #"^/api/knowledge/([^/]+)/approve$" uri)]
            (json-resp (dom/approve-note store owner note-id)))

          (and (= method :post) (re-matches #"^/api/knowledge/([^/]+)/reject$" uri))
          (let [[_ note-id] (re-matches #"^/api/knowledge/([^/]+)/reject$" uri)]
            (json-resp (dom/reject-note store owner note-id)))

          (and (= method :post) (re-matches #"^/api/knowledge/([^/]+)/supersede$" uri))
          (let [[_ note-id] (re-matches #"^/api/knowledge/([^/]+)/supersede$" uri)
                b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/supersede-note store owner note-id b))))

          (and (= method :post) (re-matches #"^/api/knowledge/([^/]+)/attributions$" uri))
          (let [[_ note-id] (re-matches #"^/api/knowledge/([^/]+)/attributions$" uri)
                b (parse-json-body req)]
            (if (= b ::invalid-json)
              (json-resp {:status 400 :body {:ok false :error "InvalidJson" :message "Request body must be valid JSON."}})
              (json-resp (dom/attribute-note-source store owner note-id b))))

          (and (= method :get) (= uri "/api/briefing"))
          (let [qs (or (:query-string req) "")
                params (into {}
                             (for [part (remove str/blank? (str/split qs #"&"))
                                   :let [[k v] (str/split part #"=" 2)]]
                               [(keyword k) (java.net.URLDecoder/decode (or v "") "UTF-8")]))]
            (json-resp (dom/read-catch-up-briefing store owner params)))

          :else
          (json-resp {:status 404 :body {:ok false :error "NotFound" :message "Route not found."}}))))))

(defn- env-tokens []
  (if-let [raw (System/getenv "KIPINA_OWNER_TOKENS")]
    (json/parse-string raw)
    {"tok-alice" "alice" "tok-bob" "bob"}))

(defn- env-workspaces []
  (let [raw (or (System/getenv "KIPINA_WORKSPACES") "main,docs")]
    (->> (str/split raw #",") (map str/trim) (remove str/blank?) set)))

(defn- env-trust-tailscale? []
  (= "true" (some-> (System/getenv "KIPINA_TRUST_TAILSCALE_PROXY") str/trim str/lower-case)))

(defn start-server! [{:keys [host port db-path token-map eligible-workspaces tokens-path trust-tailscale?]
                      :or {host "127.0.0.1" trust-tailscale? false}}]
  (let [st (store/open-store db-path)
        handler (make-handler {:store st
                               :token-map token-map
                               :eligible-workspaces eligible-workspaces
                               :tokens-path tokens-path
                               :trust-tailscale? trust-tailscale?})
        stop-fn (http/run-server handler {:ip host :port port})]
    {:host host :port port :store st :stop stop-fn}))

(defn -main [& args]
  (let [host (or (System/getenv "KIPINA_HOST") "127.0.0.1")
        port (Long/parseLong (or (first args) (System/getenv "PORT") "8921"))
        db-path (or (System/getenv "KIPINA_DB_PATH") "/tmp/kipina-core.sqlite")
        tokens-path (or (System/getenv "KIPINA_TOKENS_PATH")
                        (str (fs/path ".." "docs" "plan" "tokens.json")))
        srv (start-server! {:host host
                            :port port
                            :db-path db-path
                            :token-map (env-tokens)
                            :eligible-workspaces (env-workspaces)
                            :tokens-path tokens-path
                            :trust-tailscale? (env-trust-tailscale?)})]
    (println (str "kipina listening on http://" (:host srv) ":" (:port srv)))
    (flush)
    @(promise)))
