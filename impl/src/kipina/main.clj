(ns kipina.main
  "Integrant system assembly & server entrypoint for Kipinä Modular Monolith (ADR-007)."
  (:require [integrant.core :as ig]
            [kipina.db :as db]
            [kipina.http :as khttp]
            [org.httpkit.server :as http])
  (:gen-class))

(defmethod ig/init-key :kipina/db [_ {:keys [db-path]}]
  (let [ds (db/make-datasource db-path)]
    (db/init-schema! ds)
    ds))

(defmethod ig/init-key :kipina/http [_ {:keys [ds port host]}]
  (let [stop-fn (http/run-server (khttp/handler ds)
                                 {:ip (or host "0.0.0.0")
                                  :port port})
        actual-port (or (:local-port (meta stop-fn)) port)]
    {:stop-fn stop-fn :port actual-port :host host}))

(defmethod ig/halt-key! :kipina/http [_ {:keys [stop-fn]}]
  (when stop-fn (stop-fn :timeout 500)))

(defn system-config [{:keys [db-path port host]}]
  {:kipina/db {:db-path db-path}
   :kipina/http {:ds (ig/ref :kipina/db)
                 :port port
                 :host (or host "0.0.0.0")}})

(defn start-system!
  [{:keys [db-path port host]
    :or {db-path (or (System/getenv "KIPINA_DB_PATH") "./data/kipina.db")
         port (Integer/parseInt (or (System/getenv "PORT") "8901"))
         host (or (System/getenv "KIPINA_HOST") "0.0.0.0")}}]
  (ig/init (system-config {:db-path db-path :port port :host host})))

(defn stop-system! [sys]
  (when sys (ig/halt! sys)))

(defn -main [& _args]
  (let [db-path (or (System/getenv "KIPINA_DB_PATH") "./data/kipina.db")
        port (Integer/parseInt (or (System/getenv "PORT") "8901"))
        host (or (System/getenv "KIPINA_HOST") "0.0.0.0")
        sys (start-system! {:db-path db-path :port port :host host})
        actual-port (get-in sys [:kipina/http :port])]
    (println (str "Kipinä Core listening on http://" host ":" actual-port " (db=" db-path ")"))
    (flush)
    (.addShutdownHook (Runtime/getRuntime)
                      (Thread. #(stop-system! sys)))
    @(promise)))
