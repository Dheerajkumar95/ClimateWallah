#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export PYTHONPATH="$PWD/backend/python"
export CW_AI_ENABLE_GEMINI=false
export CW_TEST_AI=true
export CW_AI_BRIDGE_PORT=18912
CW_AI_BRIDGE_TOKEN=$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')
export CW_AI_BRIDGE_TOKEN
python3 -m unittest discover -s backend/python/tests -p 'test_ai_bridge.py' -v
python3 -m uvicorn app.energy.ai_worker:app --host 127.0.0.1 --port "$CW_AI_BRIDGE_PORT" --no-access-log &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" || true' EXIT
for attempt in {1..30}; do
    kill -0 "$pid"
    code=$(curl --max-time 2 -s -o /dev/null -w '%{http_code}' -X POST "http://127.0.0.1:$CW_AI_BRIDGE_PORT/internal/v1/analysis" || true)
    if [[ "$code" == 401 ]]; then break; fi
    sleep 1
done
[[ "$code" == 401 ]]
mvn -B -ntp -f backend/java/pom.xml clean verify
