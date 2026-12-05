(ns kipina.tokens
  "DTCG 2025.10 design token loader and CSS variable compiler.
   Ensures 100% color parity with docs/plan/tokens.json across dark default and light mode."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(defn load-tokens
  "Load DTCG tokens.json from classpath resource or fallback file."
  []
  (let [res (or (io/resource "tokens.json")
                (let [f (io/file "../docs/plan/tokens.json")]
                  (when (.exists f) f)))]
    (when-not res
      (throw (ex-info "tokens.json not found" {})))
    (json/parse-string (slurp res) true)))

(defonce tokens* (delay (load-tokens)))

(defn color-hex
  [token-key]
  (get-in @tokens* [:color token-key :$value :hex]))

(defn dim-css
  [token-key]
  (let [{:keys [value unit]} (get-in @tokens* [token-key :$value])]
    (str value unit)))

(defn dur-css
  [token-key]
  (let [{:keys [value unit]} (get-in @tokens* [token-key :$value])]
    (str value unit)))

(defn font-family-css
  []
  (let [fonts (get-in @tokens* [:font-family :$value])]
    (str/join ", " (map #(if (str/includes? % " ") (str "\"" % "\"") %) fonts))))

(def ^:private dark-color-keys
  [:canvas :surface :surface-raised :border :border-strong
   :text :text-muted :accent :accent-strong :accent-text
   :focus :info :warning :danger])

(defn css-variables
  "Generate :root (dark default) and [data-theme=\"light\"] CSS custom properties from tokens.json."
  []
  (let [dark-vars (for [k dark-color-keys]
                    (str "  --color-" (name k) ": " (color-hex k) ";"))
        light-vars (for [k dark-color-keys
                         :let [lk (keyword (str "light-" (name k)))
                               hex (or (color-hex lk) (color-hex k))]]
                     (str "  --color-" (name k) ": " hex ";"))
        light-accent-text (color-hex :light-accent-text)
        dims (for [k [:size-focus :size-header :size-touch :size-content :size-icon
                      :font-body :font-small :radius :radius-sm :radius-lg :radius-pill
                      :space-1 :space-2 :space-3 :space-4 :space-5 :space-6 :space-8 :space-10]]
               (str "  --" (name k) ": " (dim-css k) ";"))
        durs (for [k [:motion-fast :motion-standard]]
               (str "  --" (name k) ": " (dur-css k) ";"))]
    (str ":root {\n"
         (str/join "\n" dark-vars) "\n"
         (str/join "\n" dims) "\n"
         (str/join "\n" durs) "\n"
         "  --font-family: " (font-family-css) ";\n"
         "  --color-on-danger: " light-accent-text ";\n"
         "}\n"
         "[data-theme=\"light\"] {\n"
         (str/join "\n" light-vars) "\n"
         "  --color-on-danger: " light-accent-text ";\n"
         "}\n")))
