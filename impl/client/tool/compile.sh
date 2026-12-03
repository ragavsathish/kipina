#!/usr/bin/env bash
# Regenerates tokens.cljd from docs/plan/tokens.json and compiles ClojureDart -> Dart.
# Includes a clean local workaround for Tensegritics/ClojureDart#389 (Flutter 3.50 drops
# stdin in `flutter pub run`, so analyzer.dart is launched via `dart pub run`).
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.local/bin:$PATH"

bb tool/gen_tokens.bb

CLJD_SHA=$(grep -oE '[0-9a-f]{40}' deps.edn | head -n 1)
GITLIB="$HOME/.gitlibs/libs/tensegritics/clojuredart/$CLJD_SHA"
if [ ! -d "$GITLIB" ]; then
  clojure -P -M:cljd
fi

WORK="/tmp/cljd-dart314-$CLJD_SHA"
if [ ! -d "$WORK" ]; then
  cp -R "$GITLIB" "$WORK"
  chmod -R u+w "$WORK"
  python3 - "$WORK/clj/src/cljd/build.clj" <<'PY'
import sys
p = sys.argv[1]
s = open(p).read()
old = '(some-> *deps* :cljd/opts :kind name)\n                                            "pub" "run" "bin/analyzer.dart" user-dir'
new = '"dart"\n                                            "pub" "run" "bin/analyzer.dart" user-dir'
if old in s:
    open(p, "w").write(s.replace(old, new, 1))
PY
fi

clojure -Sdeps "{:deps {tensegritics/clojuredart {:local/root \"$WORK\"}}}" -M:cljd compile
