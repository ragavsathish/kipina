#!/bin/sh
set -eu
cd "$(dirname "$0")"
exec clojure -M -m kipina.core "${1:-${PORT:-3000}}"
