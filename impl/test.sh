#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

echo "[1/4] Compiling Squint CLJS..."
npm run build

echo "[2/4] Checking anti-bloat ceiling (<1 MB per source/dist file)..."
large_files=$(find "$DIR" -path "$DIR/node_modules" -prune -o -type f -size +1048576c -print)
if [[ -n "$large_files" ]]; then
  echo "ERROR: Found files >1MB under impl/: $large_files" >&2
  exit 1
fi

echo "[3/4] Running Node test suite (all 33 items, race, SIGKILL pi-durable, ACP, W3C/Raw export, Mattermost bridge)..."
node --test test/run-tests.mjs

echo "[4/4] Running Playwright live browser E2E (6 routes x desktop/tablet/mobile)..."
python3 test/e2e-playwright.py

echo "ALL KIPINÄ TESTS PASSED."
