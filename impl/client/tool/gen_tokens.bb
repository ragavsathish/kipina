#!/usr/bin/env bb
;; Generates impl/client/src/kipina/client/tokens.cljd directly from
;; docs/plan/tokens.json (DTCG 2025.10 awp-v2 Pi Design System v1.2.0).
(require '[cheshire.core :as json]
         '[clojure.string :as str])

(def tokens-path "../../docs/plan/tokens.json")
(def out-path "src/kipina/client/tokens.cljd")

(def tokens (json/parse-string (slurp tokens-path)))

(defn hex->argb [hex]
  (str "0xFF" (str/upper-case (subs hex 1))))

(defn color-def [k]
  (let [hex (get-in tokens ["color" k "$value" "hex"])]
    (when-not hex (throw (ex-info (str "Missing color token: " k) {:key k})))
    (format "(def %s (m/Color. %s))" k (hex->argb hex))))

(defn dim-def [k]
  (let [v (get-in tokens [k "$value" "value"])]
    (when-not v (throw (ex-info (str "Missing dim token: " k) {:key k})))
    (format "(def %s %.1f)" k (double v))))

(def color-keys
  ["canvas" "surface" "surface-raised" "border" "border-strong"
   "text" "text-muted" "accent" "accent-strong" "accent-text"
   "info" "warning" "danger" "focus"
   "light-canvas" "light-surface" "light-surface-raised" "light-border" "light-border-strong"
   "light-text" "light-text-muted" "light-accent" "light-accent-strong" "light-accent-text"
   "light-info" "light-warning" "light-danger" "light-focus"])

(def dim-keys
  ["radius" "radius-sm" "radius-lg" "size-touch" "size-icon" "size-header"
   "space-1" "space-2" "space-3" "space-4" "space-5" "space-6"])

(def font-family (first (get-in tokens ["font-family" "$value"])))

(def content
  (str "(ns kipina.client.tokens\n"
       "  \"Generated from docs/plan/tokens.json (awp-v2 Pi Design System v1.2.0). Do not edit by hand.\"\n"
       "  (:require [\"package:flutter/material.dart\" :as m]))\n\n"
       "(def font-family " (pr-str font-family) ")\n\n"
       (str/join "\n" (map color-def color-keys)) "\n\n"
       (str/join "\n" (map dim-def dim-keys)) "\n\n"
       "(defn palette [dark?]\n"
       "  (if dark?\n"
       "    {:canvas canvas :surface surface :surface-raised surface-raised\n"
       "     :border border :border-strong border-strong :text text :text-muted text-muted\n"
       "     :accent accent :accent-strong accent-strong :accent-text accent-text\n"
       "     :info info :warning warning :danger danger :focus focus}\n"
       "    {:canvas light-canvas :surface light-surface :surface-raised light-surface-raised\n"
       "     :border light-border :border-strong light-border-strong :text light-text :text-muted light-text-muted\n"
       "     :accent light-accent :accent-strong light-accent-strong :accent-text light-accent-text\n"
       "     :info light-info :warning light-warning :danger light-danger :focus light-focus}))\n"))

(spit out-path content)
(println "Generated" out-path "from" tokens-path)
