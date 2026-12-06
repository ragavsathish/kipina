#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

export PORT="${PORT:-8921}"
export KIPINA_HOST="${KIPINA_HOST:-127.0.0.1}"

if [[ ! -f "dist/kipina/main.mjs" ]]; then
  npm run build
fi

exec node dist/kipina/main.mjs
