#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

bb -e '(require (quote [clojure.test :as t]) (quote [kipina.core-test]) (quote [kipina.event-model-test])) (let [r (t/run-tests (quote kipina.core-test) (quote kipina.event-model-test))] (when (pos? (+ (:fail r) (:error r))) (System/exit 1)))'

clojure -M:grain -e '(require (quote [clojure.test :as t]) (quote [kipina.grain-test])) (let [r (t/run-tests (quote kipina.grain-test))] (shutdown-agents) (when (pos? (+ (:fail r) (:error r))) (System/exit 1)))'
