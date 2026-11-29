# ClimateWallah 0.7 — AI Energy Audit

## What changes

The client starts one audit, completes guided building-data steps, uploads twelve
monthly bills and opens the resulting analysis within that audit. The separate
Building Profiles/create accordions, Excel import/template controls, Overview
button and always-available preliminary-report download leave this client flow.

- **AI Energy Audit** naming across the relevant workspace navigation.
- A searchable, year-filtered portfolio. Selecting an audit opens a full detail
  view, with building data, monthly bills, analysis/report and project activity.
- Saved drafts, Back and Save & Next, current-step progress, typed inputs,
  explicit units, source/remarks and compact equipment/zone tables.
- The supplied workbook's actual fields, with no example values copied into new
  accounts. Calculated fields remain read-only. Optional technical sections can
  be marked not applicable with an explanation; incomplete data stays visible.
- Twelve month/year bill slots, original PDFs, confirmation of extracted values
  and replacement history. Draft and bill revisions reject conflicting edits.
  The audit period locks when a bill upload starts, including an upload that later
  fails; continue with that period or create a separate audit.
- Supporting PDF/PNG/JPEG documents and project-specific information requests,
  responses, resolution events, assignment and review timeline.

### Guided sections

| Step | Workbook section |
| --- | --- |
| 1 | Project, site and building geometry |
| 2 | Building operations |
| 3 | Hourly operating schedules |
| 4 | Walls, roofs and floor construction |
| 5 | Windows, glazing and facade details |
| 6 | Zones and spaces |
| 7 | HVAC systems and equipment |
| 8 | Lighting |
| 9 | Electrical and critical assets |
| 10 | Plug and process loads |
| 11 | Document and drawing checklist |
| 12 | Twelve-month energy bills and supporting utility data |

Documents precede bills so bill upload is the last input step. Core invoice
values in the utility table come from confirmed bills; supplemental DG, solar,
diesel, occupancy and water inputs do not override an invoice. kW demand is not
silently written into a kVA field.

## Analysis and report behaviour

Generation for a new guided audit requires completed form steps and twelve
confirmed bills for the audit period and electricity account. Recommendations
cover contract-demand review, time-of-day load shifting and low power factor
where the necessary evidence exists. Demand savings require matching approved
tariff versions. Headroom and shift fractions are explicit scenario assumptions.

Calculations are deterministic. Gemini can extract bill data and explain the
calculated findings when configured and the client consents. If Gemini is absent,
unavailable or returns an unusable explanation, the application identifies that
state and retains the calculation report. It does not report a successful Gemini
call. Demonstration accounts retain their external-AI restrictions.

A single report area enables download only after successful generation. The
report input fingerprint covers building data, bill evidence and applicable
tariff rules. Changed inputs make the report stale and require regeneration.
AI assessment and auditor-attested review remain separate records.

Known calculation corrections include unique lighting-zone area rather than
repeating it for each fixture type, pump quantity in energy calculations, an
explicit DG rated power factor and actual billing days for annual load factor.
Missing values, conflicting zone areas and unverified code limits remain
unavailable or explicitly require verification.

## Access and existing data

Clients retain their own audits. Approved auditors see assigned audits; admins
assign and monitor them. **This release adds no reviewer access to energy audits.**
Certification-reviewer access remains a separate workflow.

Legacy workbook records are preserved. Accepted non-example inputs can be shown
in the typed form; values needing re-entry are identified. A legacy generic
"applicable area" is not assumed to be conditioned area: its basis stays unknown
until actual gross/conditioned areas are supplied. New evidence changes reopen
a completed audit for the assigned auditor while preserving historical review
records.

No database reset, collection drop, demo reseed or password reset is required.
Existing environment files, MongoDB data and stored documents must be retained.

## Verification commands

Run these in a prepared checkout with its dependencies installed. The commands
are reproducible checks, not a statement that every environment has passed them.

```bash
cd backend
venv/bin/python -m pytest -q tests/test_energy_form_schema.py tests/test_energy_workflow_unit.py tests/test_energy_engine.py tests/test_energy_optimization.py tests/test_auth_roles_isolated.py
cd ../frontend
node --test tests/session-policy.test.mjs
CI=true npm run test:energy
CI=true npm run build
```

The MongoDB workflow test creates test users and audit records. Run it only with
an isolated `cw_ci_` database and outbound email disabled, never with the live
database name. It uses stubbed Gemini responses rather than a live API call.

```bash
cd backend
RUN_ENERGY_API_SMOKE=1 \
MONGO_URL=mongodb://127.0.0.1:27017 \
DB_NAME=cw_ci_energy_workflow \
JWT_SECRET=isolated-energy-workflow-test-only-secret \
COOKIE_SECURE=false \
FRONTEND_URL=http://localhost:3000 \
EMAIL_ENABLED=false \
ENERGY_EMAIL_NOTIFICATIONS=false \
GEMINI_API_KEY= \
venv/bin/python -m pytest -q -n 0 tests/test_energy_workflow_api_smoke.py
```

The Enterprise preflight workflow includes the schema/workflow tests, existing
role checks, frontend interaction tests and production build. At the time these
notes were prepared, **live Gemini/email delivery and authenticated browser
verification had not been performed**. These require their respective configured
services and authorized sessions. Record final validation results separately.

## Existing VPS deployment checks

The supplied VPS configuration serves
`/var/www/climatewallah/frontend/build`, with backend service `climatewallah`.
Building or updating `/var/www/climatewallah-test` alone does not update that
live directory. Check the active configuration and resolve local checkout changes
before deploying the reviewed, merged release.

```bash
cd /var/www/climatewallah
git status --short
git log -1 --oneline
systemctl show climatewallah -p WorkingDirectory -p MainPID
nginx -T 2>/dev/null | grep -E 'server_name|root |proxy_pass'
```

After the release is merged, use the existing backup/deployment procedure, build
the frontend in the served checkout and restart the backend for its new routes.

```bash
cd /var/www/climatewallah
git pull --ff-only origin main
backend/venv/bin/python -m pip check
cd frontend
npm ci --legacy-peer-deps
CI=true npm run build
cd ..
systemctl restart climatewallah
systemctl is-active climatewallah
```

Check the new protected route and compare the live HTML's asset names with the
new build. An unauthenticated form-schema request should require authentication
(HTTP 401), rather than return a missing-route 404.

```bash
curl -s -o /dev/null -w 'Form API HTTP: %{http_code}\n' http://127.0.0.1:8000/api/energy/form-schema
curl -fsSL https://climatewallah.com/ | grep -oE 'static/(js|css)/[^" ]+'
```

Using an authorized client/admin/auditor session, verify draft resume, each form
step, monthly bill confirmation/replacement, report generation and stale-report
handling, assignment and request-response history in the deployed environment.
