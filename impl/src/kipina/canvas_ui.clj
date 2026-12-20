(ns kipina.canvas-ui
  (:require [kipina.ui :as ui]))

(defn page []
  (ui/render-html "public/canvas.html"))
