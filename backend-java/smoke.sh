#!/usr/bin/env bash
# Verify the packaged artifact, including Spring Boot's executable JAR layout.
set -euo pipefail
cd "$(dirname "$0")"
jars=(certification-service/target/certification-service-*.jar)
[[ ${#jars[@]} == 1 && -f ${jars[0]} ]] || { echo 'Run mvn clean verify first.' >&2; exit 1; }
tmp=$(mktemp -d)
: >"$tmp/log"
java -jar "${jars[0]}" --server.address=127.0.0.1 --server.port=0 >"$tmp/log" 2>&1 &
pid=$!
cleanup() {
  kill "$pid" 2>/dev/null || true
  wait "$pid" || true
  rm -rf "$tmp"
}
trap cleanup EXIT
for attempt in {1..90}; do
  kill -0 "$pid" 2>/dev/null || break
  port=$(sed -nE 's/.*Tomcat started on port ([0-9]+).*/\1/p' "$tmp/log" | tail -1)
  if [[ -n "$port" ]]; then
    base="http://127.0.0.1:$port"
    if curl -fs --max-time 3 "$base/actuator/health/readiness" | grep -q '"UP"'; then
      curl -fsS --max-time 5 "$base/actuator/health/liveness" | grep -q '"UP"'
      curl -fsS --max-time 5 "$base/api/health" | grep -q '"ok"'
      [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$base/test-only") == 404 ]]
      echo 'Packaged service smoke test passed'
      exit 0
    fi
  fi
  sleep 1
done
tail -40 "$tmp/log" >&2
exit 1
