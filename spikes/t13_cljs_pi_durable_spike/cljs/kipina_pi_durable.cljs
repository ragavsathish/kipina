(ns kipina-pi-durable
  "Spike T13: Pure Squint CLJS + @earendil-works/pi-durable (node:sqlite)
   evaluating atomic phase checkpointing, SIGKILL crash-safe resume,
   read-only audit replay, and single-host footprint for Kipinä."
  (:require ["@earendil-works/chord/context" :refer [BACKGROUND_CONTEXT]]
            ["@earendil-works/pi-ai" :refer [createModels]]
            ["@earendil-works/pi-durable" :refer [Harness ROOT_CONVERSATION_ID
                                                  createRegistry defineEntry
                                                  defineExtension defineTask]]
            ["@earendil-works/pi-durable/storage/sqlite/node" :refer [openNodeSqliteStorage]]))

(def audit-schema "kipina.durable.audit.v1")
(def Audit (defineEntry audit-schema))

(defn- rss-mb []
  (let [bytes (.-rss (js/process.memoryUsage))]
    (.toFixed (/ bytes (* 1024 1024)) 1)))

(defn- make-task-def [crash-after]
  (defineTask
    #js {:name "kipina.durable.export"
         :version 1
         :initial (fn [] #js {:phase "plan" :steps #js []})
         :phases
         #js {"plan"
              (^:async fn [task runtime]
                (let [ctx BACKGROUND_CONTEXT]
                  (js-await
                    (.commit runtime
                      (^:async fn [tx]
                        (js-await
                          (.appendEntry tx Audit (.-conversationId task)
                            #js {:data #js {:schema audit-schema
                                            :stage "plan"
                                            :outcome "ok"
                                            :at (.toISOString (js/Date.))
                                            :summary "Planned 3-step W3C Digital Twin export"}}))
                        #js {:status "running"
                             :checkpoint #js {:phase "execute"
                                              :steps #js ["plan"]}})
                      ctx))))

              "execute"
              (^:async fn [task runtime]
                (let [ctx BACKGROUND_CONTEXT
                      prev-steps (.-steps (.-checkpoint (.-state task)))
                      next-steps (.concat prev-steps #js ["execute"])]
                  (js-await
                    (.commit runtime
                      (^:async fn [tx]
                        (js-await
                          (.appendEntry tx Audit (.-conversationId task)
                            #js {:data #js {:schema audit-schema
                                            :stage "execute"
                                            :outcome "ok"
                                            :at (.toISOString (js/Date.))
                                            :summary "Queried 59 W3C PROV-O / Schema.org quads"}}))
                        #js {:status "running"
                             :checkpoint #js {:phase "artifact"
                                              :steps next-steps}})
                      ctx))
                  (when (= crash-after "execute")
                    (js/console.log "[cljs-worker] SIMULATING HARD CRASH (SIGKILL) right after atomic 'execute' commit!")
                    (js/process.kill js/process.pid "SIGKILL"))))

              "artifact"
              (^:async fn [task runtime]
                (let [ctx BACKGROUND_CONTEXT
                      prev-steps (.-steps (.-checkpoint (.-state task)))
                      final-steps (.concat prev-steps #js ["artifact"])]
                  (js-await
                    (.commit runtime
                      (^:async fn [tx]
                        (js-await
                          (.appendEntry tx Audit (.-conversationId task)
                            #js {:data #js {:schema audit-schema
                                            :stage "artifact"
                                            :outcome "ok"
                                            :at (.toISOString (js/Date.))
                                            :summary "Rendered summary.md + W3C N-Quads artifact"}}))
                        #js {:status "terminal"
                             :outcome #js {:status "completed"
                                           :steps final-steps
                                           :artifact "summary.md"}})
                      ctx))))}
         :abort (^:async fn [_task runtime]
                  (js-await
                    (.commit runtime
                      (fn [] #js {:status "terminal"
                                  :outcome #js {:status "aborted"}})
                      BACKGROUND_CONTEXT)))}))

(defn ^:async run-worker [store-path crash-after]
  (let [t0 (js/performance.now)
        ctx BACKGROUND_CONTEXT
        TaskDef (make-task-def crash-after)
        registry (createRegistry)
        _ (.install registry (defineExtension #js {:name "kipina-spike" :tasks #js [TaskDef]}))
        storage (js-await (openNodeSqliteStorage store-path))
        harness (js-await (.open Harness storage #js {:models (createModels) :registry registry} ctx))
        boot-ms (.toFixed (- (js/performance.now) t0) 1)]
    (js/console.log (str "[cljs-worker] boot=" boot-ms " ms | RSS=" (rss-mb) " MB | crash-after=" (or crash-after "none")))
    (try
      (let [root (js-await (.root harness ctx))
            existing (js-await (.commit harness (fn [tx] (.scanTasks tx #js {:kind "kipina.durable.export"} 10)) ctx))
            existing-item (aget (.-items existing) 0)
            task-id (if existing-item
                      (do
                        (js/console.log (str "[cljs-worker] resuming existing durable task id=" (.-id existing-item)
                                             " from committed phase=" (.-phase (.-checkpoint (.-state existing-item)))))
                        (.-id existing-item))
                      (js-await (.commit harness
                                  (fn [tx]
                                    (.createTask tx TaskDef
                                      #js {:workspace "default" :instruction "Export W3C Digital Twin"}
                                      #js {:ownership #js {:kind "conversation"}
                                           :conversationId (.-id root)}))
                                  ctx)))]
        (.resume harness)
        (let [final (js-await (.waitForTask harness task-id ctx))]
          (js/console.log (str "[cljs-worker] FINAL=" (js/JSON.stringify final) " | RSS=" (rss-mb) " MB"))
          final))
      (finally
        (js-await (.close harness ctx))))))

(defn ^:async read-audit-replay [store-path]
  (let [ctx BACKGROUND_CONTEXT
        storage (js-await (openNodeSqliteStorage store-path))
        harness (js-await (.open Harness storage
                            #js {:models (createModels)
                                 :registry (createRegistry)
                                 :readOnly true}
                            ctx))]
    (try
      (let [conv (js-await (.conversation harness ROOT_CONVERSATION_ID ctx))
            page (js-await (.entries conv #js {:order "ascending"} 100 js/undefined ctx))
            rows (.filter (.-items page) (fn [e] (= (.-kind e) audit-schema)))]
        (.map rows (fn [e i] #js {:seq (inc i) :stage (.-stage (.-data e)) :summary (.-summary (.-data e))})))
      (finally
        (js-await (.close harness ctx))))))
