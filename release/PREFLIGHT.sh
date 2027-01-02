#!/usr/bin/env bash
# Run only in a NEW extracted release directory, not the live app.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"
if [[ "$ROOT" == /var/www/climatewallah ]]; then echo 'Refusing to build in live directory'; exit 1; fi
python3 -m venv backend/python/venv
backend/python/venv/bin/python -m pip install -r backend/python/requirements.txt
(cd backend/python && venv/bin/python -m pytest -q tests/test_energy_engine.py tests/test_energy_optimization.py tests/test_auth_roles_isolated.py tests/test_workspace.py tests/test_demo_seed.py tests/test_demo_boundaries.py)
node --test frontend/tests/session-policy.test.mjs
(cd frontend && npm ci --legacy-peer-deps && REACT_APP_BACKEND_URL="${REACT_APP_BACKEND_URL:-https://climatewallah.com}" CI=true npm run build)
test -s frontend/build/index.html
echo 'Build and isolated tests passed. Still requires isolated MongoDB, browser smoke tests and release approval.'
