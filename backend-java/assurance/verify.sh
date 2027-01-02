#!/usr/bin/env bash
# Run the Phase 06 checks one after another. Every part writes RESULTS/<part>.json. See README.md.
#   verify.sh RESULTS [part ...]     parts: alerts security resilience recovery load
#   CW_MONGO_CONTAINER               container of MongoDB. It is used for mongodump and gets the same single processor as the services
set -uo pipefail
results=$(realpath -m "${1:?Name a folder for the results}")
shift
parts=("$@")
((${#parts[@]})) || parts=(alerts security resilience recovery load)
cd "$(dirname "$0")"
mkdir -p "$results"
export PYTHONDONTWRITEBYTECODE=1
box=${CW_MONGO_CONTAINER:-}
broken=()

run() {
  local part=$1
  shift
  echo "== $part"
  "$@" --out "$results/$part.json" --logs "$results/logs-$part" || broken+=("$part")
}

for part in "${parts[@]}"; do
  case $part in
    alerts)
      echo '== alerts'
      image=$(python3 -c 'from resilience import IMAGES; print(IMAGES["prometheus"])')
      if docker run --rm -v "$PWD/../monitoring:/w:ro" -w /w --entrypoint promtool "$image" test rules alerts_test.yml; then good=true; else good=false; broken+=(alerts); fi
      echo "[{\"check\": \"alert rules fire and stay silent as described\", \"passed\": $good, \"detail\": \"\"}]" > "$results/alerts.json" ;;
    security) run security python3 security.py ;;
    resilience) run resilience python3 resilience.py ;;
    recovery) run recovery python3 recovery.py ${box:+--container "$box"} ;;
    load)
      # The present server has one processor. Without the container name MongoDB runs beside it.
      [[ -n $box ]] && docker update --cpuset-cpus 0 "$box" > /dev/null
      run load python3 load.py --size medium --people 5,20,50 --seconds 10 --cpu 0 --heap 160m --sides java --limits limits.json
      [[ -n $box ]] && docker update --cpuset-cpus "0-$(($(nproc) - 1))" "$box" > /dev/null ;;
    *) echo "Unknown part $part" >&2; exit 2 ;;
  esac
done
((${#broken[@]} == 0)) || { echo "Failed: ${broken[*]}"; exit 1; }
