(ns kipina.cycle
  "Kipinä's adopted & customized Babashka Clojure cycle harness.
   Drives C3/C2/C1 clean-room prepare, seal, immutable score filing,
   and 3-layer OCI 1.1 provenance verification directly inside Kipinä."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.security MessageDigest]))

(def ^:private root
  (str (fs/absolutize (fs/parent (fs/parent *file*)))))

(def ^:private sha256-re #"^[0-9a-f]{64}$")
(def ^:private sha256-prefixed-re #"^sha256:[0-9a-f]{64}$")
(def ^:private commit40-re #"^[0-9a-f]{40}$")
(def ^:private pinned-base-re #"^[^\s]+@sha256:[0-9a-f]{64}$")
(def ^:private sqlite-magic "SQLite format 3\u0000")

(def ^:private media-prov-artifact "application/vnd.loyly.pi-provenance.v1")
(def ^:private media-prov-json "application/vnd.loyly.cycle-provenance.v1+json")
(def ^:private media-audit-sqlite "application/vnd.loyly.pi-cycle-audit.v1+sqlite3")
(def ^:private media-session-sqlite "application/vnd.loyly.pi-session-lineage.v1+sqlite3")
(def ^:private empty-cfg-digest "sha256:44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a")

(defn- die! [msg]
  (binding [*out* *err*] (println (str "kipina-cycle error: " msg)))
  (System/exit 1))

(defn- check! [ok? msg]
  (when-not ok? (throw (ex-info msg {}))))

(defn- sha256-bytes [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.update md bs)
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- file-sha256 [path]
  (sha256-bytes (fs/read-all-bytes path)))

(defn- read-json [path]
  (json/parse-string (slurp (str path))))

(defn- write-json! [path data]
  (fs/create-dirs (fs/parent path))
  (spit (str path) (str (json/generate-string data {:pretty true}) "\n")))

(defn- sh-out! [dir & cmd]
  (let [res @(p/process (vec cmd) {:dir (str dir) :out :string :err :string})]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "command failed: " (str/join " " cmd) "\n" (:err res)) res)))
    (str/trim (:out res))))

(defn derive-checklist
  "Derive ordered checklist items from docs/plan/*/spec.feature (or harness/simulators/spec.feature for :simulators)."
  ([repo-root] (derive-checklist repo-root "c3"))
  ([repo-root scope]
   (if (= scope "simulators")
     (let [spec (str (fs/path repo-root "harness" "simulators" "spec.feature"))
           txt (slurp spec)
           items (vec
                  (for [[_ id title] (re-seq #"@(item-sim-\d+)\s*\n\s*Scenario:\s*(.+)" txt)]
                    {"id" id "slice" "simulators-world" "title" (str/trim title)}))]
       (check! (seq items) (str "no @item-sim-NNN scenarios found in " spec))
       {"schema" "kipina.checklist.v1"
        "total" (count items)
        "slices" ["simulators-world"]
        "items" items})
     (let [plan-dir (fs/path repo-root "docs" "plan")
           specs (sort (map str (fs/glob plan-dir "*/spec.feature")))
           items (vec
                  (for [spec specs
                        :let [slice (fs/file-name (fs/parent spec))
                              txt (slurp spec)]
                        [_ id title] (re-seq #"@(item-\d+-\d+)\s*\n\s*Scenario:\s*(.+)" txt)]
                    {"id" id "slice" slice "title" (str/trim title)}))]
       (check! (seq items) (str "no @item-NN-NNN scenarios found under " plan-dir))
       {"schema" "kipina.checklist.v1"
        "total" (count items)
        "slices" (vec (distinct (map #(get % "slice") items)))
        "items" items}))))

(def ^:private simulator-regen-files
  ["harness/simulators/llm-sim.mjs"
   "harness/simulators/acp-sim.mjs"
   "harness/simulators/tailscale-sim.mjs"
   "harness/simulators/mattermost-sim.mjs"
   "harness/simulators/compose.yml"])

(defn prepare-cycle!
  "Prepare a clean-room fenced directory for cycle <cc> from clean git HEAD."
  [{:keys [repo cc scope delete-files scratch builder-model grader-model]
    :or {repo root scope "c3" builder-model "pro" grader-model "flash"}}]
  (check! (re-matches #"^([0-9]{2}|sim-[0-9]{2})$" (str cc)) "cycle must be NN or sim-NN (e.g. 07, sim-02)")
  (check! (#{"c3" "c2" "c1" "simulators"} scope) "scope must be c3, c2, c1, or simulators")
  (let [dirty (sh-out! repo "git" "status" "--porcelain")]
    (check! (str/blank? dirty) (str "refusing to prepare cycle on dirty working tree:\n" dirty)))
  (let [source-sha (sh-out! repo "git" "rev-parse" "HEAD")
        scratch-dir (or scratch (str "/tmp/kipina-cycle-" cc))
        fenced-dir (str (fs/path scratch-dir "fenced"))
        orig-dir (str (fs/path scratch-dir "orig-check"))
        targets (if (and (= scope "simulators") (empty? delete-files))
                  simulator-regen-files
                  (vec delete-files))]
    (fs/delete-tree scratch-dir)
    (fs/create-dirs fenced-dir)
    (fs/create-dirs orig-dir)
    (sh-out! repo "bash" "-c" (str "git archive " source-sha " | tar -x -C " fenced-dir))
    (sh-out! repo "bash" "-c" (str "git archive " source-sha " impl/cljs | tar -x -C " orig-dir))
    (fs/delete-tree (fs/path fenced-dir "impl" "dist"))
    (fs/delete-tree (fs/path fenced-dir "harness" "cycles"))
    (doseq [rel targets]
      (let [target (fs/path fenced-dir rel)]
        (check! (fs/exists? target) (str "cannot delete missing path in fenced room: " rel))
        (fs/delete-tree target)))
    (let [nm-src (fs/path repo "impl" "node_modules")
          nm-dst (fs/path fenced-dir "impl" "node_modules")
          dist-src (fs/path repo "impl" "dist")
          dist-dst (fs/path fenced-dir "impl" "dist")]
      (when (and (fs/exists? nm-src) (not (fs/exists? nm-dst)))
        (fs/create-sym-link nm-dst nm-src))
      (when (and (= scope "simulators") (fs/exists? dist-src) (not (fs/exists? dist-dst)))
        (fs/create-sym-link dist-dst dist-src)))
    (let [cl (derive-checklist fenced-dir scope)
          contract {"cycle" cc
                    "approved" true
                    "regen_scope" (case scope
                                    "c3" "C3-bounded-context"
                                    "c2" "C2-container"
                                    "simulators" "simulators-world"
                                    "C1-whole-app")
                    "regenerated_files" targets
                    "ratification_scope" (if (= scope "simulators") "whole-simulators-world" "whole-system")
                    "source_repo" "ragavsathish/kipina"
                    "source_commit" source-sha
                    "slices" (get cl "slices")
                    "item_count" (get cl "total")
                    "models" {"builder" builder-model "grader" grader-model}}]
      (write-json! (fs/path scratch-dir "checklist.json") cl)
      (write-json! (fs/path scratch-dir "contract.json") contract)
      {"ok" true
       "cycle" cc
       "source_commit" source-sha
       "scratch" scratch-dir
       "fenced" fenced-dir
       "item_count" (get cl "total")
       "deleted" targets})))

(defn seal-cycle!
  "Verify zero frozen sibling drift (when C3 regenerated_files declared) and seal deterministic candidate.tar.gz."
  [{:keys [cc scratch]}]
  (let [scratch-dir (or scratch (str "/tmp/kipina-cycle-" cc))
        contract (read-json (fs/path scratch-dir "contract.json"))
        fenced-dir (str (fs/path scratch-dir "fenced"))
        orig-dir (str (fs/path scratch-dir "orig-check"))
        scope (get contract "regen_scope")
        allowed (set (get contract "regenerated_files" []))]
    (when (and (= "C3-bounded-context" scope) (seq allowed))
      (let [res @(p/process ["diff" "-rq" (str (fs/path orig-dir "impl" "cljs")) (str (fs/path fenced-dir "impl" "cljs"))]
                            {:out :string :err :string})
            drifted (remove (fn [line]
                              (or (str/blank? line)
                                  (some #(str/includes? line (fs/file-name %)) allowed)))
                            (str/split-lines (:out res)))]
        (check! (empty? drifted) (str "frozen sibling drift detected:\n" (str/join "\n" drifted)))))
    (let [tar-path (str (fs/path scratch-dir "candidate.tar.gz"))
          tar-entries (if (= "simulators-world" scope)
                        simulator-regen-files
                        ["impl/cljs" "impl/resources" "impl/package.json" "impl/package-lock.json" "impl/squint.edn" "bin/kipina-pull-raw"])]
      (apply sh-out! fenced-dir "tar" "--sort=name" "--mtime=UTC 2026-01-01" "--owner=0" "--group=0" "--numeric-owner"
             "-czf" tar-path tar-entries)
      (let [sha (file-sha256 tar-path)]
        (spit (str (fs/path scratch-dir "candidate.sha256")) (str sha "\n"))
        {"ok" true "cycle" cc "candidate_sha256" sha "candidate_tar" tar-path}))))

(defn file-score!
  "Validate verdicts against checklist and file immutable harness/cycles/<CC>/scores.json (refuses overwrite)."
  [{:keys [repo cc verdicts-path scratch] :or {repo root}}]
  (let [cycle-dir (fs/path repo "harness" "cycles" cc)
        scores-file (fs/path cycle-dir "scores.json")]
    (check! (not (fs/exists? scores-file))
            (str "refusing to overwrite immutable scores.json: " scores-file))
    (let [scratch-dir (or scratch (str "/tmp/kipina-cycle-" cc))
          cl (read-json (fs/path scratch-dir "checklist.json"))
          verdicts-doc (read-json verdicts-path)
          v-items (if (vector? verdicts-doc) verdicts-doc (get verdicts-doc "items" []))
          expected-ids (set (map #(get % "id") (get cl "items")))
          by-id (into {} (map (juxt #(get % "id") identity)) v-items)]
      (check! (= expected-ids (set (keys by-id)))
              (str "verdicts item IDs do not match checklist (missing="
                   (count (remove (set (keys by-id)) expected-ids))
                   ", unknown=" (count (remove expected-ids (keys by-id))) ")"))
      (doseq [[id entry] by-id]
        (check! (#{"pass" "fail"} (get entry "verdict"))
                (str "invalid verdict for " id ": " (get entry "verdict"))))
      (let [total (count expected-ids)
            passed (count (filter #(= "pass" (get % "verdict")) (vals by-id)))
            scores {"cycle" cc
                    "score" (str passed "/" total)
                    "passed" passed
                    "total" total
                    "passRate" (double (/ passed total))}]
        (fs/create-dirs cycle-dir)
        (doseq [f ["contract.json" "checklist.json" "candidate.sha256"]]
          (let [src (fs/path scratch-dir f)]
            (when (fs/regular-file? src)
              (fs/copy src (fs/path cycle-dir f) {:replace-existing true}))))
        (fs/copy verdicts-path (fs/path cycle-dir "verdicts.json") {:replace-existing true})
        (write-json! scores-file scores)
        (assoc scores "ok" true "cycle_dir" (str cycle-dir))))))

(defn- verify-blob! [layout-dir desc label]
  (let [digest (get desc "digest")
        expected-size (get desc "size")]
    (check! (and (string? digest) (re-matches sha256-prefixed-re digest))
            (str label " digest must be sha256:<64-hex>"))
    (let [hex (subs digest 7)
          p (fs/path layout-dir "blobs" "sha256" hex)]
      (check! (fs/regular-file? p) (str "missing OCI blob for " label ": " digest))
      (let [actual-hex (file-sha256 p)
            actual-size (fs/size p)]
        (check! (= actual-hex hex) (str "blob digest mismatch for " label))
        (check! (or (nil? expected-size) (= actual-size expected-size)) (str "blob size mismatch for " label))
        {:path p :hex hex :digest digest :size actual-size}))))

(defn- assert-sqlite! [p]
  (let [bs (fs/read-all-bytes p)]
    (check! (and (>= (alength bs) 16)
                 (str/starts-with? (String. bs 0 16 "ISO-8859-1") sqlite-magic))
            (str "invalid SQLite format 3 header: " p))))

(defn verify-oci-cycle
  "Verify harness/cycles/<CC>/oci.json and OCI 1.1 provenance layout (with optional --require-sessions)."
  [{:keys [repo cc require-sessions?] :or {repo root require-sessions? false}}]
  (let [dir (fs/path repo "harness" "cycles" cc)
        oci-path (fs/path dir "oci.json")
        cl-path (fs/path dir "checklist.json")
        sc-path (fs/path dir "scores.json")
        prov-dir (fs/path dir "oci-provenance")]
    (doseq [p [oci-path cl-path sc-path]]
      (check! (fs/regular-file? p) (str "missing filed artifact: " p)))
    (let [receipt (read-json oci-path)
          pushed? (get receipt "pushed")
          img-digest (get receipt "image_digest")]
      (check! (= "loyly.cycle-oci.v1" (get receipt "schema")) "oci.json schema must be loyly.cycle-oci.v1")
      (check! (= cc (get receipt "cycle")) "oci.json cycle mismatch")
      (check! (re-matches commit40-re (str (get receipt "source_commit"))) "source_commit must be 40 hex")
      (check! (re-matches pinned-base-re (str (get receipt "base_image"))) "base_image must be digest-pinned")
      (check! (re-matches sha256-prefixed-re (str (get receipt "image_id"))) "image_id must be sha256:<64-hex>")
      (check! (boolean? pushed?) "pushed must be boolean")
      (check! (or (not pushed?) (and (string? img-digest) (re-matches sha256-prefixed-re img-digest)))
              "pushed: true requires registry image_digest")
      (check! (= (file-sha256 cl-path) (get receipt "checklist_sha256")) "checklist_sha256 mismatch")
      (check! (= (file-sha256 sc-path) (get receipt "scores_sha256")) "scores_sha256 mismatch")
      (let [layout-meta (read-json (fs/path prov-dir "oci-layout"))
            _ (check! (= "1.0.0" (get layout-meta "imageLayoutVersion")) "unsupported oci-layout version")
            descs (filter #(= media-prov-artifact (get % "artifactType"))
                          (get (read-json (fs/path prov-dir "index.json")) "manifests" []))
            _ (check! (seq descs) "no pi-provenance referrer manifest in index.json")
            mblob (verify-blob! prov-dir (last descs) "provenance manifest")
            manifest (read-json (:path mblob))
            cfg (verify-blob! prov-dir (get manifest "config") "empty config")
            _ (check! (= empty-cfg-digest (:digest cfg)) "empty config digest mismatch")
            subject-digest (get-in manifest ["subject" "digest"])
            _ (check! (= (get receipt "image_id") subject-digest) "provenance subject.digest differs from oci.json image_id")
            layers (mapv (fn [l]
                           (let [mt (get l "mediaType")
                                 vb (verify-blob! prov-dir l mt)]
                             (when (#{media-audit-sqlite media-session-sqlite} mt)
                               (assert-sqlite! (:path vb)))
                             (assoc vb :media-type mt)))
                         (get manifest "layers" []))
            by-mt (into {} (map (juxt :media-type identity)) layers)
            has-prov (contains? by-mt media-prov-json)
            has-audit (contains? by-mt media-audit-sqlite)
            has-session (contains? by-mt media-session-sqlite)]
        (check! (and has-prov has-audit) "provenance layout missing provenance.json or cycle-audit.sqlite")
        (when require-sessions?
          (check! has-session "provenance layout missing required session-lineage.sqlite (--require-sessions)"))
        {"ok" true
         "cycle" cc
         "score" (get receipt "score")
         "image" (get receipt "image")
         "image_id" (get receipt "image_id")
         "pushed" pushed?
         "provenance_manifest_digest" (:digest mblob)
         "layer_count" (count layers)
         "has_session_lineage" has-session}))))

(defn self-check! []
  (let [cl (derive-checklist root)]
    (check! (>= (get cl "total") 32) (str "expected >=32 checklist items, got " (get cl "total")))
    (let [v5 (verify-oci-cycle {:repo root :cc "05" :require-sessions? true})
          v6 (verify-oci-cycle {:repo root :cc "06" :require-sessions? true})
          ;; Verify immutable score refusal on existing Cycle 06
          refused-overwrite? (try
                               (file-score! {:repo root :cc "06" :verdicts-path (str (fs/path root "harness" "cycles" "06" "verdicts.json"))})
                               false
                               (catch Exception e
                                 (str/includes? (.getMessage e) "immutable scores.json")))]
      (check! refused-overwrite? "immutable scores.json overwrite was NOT refused!")
      {"ok" true
       "harness" "kipina-cycle.clj"
       "checklist_items" (get cl "total")
       "cycle_05" v5
       "cycle_06" v6
       "immutable_score_guard" true})))

(defn- parse-flag-args [args]
  (loop [xs args opts {:delete []} pos []]
    (if (empty? xs)
      (assoc opts :pos pos)
      (let [[a b & more] xs]
        (case a
          "--out" (recur more (assoc opts :out b) pos)
          "--scope" (recur more (assoc opts :scope b) pos)
          "--delete" (recur more (update opts :delete conj b) pos)
          "--scratch" (recur more (assoc opts :scratch b) pos)
          "--verdicts" (recur more (assoc opts :verdicts b) pos)
          "--require-sessions" (recur (rest xs) (assoc opts :require-sessions? true) pos)
          (recur (rest xs) opts (conj pos a)))))))

(defn -main [& args]
  (let [[cmd & rest-args] args
        opts (parse-flag-args rest-args)]
    (try
      (let [res (case cmd
                  "checklist" (let [cl (derive-checklist root)]
                                (when (:out opts) (write-json! (:out opts) cl))
                                cl)
                  "prepare" (prepare-cycle! {:cc (first (:pos opts))
                                             :scope (or (:scope opts) "c3")
                                             :delete-files (:delete opts)
                                             :scratch (:scratch opts)})
                  "seal" (seal-cycle! {:cc (first (:pos opts)) :scratch (:scratch opts)})
                  "score" (file-score! {:cc (first (:pos opts)) :verdicts-path (:verdicts opts) :scratch (:scratch opts)})
                  "verify-oci" (verify-oci-cycle {:cc (first (:pos opts)) :require-sessions? (boolean (:require-sessions? opts))})
                  "check" (self-check!)
                  (die! "usage: bin/kipina-cycle <checklist|prepare|seal|score|verify-oci|check> [args]"))]
        (println (json/generate-string res {:pretty true})))
      (catch Exception e
        (die! (.getMessage e))))))

(when (= *file* (System/getProperty "babashka.file"))
  (apply -main *command-line-args*))
