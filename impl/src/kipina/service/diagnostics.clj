(ns kipina.service.diagnostics
  "Audio Diagnostics & 5-Session Bounded Retention (C3 Component: service/diagnostics)."
  (:require [kipina.db :as db]
            [kipina.grain :as grain]))

(defn get-filter [ds owner-id]
  (or (:audio_filter (db/query-one ds ["SELECT audio_filter FROM owner_prefs WHERE owner_id = ?" owner-id]))
      "voxlock"))

(defn select-filter! [ds owner-id filter-mode]
  (let [mode (str filter-mode)]
    (if-not (contains? #{"raw" "voxlock" "rnnoise"} mode)
      {:ok false :status 400 :code "InvalidAudioFilter"
       :message "Filter must be one of raw, voxlock, or rnnoise."}
      (do
        (grain/validate-command! {:type :SelectAudioFilter :owner_id owner-id :filter_mode mode})
        (db/commit-events! ds [{:type :AudioFilterSelected :owner_id owner-id :filter_mode mode}]
                           {:aggregate-type :diagnostics :aggregate-id owner-id})
        {:ok true :status 200 :filterMode mode}))))

(defn list-diagnostics [ds owner-id]
  (let [rows (db/query ds ["SELECT * FROM audio_diagnostics WHERE owner_id = ? ORDER BY seq DESC LIMIT 5" owner-id])]
    {:ok true
     :status 200
     :filterMode (get-filter ds owner-id)
     :diagnostics (mapv (fn [r]
                          {:id (:id r)
                           :voiceSessionId (:voice_session_id r)
                           :filterMode (:filter_mode r)
                           :durationMs (:duration_ms r)
                           :droppedChunks (:dropped_chunks r)
                           :rmsDb (:rms_db r)
                           :snrDb (:snr_db r)
                           :createdAt (:created_at r)})
                        rows)}))
