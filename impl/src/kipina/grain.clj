(ns kipina.grain
  "ObneyAI Grain-inspired Event Modeling primitives for Kipinä Modular Monolith (ADR-007).
   Provides Malli schema validation (defschemas / validate-schema!), constrained
   Event Modeling command/event registries, and an in-process pub-sub bus."
  (:require [malli.core :as m]
            [malli.error :as me]))

(defonce registry* (atom {:schemas {}
                          :commands {}
                          :events {}
                          :processors []}))

(defn register-schema!
  [k schema]
  (swap! registry* assoc-in [:schemas k] (m/schema schema))
  k)

(defn register-command!
  [cmd-type schema handler-meta]
  (register-schema! [:cmd cmd-type] schema)
  (swap! registry* assoc-in [:commands cmd-type] handler-meta)
  cmd-type)

(defn register-event!
  [evt-type schema]
  (register-schema! [:evt evt-type] schema)
  (swap! registry* assoc-in [:events evt-type] {:type evt-type})
  evt-type)

(defn register-processor!
  [proc-id event-types f]
  (swap! registry* update :processors conj {:id proc-id :event-types (set event-types) :fn f})
  proc-id)

(defn validate!
  "Validates payload against registered Malli schema. Throws ex-info with :code :SchemaViolation on failure (NFR-06.3)."
  [schema-key payload]
  (if-let [sch (get-in @registry* [:schemas schema-key])]
    (if (m/validate sch payload)
      payload
      (let [explain (me/humanize (m/explain sch payload))]
        (throw (ex-info "Schema validation failed"
                        {:code :SchemaViolation
                         :status 400
                         :schema schema-key
                         :errors explain}))))
    (throw (ex-info (str "Unknown schema: " schema-key)
                    {:code :SchemaViolation
                     :status 400
                     :schema schema-key}))))

(defn validate-command!
  [cmd]
  (let [ctype (:type cmd)]
    (when-not (get-in @registry* [:schemas [:cmd ctype]])
      (throw (ex-info (str "Unknown command type: " ctype)
                      {:code :SchemaViolation :status 400 :type ctype})))
    (validate! [:cmd ctype] cmd)))

(defn validate-event!
  [evt]
  (let [etype (:type evt)]
    (when-not (get-in @registry* [:schemas [:evt etype]])
      (throw (ex-info (str "Unknown event type: " etype)
                      {:code :SchemaViolation :status 500 :type etype})))
    (validate! [:evt etype] evt)))

(defn dispatch-processors!
  "Synchronously invoke matching Grain Todo Processors for newly committed events."
  [ctx events]
  (doseq [evt events
          {:keys [event-types fn]} (:processors @registry*)
          :when (contains? event-types (:type evt))]
    (fn ctx evt)))
