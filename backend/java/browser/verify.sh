#!/usr/bin/env bash
# Play all journeys in a real browser against FastAPI and Java, side by side. Needs packaged services, the production
# build of the frontend, a local MongoDB on loopback and the Python packages listed in README.md.
# Usage: verify.sh [folder for results and screenshots] [group ...]
# CW_SECOND_BUILD: another frontend build in front of Java, for example frontend/build-apps.
set -euo pipefail
cd "$(dirname "$0")"
out=${1:-$(mktemp -d)}
mkdir -p "$out"
shift || true
groups=("$@")
if ((${#groups[@]} == 0)); then groups=(control pages people projects energy finance); fi
export PYTHONDONTWRITEBYTECODE=1
failed=0
other=${CW_SECOND_BUILD:-}
for group in "${groups[@]}"; do
  echo "== $group"
  if [[ "$group" == editing || "$group" == kyc || "$group" == stages ]]; then  # Only Java plays. The first two need their own build, see README.md.
    python3 "$group.py" ${other:+--build "$other"} --shots "$out/shots" --logs "$out/logs-$group" || failed=1
    continue
  fi
  python3 main.py "$group" ${other:+--second-build "$other"} --out "$out/$group.json" --shots "$out/shots" --logs "$out/logs-$group" || failed=1
done
exit "$failed"
