#!/usr/bin/env bash
# Run as root on an explicitly configured server after reviewing the release.
# Demo account provisioning remains a separate, deliberate command.
set -euo pipefail
umask 022
if [[ "$EUID" -ne 0 ]]; then
  echo 'Run this updater as root on the configured application server.' >&2; exit 1
fi

: "${CW_APP_DIR:?Set CW_APP_DIR to the existing application checkout.}"
: "${CW_SERVICE_NAME:?Set CW_SERVICE_NAME to the existing systemd service.}"
: "${CW_PUBLIC_URL:?Set CW_PUBLIC_URL to the public application origin.}"
: "${CW_BACKEND_URL:?Set CW_BACKEND_URL to the backend health-check origin.}"
: "${CW_BACKUP_ROOT:?Set CW_BACKUP_ROOT to a private backup directory.}"
if [[ "$CW_APP_DIR" != /* || "$CW_BACKUP_ROOT" != /* ]] ||
   [[ "$CW_APP_DIR$CW_BACKUP_ROOT" == *$'\n'* || "$CW_APP_DIR$CW_BACKUP_ROOT" == *$'\r'* ]]; then
  echo 'Application and backup directories must be absolute, single-line paths.' >&2; exit 1
fi
APP_DIR="$(realpath -e -- "$CW_APP_DIR")"
BACKUP_ROOT="$(realpath -m -- "$CW_BACKUP_ROOT")"
if [[ "$APP_DIR" == / || "$BACKUP_ROOT" == / || "$BACKUP_ROOT/" == "$APP_DIR/"* ]]; then
  echo 'Use a specific application directory and a backup directory outside its checkout.' >&2; exit 1
fi
SERVICE_NAME="$CW_SERVICE_NAME"
if [[ ! "$SERVICE_NAME" =~ ^[A-Za-z0-9][A-Za-z0-9_.@-]*$ || ${#SERVICE_NAME} -gt 200 ]]; then
  echo 'Invalid systemd service name.' >&2; exit 1
fi
SERVICE_BASENAME="${SERVICE_NAME%.service}"
PUBLIC_URL="${CW_PUBLIC_URL%/}"
BACKEND_URL="${CW_BACKEND_URL%/}"
python3 - "$PUBLIC_URL" "$BACKEND_URL" <<'PY'
import sys
from urllib.parse import urlsplit
for name, value in zip(('CW_PUBLIC_URL', 'CW_BACKEND_URL'), sys.argv[1:]):
    try:
        parsed = urlsplit(value)
        valid = (parsed.scheme in {'http', 'https'} and parsed.hostname
                 and parsed.username is None and parsed.password is None
                 and not parsed.path and not parsed.query and not parsed.fragment
                 and not any(c.isspace() or ord(c) < 32 or c == '\\' for c in value))
        parsed.port  # Reject invalid/out-of-range ports before any request.
    except ValueError:
        valid = False
    if not valid:
        raise SystemExit(f'{name} must be an HTTP(S) origin without credentials, path, query or fragment.')
PY
TARGET_BRANCH="${1:-main}"
STAGE_DIR=""
if [[ ! "$TARGET_BRANCH" =~ ^[A-Za-z0-9][A-Za-z0-9._/-]*$ || "$TARGET_BRANCH" == *..* ]]; then
  echo 'Invalid release branch.' >&2; exit 1
fi
cd "$APP_DIR"
if [[ "$(git rev-parse --show-toplevel)" != "$APP_DIR" ]]; then
  echo 'CW_APP_DIR must name the root of the existing application checkout.' >&2; exit 1
fi
exec 9>"/var/lock/${SERVICE_BASENAME}-update.lock"
flock -n 9 || { echo "Another update for $SERVICE_NAME is running." >&2; exit 1; }
if [[ -n "$(git status --porcelain --untracked-files=no)" ]]; then
  echo 'Tracked local changes exist. Preserve and review them before updating.' >&2; exit 1
fi
test -x "$APP_DIR/backend/venv/bin/python"
# Confirm the restart will affect this checkout before changing any live file.
SERVICE_WORKING_DIR="$(systemctl show "$SERVICE_NAME" --property=WorkingDirectory --value)"
SERVICE_EXEC="$(systemctl show "$SERVICE_NAME" --property=ExecStart --value)"
SERVICE_USER="$(systemctl show "$SERVICE_NAME" --property=User --value)"
SERVICE_GROUP="$(systemctl show "$SERVICE_NAME" --property=Group --value)"
SERVICE_USER="${SERVICE_USER:-root}"
SERVICE_GROUP="${SERVICE_GROUP:-$(id -gn "$SERVICE_USER")}"
id "$SERVICE_USER" >/dev/null
if [[ "$SERVICE_WORKING_DIR" != "$APP_DIR/backend" ]] ||
   [[ "$SERVICE_EXEC" != *"$APP_DIR/backend/venv/bin/python"* && "$SERVICE_EXEC" != *"$APP_DIR/backend/venv/bin/uvicorn"* ]]; then
  echo "Service $SERVICE_NAME does not point to this checkout and virtual environment. Review systemctl cat $SERVICE_NAME before updating." >&2
  exit 1
fi
nginx -t
git fetch origin "$TARGET_BRANCH"
TARGET_SHA="$(git rev-parse FETCH_HEAD)"
# The public site runs on Java, and this checkout holds the former FastAPI site. Newer versions keep that code in another folder.
git cat-file -e "$TARGET_SHA:backend/server.py" 2>/dev/null || {
  echo 'This updater is for the former FastAPI site only. Use deploy/docker/host/server update, see docs/go-live/same-server.md.' >&2; exit 1;
}
PREVIOUS_SHA="$(git rev-parse HEAD)"
git merge-base --is-ancestor "$PREVIOUS_SHA" "$TARGET_SHA" || {
  echo 'Release is not a fast-forward of this checkout. Review the branches first.' >&2; exit 1;
}

STAGE_DIR="$(mktemp -d "$(dirname "$APP_DIR")/${SERVICE_BASENAME}-build.XXXXXX")"
cleanup() {
  if [[ -n "$STAGE_DIR" && -d "$STAGE_DIR" ]]; then
    git -C "$APP_DIR" worktree remove --force "$STAGE_DIR" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT
git worktree add --detach "$STAGE_DIR" "$TARGET_SHA"
(
  cd "$STAGE_DIR/frontend"
  npm ci --legacy-peer-deps
  REACT_APP_BACKEND_URL="$PUBLIC_URL" CI=true npm run build
)
test -s "$STAGE_DIR/frontend/build/index.html"
python3 - "$STAGE_DIR/frontend/build/release.json" "$TARGET_SHA" <<'PY'
import json, sys
from datetime import datetime, timezone
with open(sys.argv[1], 'w') as output:
    json.dump({'commit': sys.argv[2], 'built_at': datetime.now(timezone.utc).isoformat()}, output)
PY

STAMP="$(date +%Y%m%d-%H%M%S)"
BACKUP_DIR="$BACKUP_ROOT/release-$STAMP"
install -d -m 700 "$BACKUP_DIR"
printf '%s\n' "$PREVIOUS_SHA" > "$BACKUP_DIR/previous-commit.txt"
git archive "$PREVIOUS_SHA" | gzip > "$BACKUP_DIR/source.tar.gz"
"$APP_DIR/backend/venv/bin/python" -m pip freeze > "$BACKUP_DIR/python-requirements.freeze.txt"
if [[ -f "$APP_DIR/backend/.env" ]]; then
  install -m 600 "$APP_DIR/backend/.env" "$BACKUP_DIR/backend.env"
fi
if [[ -d "$APP_DIR/frontend/build" ]]; then
  cp -a "$APP_DIR/frontend/build" "$BACKUP_DIR/frontend-build"
fi
echo "Prepared release $TARGET_SHA; software backup: $BACKUP_DIR"
echo 'This software backup is separate from your MongoDB backup.'

git merge --ff-only "$TARGET_SHA"
"$APP_DIR/backend/venv/bin/python" -m pip install -r "$APP_DIR/backend/requirements.txt"
"$APP_DIR/backend/venv/bin/python" -m pip check
"$APP_DIR/backend/venv/bin/python" -m compileall -q "$APP_DIR/backend"
chown -R "$SERVICE_USER:$SERVICE_GROUP" "$APP_DIR/backend"

# Copy new hashed assets first; install index.html last so Nginx never sees a
# missing build directory. Keep old hashed assets for already-open sessions.
cp -a "$STAGE_DIR/frontend/build/." "$STAGE_DIR/served-build"
mv "$STAGE_DIR/served-build/index.html" "$STAGE_DIR/candidate-index.html"
mv "$STAGE_DIR/served-build/release.json" "$STAGE_DIR/candidate-release.json"
mkdir -p "$APP_DIR/frontend/build"
cp -a "$STAGE_DIR/served-build/." "$APP_DIR/frontend/build/"
find "$APP_DIR/frontend/build" -type d -exec chmod 755 {} \;
find "$APP_DIR/frontend/build" -type f -exec chmod 644 {} \;
systemctl restart "$SERVICE_NAME"
for attempt in $(seq 1 30); do
  if curl --connect-timeout 2 --max-time 5 --fail --silent --show-error "$BACKEND_URL/api/health" >/dev/null 2>&1; then break; fi
  if [[ "$attempt" -eq 30 ]]; then
    echo "Backend health check failed. Inspect journalctl -u $SERVICE_NAME and $BACKUP_DIR before proceeding." >&2
    exit 1
  fi
  sleep 1
done
API_STATUS="$(curl --connect-timeout 2 --max-time 5 --silent --output /dev/null --write-out '%{http_code}' "$BACKEND_URL/api/workspace/profile")"
if [[ "$API_STATUS" != 401 ]]; then
  echo "Expected workspace API HTTP 401 without login, received $API_STATUS. Frontend activation stopped." >&2
  exit 1
fi
install -m 644 "$STAGE_DIR/candidate-index.html" "$APP_DIR/frontend/build/index.html.next"
mv "$APP_DIR/frontend/build/index.html.next" "$APP_DIR/frontend/build/index.html"
install -m 644 "$STAGE_DIR/candidate-release.json" "$APP_DIR/frontend/build/release.json.next"
mv "$APP_DIR/frontend/build/release.json.next" "$APP_DIR/frontend/build/release.json"
nginx -t
systemctl reload nginx
systemctl is-active --quiet "$SERVICE_NAME"
curl --location --connect-timeout 5 --max-time 15 --fail --silent --show-error \
  "$PUBLIC_URL/release.json?v=$STAMP" > "$STAGE_DIR/public-release.json"
python3 - "$STAGE_DIR/public-release.json" "$TARGET_SHA" <<'PY'
import json, sys
try:
    with open(sys.argv[1]) as source:
        release = json.load(source)
except (ValueError, OSError):
    raise SystemExit('The public site did not return a valid release marker. Check the Nginx root and any cache.')
if not isinstance(release, dict) or release.get('commit') != sys.argv[2]:
    raise SystemExit('The public site is serving a different release. Check the Nginx root and any cache.')
print('Public frontend revision verified:', release['commit'])
PY
curl --location --connect-timeout 5 --max-time 15 --fail --silent --show-error \
  "$PUBLIC_URL/?cw_release=$TARGET_SHA" > "$STAGE_DIR/public-index.html"
python3 - "$STAGE_DIR/candidate-index.html" "$STAGE_DIR/public-index.html" <<'PY'
import re, sys
def assets(path):
    with open(path) as source:
        return set(re.findall(r'''static/(?:js|css)/[^\s"'<>]+''', source.read()))
expected, served = assets(sys.argv[1]), assets(sys.argv[2])
if not expected or expected != served:
    raise SystemExit('The public homepage still references a different build. Check the Nginx root and HTML cache.')
print('Public frontend JavaScript and CSS verified.')
PY
PUBLIC_API_STATUS="$(curl --location --connect-timeout 5 --max-time 15 --silent --output /dev/null --write-out '%{http_code}' "$PUBLIC_URL/api/workspace/profile")"
if [[ "$PUBLIC_API_STATUS" != 401 ]]; then
  echo "Expected public workspace API HTTP 401 without login, received $PUBLIC_API_STATUS. Review the Nginx API proxy." >&2
  exit 1
fi
echo "ClimateWallah updated to $TARGET_SHA. Provision demonstration accounts separately if needed."
