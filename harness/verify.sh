#!/usr/bin/env bash
# Lean Daily Loop gate for Kipinä (~60s):
# 1. Module A: Discovery firewall, slice grounding, anti-bloat
# 2. Module B: Affordances + DTCG tokens + checklist derivation (via side-repo loyly if present)
# 3. Module D: impl/test.sh (once impl/ exists)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOYLY="${LOYLY_DIR:-$ROOT/../loyly}"

"$ROOT/harness/check-docs.sh"

echo "=== Allium behavioral specs (specs/) ==="
if command -v allium >/dev/null 2>&1; then
  allium check "$ROOT/specs"
else
  for f in "$ROOT"/specs/*.allium; do
    [ -f "$f" ] || continue
    head -n 1 "$f" | grep -q '^-- allium: 3$' || { echo "FAIL: $f missing '-- allium: 3' header" >&2; exit 1; }
    echo "  ok  $(basename "$f") (header verified; install 'allium' CLI for full typecheck)"
  done
fi

echo "=== Event Model (specs/events.edn) ==="
bb "$ROOT/harness/check-event-model.bb"

echo "=== Requirements Correlation (specs/requirements.edn <-> specs/events.edn) ==="
bb "$ROOT/harness/check-requirements.bb"

if [ -x "$LOYLY/bin/loyly-clj" ]; then
  echo "=== Side-repo Loyly checks ($LOYLY) ==="
  for aff in "$ROOT"/docs/plan/*/affordances.yaml; do
    [ -f "$aff" ] || continue
    "$LOYLY/bin/loyly-clj" affordances check "$aff"
  done
  "$LOYLY/bin/loyly-clj" gen-checklist --root "$ROOT" --out /tmp/kipina-checklist.json
fi

if [ -x "$ROOT/impl/test.sh" ]; then
  echo "=== Product tests (impl/test.sh) ==="
  (cd "$ROOT/impl" && ./test.sh)
else
  echo "=== Product impl/ not built yet (spec-first cut OK) ==="
fi

echo "verify OK"
