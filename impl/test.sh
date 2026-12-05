#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"

echo "=== 1. Clojure Unit + Integration + Race + SIGKILL + Benchmark Tests ==="
clojure -M:test -e '
  (require (quote [clojure.test :as t])
           (quote [kipina.decider-test])
           (quote [kipina.event-store-port-test])
           (quote [kipina.semantic-vocab-test])
           (quote [kipina.integration-test]))
  (let [res (t/run-tests (quote kipina.decider-test)
                         (quote kipina.event-store-port-test)
                         (quote kipina.semantic-vocab-test)
                         (quote kipina.integration-test))]
    (when (or (pos? (:fail res)) (pos? (:error res)))
      (System/exit 1)))
'

echo "=== 2. Playwright Live Browser + WebMCP + Responsive E2E Tests ==="
if command -v playwright >/dev/null 2>&1 || python3 -c "import playwright" 2>/dev/null; then
  TEST_PORT=$((19000 + RANDOM % 1000))
  TEST_DB="/tmp/kipina-e2e-${TEST_PORT}.db"
  cleanup() {
    if [ -n "${SRV_PID:-}" ]; then
      kill "$SRV_PID" 2>/dev/null || true
      wait "$SRV_PID" 2>/dev/null || true
    fi
    rm -f "$TEST_DB" "${TEST_DB}-wal" "${TEST_DB}-shm"
  }
  trap cleanup EXIT

  PORT="$TEST_PORT" KIPINA_HOST="127.0.0.1" KIPINA_DB_PATH="$TEST_DB" ./start.sh >/tmp/kipina-e2e-server.log 2>&1 &
  SRV_PID=$!

  for _ in $(seq 1 80); do
    if curl -sf "http://127.0.0.1:${TEST_PORT}/health" >/dev/null 2>&1; then
      break
    fi
    sleep 0.2
  done
  curl -sf "http://127.0.0.1:${TEST_PORT}/health" >/dev/null

  python3 test/kipina/e2e_playwright.py "http://127.0.0.1:${TEST_PORT}"
else
  echo "  (Playwright not installed; skipping browser E2E)"
fi

echo "=== All Kipinä tests passed ==="
