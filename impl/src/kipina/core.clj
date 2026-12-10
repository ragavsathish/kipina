(ns kipina.core (:require [kipina.db :as db] [kipina.tasks :as tasks] [kipina.server :as server]))
(defn -main [& args] (db/init!) (tasks/resume!) (let [stop (server/start! (Integer/parseInt (or (first args) (System/getenv "PORT") "3000"))) done (promise)] (.addShutdownHook (Runtime/getRuntime) (Thread. #(do (stop) (deliver done true)))) @(promise)))
