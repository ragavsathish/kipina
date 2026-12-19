(ns kipina.knowledge-ui
  (:require [kipina.ui :as ui]))

(defn page []
  (ui/render-html "public/knowledge.html"))
