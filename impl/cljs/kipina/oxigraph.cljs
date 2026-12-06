(ns kipina.oxigraph
  (:require [kipina.vocab :as vocab]))

(defn ^:async sync-notes! [oxigraph-url notes]
  (when (and oxigraph-url (not= (.trim (str oxigraph-url)) ""))
    (let [nquads (vocab/export-nquads notes)
          base (.replace (.trim (str oxigraph-url)) (js/RegExp. "/+$") "")]
      (when (not= nquads "")
        (try
          (let [res (js-await (js/fetch (str base "/store")
                                        #js {:method "POST"
                                             :headers #js {"Content-Type" "application/n-quads"}
                                             :body nquads}))]
            (when-not (.-ok res)
              (js/console.warn (str "[kipina/oxigraph] sync status " (.-status res)))))
          (catch :default err
            (js/console.warn (str "[kipina/oxigraph] sync skipped: " (.-message err)))))))))
