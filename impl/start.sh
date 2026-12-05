#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"

export PORT="${PORT:-8901}"
export KIPINA_HOST="${KIPINA_HOST:-0.0.0.0}"
export KIPINA_DB_PATH="${KIPINA_DB_PATH:-/tmp/kipina-data/kipina.db}"

mkdir -p "$(dirname "$KIPINA_DB_PATH")"

exec clojure -M -m kipina.main
