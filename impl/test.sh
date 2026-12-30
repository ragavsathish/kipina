#!/bin/sh
set -eu
cd "$(dirname "$0")"
clojure -M -e '(require (quote clojure.test)) (let [ns-list (quote [kipina.core-test kipina.canvas-test kipina.agent-test kipina.mattermost-test kipina.http-test kipina.turns-test kipina.events-test kipina.whatsapp-test kipina.oauth-test])] (apply require ns-list) (let [r (apply clojure.test/run-tests ns-list) failed? (pos? (+ (:fail r) (:error r)))] (flush) (shutdown-agents) (System/exit (if failed? 1 0))))'
