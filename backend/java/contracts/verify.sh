#!/usr/bin/env bash
# Compare every migrated operation with FastAPI on disposable databases. Needs packaged services, a local MongoDB on
# loopback and backend/python/requirements.txt. Pass --write to record a reviewed change in the matrix. No provider is reachable: payments use a loopback fixture, mail and AI are off.
set -euo pipefail
cd "$(dirname "$0")"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
export PYTHONDONTWRITEBYTECODE=1
python3 messages.py
python3 ../access_fixtures.py
part() {
  local name=$1
  shift
  if ! python3 run.py "$@" --out "$out/$name.json" --logs "$out/logs-$name" >"$out/$name.log" 2>&1; then
    tail -60 "$out/$name.log"
    return 1
  fi
  tail -1 "$out/$name.log"
}
pids=()
# Each part has its own databases and services. The groups keep fixtures of one flow away from another.
parts=("sweep --only sweep"
  "billing --only flows --scenario certification,energy,auditors,money,payouts --books"
  "site --only flows --scenario settings,forms,content,overview,register,administrators,workspace,team,collaboration,leaving,sessions"
  "drafts --only flows --scenario drafting,workbooks,files")
at_once=1
if (($(nproc) >= 4)); then at_once=2; fi
for item in "${parts[@]}"; do
  read -ra args <<<"$item"
  part "${args[@]}" &
  pids+=($!)
  if ((${#pids[@]} == at_once)); then
    for pid in "${pids[@]}"; do wait "$pid"; done
    pids=()
  fi
done
for pid in "${pids[@]}"; do wait "$pid"; done
python3 matrix.py "${1:---check}" --results "$out"/*.json
