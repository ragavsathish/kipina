(ns kipina.main
  (:require ["node:path" :refer [join]]
            [kipina.store :as store]
            [kipina.service.auth :as auth]
            [kipina.service.tasks :as tasks]
            [kipina.http :as khttp]))

(defn ^:async start-app [opts]
  (let [o (or opts #js {})
        env (.-env js/process)
        port (js/Number (or (.-port o) (.-PORT env) 8921))
        host (or (.-host o) (.-KIPINA_HOST env) "127.0.0.1")
        db-path (or (.-dbPath o) (.-KIPINA_DB_PATH env) (join (.cwd js/process) "data" "kipina.db"))
        oxigraph-url (or (.-oxigraphUrl o) (.-KIPINA_OXIGRAPH_URL env))
        token-map (or (.-tokenMap o) (auth/load-token-map env))
        st (store/create-sqlite-store db-path)
        durable (js-await (tasks/open-durable-runtime st))
        ctx #js {:store st
                 :durable durable
                 :oxigraphUrl oxigraph-url
                 :tokenMap token-map}
        server (khttp/create-server ctx)]
    (js-await
     (js/Promise.
      (fn [resolve reject]
        (.once server "error" reject)
        (.listen server port host
                 (fn []
                   (.removeListener server "error" reject)
                   (resolve nil))))))
    (let [addr (.address server)
          actual-port (.-port addr)
          stop (^:async fn []
                 (js-await (js/Promise. (fn [resolve] (.close server (fn [] (resolve nil))))))
                 (js-await ((.-close durable)))
                 ((.-close st)))]
      {:server server
       :port actual-port
       :host host
       :dbPath db-path
       :store st
       :durable durable
       :stop stop})))

(defn ^:async -main []
  (let [app (js-await (start-app #js {}))
        shutting-down (atom false)
        shutdown (^:async fn [sig]
                   (when-not @shutting-down
                     (reset! shutting-down true)
                     (js/console.log (str "[kipina] received " sig ", shutting down..."))
                     (try
                       (js-await ((:stop app)))
                       (catch :default err
                         (js/console.error "[kipina] shutdown error:" err)))
                     (.exit js/process 0)))]
    (js/console.log (str "[kipina] listening on http://" (:host app) ":" (:port app) " db=" (:dbPath app)))
    (.on js/process "SIGINT" (fn [] (shutdown "SIGINT")))
    (.on js/process "SIGTERM" (fn [] (shutdown "SIGTERM")))))

(def is-main?
  (and (aget (.-argv js/process) 1)
       (.endsWith (aget (.-argv js/process) 1) "main.mjs")))

(when is-main?
  (-main))
