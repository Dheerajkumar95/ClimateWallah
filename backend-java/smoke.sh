#!/usr/bin/env bash
# Exercise the packaged gateway and certification service without production dependencies.
set -euo pipefail
cd "$(dirname "$0")"
tmp=$(mktemp -d)
cert_pid=""
edge_pid=""
cleanup() {
  for pid in "$edge_pid" "$cert_pid"; do
    if [[ -n "$pid" ]]; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" || true
    fi
  done
  rm -rf "$tmp"
}
trap cleanup EXIT

wait_ready() {
  local pid=$1 log=$2 port
  for attempt in {1..90}; do
    kill -0 "$pid" 2>/dev/null || break
    port=$(sed -nE 's/.*(Tomcat|Netty) started on port ([0-9]+).*/\2/p' "$log" | tail -1)
    if [[ -n "$port" ]] && curl -fs --max-time 3 "http://127.0.0.1:$port/actuator/health/readiness" | grep -q '"UP"'; then
      echo "http://127.0.0.1:$port"
      return 0
    fi
    sleep 1
  done
  tail -40 "$log" >&2
  return 1
}

cert=(certification-service/target/certification-service-*.jar)
edge=(gateway/target/gateway-*.jar)
[[ ${#cert[@]} == 1 && ${#edge[@]} == 1 && -f ${cert[0]} && -f ${edge[0]} ]] ||
  { echo 'Run mvn clean verify first.' >&2; exit 1; }

: >"$tmp/cert"
: >"$tmp/edge"
java -jar "${cert[0]}" --server.address=127.0.0.1 --server.port=0 >"$tmp/cert" 2>&1 &
cert_pid=$!
origin=$(wait_ready "$cert_pid" "$tmp/cert")
curl -fsS --max-time 5 "$origin/actuator/health/liveness" | grep -q '"UP"'
[[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$origin/test-only") == 404 ]]

java -jar "${edge[0]}" --server.address=127.0.0.1 --server.port=0 \
  --cw.edge.certification="$origin" --cw.edge.legacy= >"$tmp/edge" 2>&1 &
edge_pid=$!
base=$(wait_ready "$edge_pid" "$tmp/edge")
curl -fsS --max-time 10 -D "$tmp/headers" -H 'X-Request-Id: cw-smoke' "$base/api/health" | grep -q '"ok"'
grep -qi '^X-Request-Id: cw-smoke' "$tmp/headers"
[[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$base/api/public/services") == 404 ]]

kill "$cert_pid"
wait "$cert_pid" || true
cert_pid=""
[[ $(curl -sS --max-time 8 -o "$tmp/problem" -w '%{http_code}' "$base/api/health") == 502 ]]
grep -q '"BAD_GATEWAY"' "$tmp/problem"
curl -fsS --max-time 5 "$base/actuator/health/liveness" | grep -q '"UP"'
echo 'Packaged gateway routing and dependency outage tests passed'
