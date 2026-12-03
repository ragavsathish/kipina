#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
exec bb -m kipina.server "${1:-8921}"
