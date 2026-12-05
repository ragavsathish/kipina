(ns kipina.ports.event-store
  "Storage-agnostic EventStore port (C3 Persistence Boundary).
   Allows Kipinä Core to swap between SQLite WAL, ObneyAI Grain, In-Memory,
   or Datomic (datomic.client.api) via Integrant config with zero domain changes.")

(defprotocol EventStore
  (store-kind [store]
    "Returns keyword identifying the active adapter (:sqlite-wal, :memory, :datomic, :grain).")
  (append-event! [store evt opts]
    "Validates evt against kipina.grain Malli schemas and durably appends it.
     Returns the committed event map with :seq, :event_id, and :created_at.")
  (read-events [store owner-id opts]
    "Returns owner-scoped events in chronological order.
     opts may include :since (ISO-8601), :types (set of keywords), :aggregate-id (string).")
  (rebuild-projections! [store]
    "Replays committed events deterministically to rebuild read models (NFR-06.1)."))
