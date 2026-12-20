#!/bin/sh
set -eu
cd "$(dirname "$0")"
clojure -M -e '(require (quote kipina.core-test) (quote kipina.canvas-test) (quote kipina.agent-test) (quote kipina.mattermost-test)) (let [r (clojure.test/run-tests (quote kipina.core-test) (quote kipina.canvas-test) (quote kipina.agent-test) (quote kipina.mattermost-test))] (when (pos? (+ (:fail r) (:error r))) (System/exit 1)))'
