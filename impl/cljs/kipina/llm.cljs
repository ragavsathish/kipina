(ns kipina.llm
  "Live @earendil-works/pi-ai LLM adapter for Kipinä Core (Bounded Contexts #2 & #3).
   - Configured via KIPINA_LLM_PROVIDER (e.g. 'anthropic', 'openai', 'google', 'faux'),
     KIPINA_LLM_MODEL, and optional KIPINA_LLM_API_KEY (otherwise pi-ai resolves standard
     provider env vars such as ANTHROPIC_API_KEY, OPENAI_API_KEY, GEMINI_API_KEY).
   - Falls back cleanly to deterministic local replies when unconfigured or offline."
  (:require ["@earendil-works/pi-ai" :refer [createModels contentText
                                             fauxProvider fauxAssistantMessage]]))

(def ^:private models-cache (atom nil))

(defn- get-models []
  (or @models-cache
      (let [m (createModels)]
        (reset! models-cache m)
        m)))

(defn llm-status []
  (let [provider (.trim (str (or (.-KIPINA_LLM_PROVIDER js/process.env) "")))
        model-id (.trim (str (or (.-KIPINA_LLM_MODEL js/process.env) "")))]
    (if (= provider "")
      #js {:configured false :mode "local-fallback"}
      #js {:configured true
           :mode "pi-ai"
           :provider provider
           :model (if (= model-id "") "default" model-id)})))

(defn- build-system-prompt [db owner-id modality]
  (let [notes (.all (.prepare db "SELECT title, summary FROM knowledge_notes WHERE owner_id = ? AND status = 'confirmed' ORDER BY created_at DESC LIMIT 8")
                    owner-id)
        note-lines (.join (.map notes (fn [n] (str "- " (.-title n) ": " (.-summary n)))) "\n")]
    (str "You are Kipinä, a private voice-first thinking companion and bi-temporal Digital Twin for an Audience of One.\n"
         "Current turn modality: " modality ".\n"
         "Be concise, grounded, and direct.\n"
         (when (not= note-lines "")
           (str "\nConfirmed Digital Twin notes:\n" note-lines "\n")))))

(defn- build-messages [db owner-id conversation-id user-msg]
  (let [rows (.all (.prepare db "SELECT author, message FROM turns WHERE conversation_id = ? AND owner_id = ? AND aborted = 0 ORDER BY seq DESC LIMIT 10")
                   conversation-id owner-id)
        ordered (.reverse (.slice rows))
        msgs #js []]
    (doseq [r ordered]
      (let [role (if (= (.-author r) "assistant") "assistant" "user")]
        (.push msgs #js {:role role
                         :content (if (= role "assistant")
                                    #js [#js {:type "text" :text (.-message r)}]
                                    (.-message r))
                         :timestamp (js/Date.now)})))
    (.push msgs #js {:role "user" :content user-msg :timestamp (js/Date.now)})
    msgs))

(defn- resolve-model [models provider model-id]
  (let [all-models (if (.-getModels models)
                     (.getModels models provider)
                     #js [])]
    (or (when (and (not= model-id "") (.-getModel models))
          (.getModel models provider model-id))
        (when (and all-models (> (.-length all-models) 0))
          (if (= model-id "")
            (aget all-models 0)
            (or (.find all-models (fn [m] (= (.-id m) model-id)))
                (aget all-models 0)))))))

(defn ^:async generate-reply
  "Generate an assistant reply via @earendil-works/pi-ai when KIPINA_LLM_PROVIDER is set,
   otherwise fall back to fallback-fn. Never holds a SQLite write lock across async I/O."
  [db owner-id conversation-id user-msg modality fallback-fn]
  (let [provider (.trim (str (or (.-KIPINA_LLM_PROVIDER js/process.env) "")))
        model-id (.trim (str (or (.-KIPINA_LLM_MODEL js/process.env) "")))
        api-key (.trim (str (or (.-KIPINA_LLM_API_KEY js/process.env) "")))]
    (if (= provider "")
      {:reply (fallback-fn) :provider "local-fallback" :model "deterministic" :live false}
      (try
        (let [sys-prompt (build-system-prompt db owner-id modality)
              messages (build-messages db owner-id conversation-id user-msg)]
          (if (= provider "faux")
            ;; Exercise real @earendil-works/pi-ai completeSimple + contentText offline
            (let [models (createModels)
                  reg (fauxProvider #js {:provider "faux"
                                                 :models #js [#js {:id (if (= model-id "") "faux-kipina" model-id)}]})]
              (.setProvider models (.-provider reg))
              (.setResponses reg
                #js [(fauxAssistantMessage
                       (str "[pi-ai:faux] "
                            (if (= modality "voice") "Heard spoken turn: " "Reply: ")
                            user-msg))])
              (let [model (.getModel reg)
                    asst-msg (js-await (.completeSimple models model
                                                        #js {:systemPrompt sys-prompt
                                                             :messages messages}
                                                        #js {}))
                    txt (.trim (str (or (contentText (.-content asst-msg)) "")))]
                (if (not= txt "")
                  {:reply txt :provider "faux" :model (.-id model) :live true}
                  {:reply (fallback-fn) :provider "local-fallback" :model "deterministic" :live false})))
            ;; Real external provider via @earendil-works/pi-ai
            (let [models (get-models)
                  model (resolve-model models provider model-id)]
              (if-not model
                {:reply (fallback-fn) :provider "local-fallback" :model "unknown-model" :live false}
                (let [opts (if (not= api-key "") #js {:apiKey api-key} #js {})
                      asst-msg (js-await (.completeSimple models model
                                                          #js {:systemPrompt sys-prompt
                                                               :messages messages}
                                                          opts))
                      txt (.trim (str (or (contentText (.-content asst-msg)) "")))]
                  (if (not= txt "")
                    {:reply txt :provider provider :model (.-id model) :live true}
                    {:reply (fallback-fn) :provider "local-fallback" :model "empty-reply" :live false}))))))
        (catch :default _err
          {:reply (fallback-fn) :provider "local-fallback" :model "fallback-on-error" :live false})))))
