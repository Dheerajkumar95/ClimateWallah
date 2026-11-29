# Session CSRF recovery hotfix

## Failure addressed

An authenticated client could see the workspace but receive `Invalid CSRF token`
when creating an audit or saving other data. The API client previously read the
token exclusively from `document.cookie`. That fails when the frontend and API
use different hosts, such as www and apex, or when legacy duplicate cookie scopes
make the browser helper and server select different values. An authenticated
session with a missing CSRF cookie also had no recovery path.

The screenshot establishes the rejected write; it does not reveal which cookie
state affected that browser. Both supported failure paths are now covered.

## Changes

- Authenticated `GET /api/auth/csrf` returns the API's current CSRF token and
  principal identity. It restores the CSRF cookie if missing without renewing
  or replacing the access token. Responses are not cacheable.
- The token endpoint validates the requesting origin against the API's own
  origin and explicitly configured frontend origins. A wildcard CORS setting
  does not grant access to the token endpoint.
- Protected browser writes acquire a token when the cookie is unreadable and
  recover once after the exact CSRF-specific 403. Concurrent requests share
  recovery. The recovered token takes precedence over stale browser cookies.
- Other authorization failures, network failures and business-rule errors are
  never automatically replayed. JSON fields and multipart files survive a
  CSRF retry.
- Session changes invalidate cached/in-flight recovery. Recovery cannot replay
  an action under a different returned principal. Profile updates retain the
  current identity, including React functional state updates.
- Login, registration, OTP, password reset and logout retain their existing
  public/authentication behaviour. Role checks and CSRF verification stay enabled.
- Deployment instructions now use the current browser origin for the existing
  same-domain Nginx setup.

## Validation

- 38 frontend CSRF/session tests passed using real Axios interceptors and
  AuthProvider interactions with a controlled transport.
- 78 targeted backend tests passed, including 21 new CSRF cases, existing role
  checks and energy schema/recommendation tests.
- The full guided-audit API flow passed against isolated MongoDB. It now proves
  authenticated reads work, a missing-header write is rejected, a missing CSRF
  cookie is recovered through the authenticated endpoint and draft creation succeeds.
- Nine demonstration-account access checks, 22 existing energy UI tests and
  8 role/session routing checks passed. The CI production build passed locally.
- The new suites are included in Enterprise preflight.

These checks did not alter the live database. An authenticated end-to-end run
inside the user's production browser has not been performed.

## Existing VPS update

After merging this hotfix, update `/var/www/climatewallah`, which is the served
checkout. Preserve local changes and use the existing backup procedure first.
No database reset, demo reseed or password reset is required.

```bash
bash <<'DEPLOY'
set -euo pipefail
cd /var/www/climatewallah
git pull --ff-only origin main
backend/venv/bin/python -m pip check
cd frontend
npm ci --legacy-peer-deps
REACT_APP_BACKEND_URL= CI=true npm run build
cd ..
systemctl restart climatewallah
systemctl is-active climatewallah
DEPLOY
```

Reload the page and sign in on the hostname you intend to use. Without login,
`GET /api/auth/csrf` should return 401; 404 means the backend is still missing
the new route. Authenticated requests should return 200 and no-store headers.
Do not share the response token or browser cookies in support screenshots.
