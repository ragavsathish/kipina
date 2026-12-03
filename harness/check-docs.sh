#!/usr/bin/env bash
# Module A Discovery gate:
# 1. Spec firewall: no implementation/stack vocabulary in docs/wiki/
# 2. Slice grounding: every docs/plan/<slice> is linked in docs/wiki/index.md
# 3. Anti-bloat: no vendored HTML/JS bundles >1 MB under impl/
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FAIL=0

echo "=== 1. Discovery Spec Firewall (docs/wiki/) ==="
FORBIDDEN='\b(React|Next\.js|Express|FastAPI|Django|Flutter|SQLite|Postgres|PostgreSQL|Redis|Docker|Kubernetes|k3d|Flux|Ansible|Grafana|Pipecat|Clojure|Python|TypeScript|Node\.js)\b'
if grep -rnE "$FORBIDDEN" "$ROOT/docs/wiki/"; then
  echo "FAIL: implementation vocabulary found in docs/wiki/" >&2
  FAIL=1
else
  echo "  ok  docs/wiki/ is stack-free"
fi

echo "=== 2. Discovery Slice Grounding (docs/plan/ -> docs/wiki/index.md) ==="
IDX="$ROOT/docs/wiki/index.md"
for d in "$ROOT"/docs/plan/*/; do
  [ -d "$d" ] || continue
  slug="$(basename "$d")"
  if ! grep -q "$slug" "$IDX"; then
    echo "FAIL: slice $slug is not linked in docs/wiki/index.md" >&2
    FAIL=1
  else
    echo "  ok  $slug grounded in docs/wiki/index.md"
  fi
done

echo "=== 3. Anti-Bloat Check (no >1 MB files in impl/) ==="
if [ -d "$ROOT/impl" ]; then
  BIG=$(find "$ROOT/impl" -type f -not -path '*/node_modules/*' -size +1024k)
  if [ -n "$BIG" ]; then
    echo "FAIL: vendored file(s) >1 MB found in impl/:" >&2
    echo "$BIG" >&2
    FAIL=1
  else
    echo "  ok  impl/ has zero >1 MB vendored files"
  fi
else
  echo "  ok  impl/ not created yet"
fi

exit "$FAIL"
