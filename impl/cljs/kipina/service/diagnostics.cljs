(ns kipina.service.diagnostics
  (:require [kipina.store :as store]))

(def ALLOWED_FILTERS #{"raw" "voxlock" "rnnoise"})

(defn row->diagnostic [r]
  {:diagId (.-id r)
   :id (.-id r)
   :voiceSessionId (.-voice_session_id r)
   :conversationId (.-conversation_id r)
   :filter (.-filter_name r)
   :durationMs (.-duration_ms r)
   :droppedChunks (.-dropped_chunks r)
   :rmsDb (.-rms_db r)
   :snrDb (.-snr_db r)
   :vad (store/parse-json-safe (.-vad_json r) [])
   :waveform (store/parse-json-safe (.-waveform_json r) [])
   :seq (.-seq r)
   :createdAt (.-created_at r)})

(defn get-filter [store owner-id]
  (let [row (.get (.prepare (.-db store) "SELECT filter_name FROM audio_settings WHERE owner_id = ?") owner-id)]
    (if row (.-filter_name row) "voxlock")))

(defn select-filter [store owner-id filter-name]
  (let [f (.trim (.toLowerCase (str (or filter-name ""))))]
    (if-not (contains? ALLOWED_FILTERS f)
      {:ok false
       :status 400
       :error "InvalidAudioFilter"
       :message "Supported audio filters are raw, voxlock, and rnnoise."}
      ((.-withTx store)
       (fn [tx-db]
         (let [ts (store/now-iso)]
           (.run (.prepare tx-db "INSERT OR REPLACE INTO audio_settings (owner_id, filter_name, updated_at) VALUES (?, ?, ?)")
                 owner-id f ts)
           ((.-appendEvent store) owner-id "diagnostics" owner-id "AudioFilterSelected"
                                  #js {:filter f})
           {:ok true
            :status 200
            :filter f
            :message (str "Selected audio filter " f ".")}))))))

(defn record-on-voice-stop-tx! [store tx-db owner-id voice-session-id conversation-id duration-ms]
  (let [filter-row (.get (.prepare tx-db "SELECT filter_name FROM audio_settings WHERE owner_id = ?") owner-id)
        filter-name (if filter-row (.-filter_name filter-row) "voxlock")
        max-seq-row (.get (.prepare tx-db "SELECT COALESCE(MAX(seq), 0) AS m FROM audio_diagnostics WHERE owner_id = ?") owner-id)
        seq (inc (.-m max-seq-row))
        diag-id (str "diag-" voice-session-id)
        ts (store/now-iso)
        dur (max 120 (or duration-ms 1200))
        snr (cond (= filter-name "voxlock") 24.5 (= filter-name "rnnoise") 21.8 :else 14.2)
        rms (cond (= filter-name "voxlock") -18.4 (= filter-name "rnnoise") -19.2 :else -22.5)
        vad #js [#js {:startMs 0 :endMs (js/Math.round (* dur 0.72)) :active true}
                 #js {:startMs (js/Math.round (* dur 0.72)) :endMs dur :active false}]
        waveform #js [0.18 0.42 0.76 0.61 0.84 0.53 0.31 0.67 0.79 0.45 0.22 0.14]]
    (.run (.prepare tx-db "INSERT OR REPLACE INTO audio_diagnostics (id, owner_id, voice_session_id, conversation_id, filter_name, duration_ms, dropped_chunks, rms_db, snr_db, vad_json, waveform_json, created_at, seq) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?)")
          diag-id owner-id voice-session-id conversation-id filter-name dur rms snr
          (js/JSON.stringify vad) (js/JSON.stringify waveform) ts seq)
    ((.-appendEvent store) owner-id "diagnostics" diag-id "AudioDiagnosticRecorded"
                           #js {:diagId diag-id
                                :voiceSessionId voice-session-id
                                :conversationId conversation-id
                                :filter filter-name
                                :durationMs dur
                                :droppedChunks 0
                                :rmsDb rms
                                :snrDb snr
                                :vad vad
                                :waveform waveform
                                :seq seq})
    (let [all-rows (.all (.prepare tx-db "SELECT id FROM audio_diagnostics WHERE owner_id = ? ORDER BY seq ASC") owner-id)
          evict-count (- (.-length all-rows) 5)]
      (when (> evict-count 0)
        (doseq [i (range evict-count)]
          (let [evict-id (.-id (aget all-rows i))]
            (.run (.prepare tx-db "DELETE FROM audio_diagnostics WHERE id = ? AND owner_id = ?") evict-id owner-id)
            ((.-appendEvent store) owner-id "diagnostics" evict-id "AudioDiagnosticEvicted"
                                   #js {:diagId evict-id :reason "retention-5-sessions"})))))
    diag-id))

(defn list-diagnostics [store owner-id]
  (let [db (.-db store)
        filter-name (get-filter store owner-id)
        rows (.all (.prepare db "SELECT * FROM audio_diagnostics WHERE owner_id = ? ORDER BY seq DESC LIMIT 5") owner-id)]
    {:filter filter-name
     :retentionLimit 5
     :diagnostics (.map rows row->diagnostic)}))
