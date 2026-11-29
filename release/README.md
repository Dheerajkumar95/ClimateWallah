# ClimateWallah Enterprise releases

Current release: [0.5 — Charcoal & Copper](RELEASE_0.5.md).
Previous feature release: [0.4 — enterprise workspaces](RELEASE_0.4.md).
See [presentation accounts and cleanup](DEMO_DATA.md) for the optional nine-account dataset.
See [validation results](VALIDATION_0.5.md) for the current build evidence.

The material below records the original 0.1 staging foundation and its historical test limitations. It does not describe the current release status.

## Historical 0.1 staging notes

This is a modified copy of the supplied `ClimateWallah-main.zip`, not a deployment or a GitHub commit. Existing routes, existing payment workflows and database collections were retained; new energy routes are additive. No production data was accessed. No customer sample bill is bundled. The provided Excel template is bundled unchanged.

## What is implemented in source
- `/portal/energy`, `/auditor`, `/admin/energy`: role-specific energy workspaces, existing unified login, basic shared portal/admin design refinements. Existing reviewer/certification screens remain; this is not a full screen-by-screen redesign.
- Client creates a single-connection rolling 12-month audit, imports the supplied workbook and edits input cells, uploads one PDF per selected consumption month; additional months can be requested by assigned auditor. Duplicate month and file hash checks. Original bills stored in private GridFS bucket and downloaded through object-scoped authenticated routes.
- Optional Gemini PDF extraction requires explicit consent per upload and configured key/model. Local text fallback supports selected fields from supplied provider formats; it is deliberately incomplete. All extraction is unconfirmed until edited and confirmed by client or assigned auditor. No fabricated zero values; incomparable kW/kVA values do not trigger demand comparison. Local extraction does not provide image OCR for scanned image-only files.
- Demand screening and approved month-versioned demand tariffs with source reference, rate, floor, absolute floor, unit and historical-required flag. Ambiguous rules fail closed. No tariffs pre-approved; administrator must verify official documents. Historical rules are flagged, not automatically evaluated in the route. No automatic tariff research crawler, complete tariff math, comprehensive TOD optimizer or open-access financial modeling yet.
- Admin creates pending auditor with credential, approves after independent verification, assigns audit. Existing OTP password recovery supports auditor accounts. The initial password is random and not sent via email. This release does not yet include public self-registration/KYC file upload, multi-role account switching, or credential validation integration.
- Structured requests for extra months, project messaging, in-app notifications, optional email notices, proposed visit slots and acceptance. Full appointment conflict detection, calendar integrations, cancellation/rescheduling, attachment support and site measurements workflow remain pending.
- Preliminary PDF downloads without payment. Professional review record can be explicitly attested by assigned approved auditor with credential after complete, reconciled inputs; snapshot retained. This is not a statutory audit, BEE certificate or cryptographically signed report. Seal, DSC signing, QR verification, certification and revocation not yet implemented.
- Initial EPI screening and open-access flags; asset photo/BEE scanner, verified building star rating, multi-building portfolio, complete savings simulations, AI copilot, independent agents/background jobs, and ESG remain future implementation. The optional AI service is an extraction step plus deterministic workflow, not a fully autonomous multi-agent system.

## Setup on isolated staging only
1. Extract ZIP. Keep your existing `.env` values private and use a new MongoDB database name for staging; never point test runs at production.
2. In `backend`, create a virtual environment and install `pip install -r requirements.txt`. Existing required settings include `MONGO_URL`, `DB_NAME`, `JWT_SECRET`, `FRONTEND_URL`; see original README and deployment documentation for existing app settings and seed controls. Check the existing startup seeding behavior before connecting any real database.
3. Optional: set `GEMINI_API_KEY` and `ENERGY_GEMINI_MODEL` to a valid model supported by your Google account, e.g. a model identifier verified in your own Google AI Studio. Do not put the key in frontend variables. For notices set `ENERGY_EMAIL_NOTIFICATIONS=true` only after existing email configuration is verified. With no AI credentials, the system uses limited local extraction/manual entry. Obtain appropriate consent before processing confidential documents externally.
4. Start FastAPI from backend: `uvicorn server:app --host 127.0.0.1 --port 8000` (use isolated staging port and URL if existing backend is running). Confirm `/api/health` and API OpenAPI schema.
5. In `frontend`, run `npm ci --legacy-peer-deps` then `npm run build`. Use existing `REACT_APP_BACKEND_URL` configuration. `npm start` can run staging development server. Do not overwrite live Nginx or service configuration.
6. Review staging acceptance checklist in `QA_CHECKLIST.md` before any release. No payment added to energy routes; original certification payment features remain unchanged.

## Test evidence
- `unit-test-results.txt`: 33 database-free tests passed. Demand formulas (including 90%/85%/75%), month validation, missing values, account aggregation, tariff match, access filters, workbook and extraction fixtures.
- `backend-compile-results.txt`: Python syntax compilation. `frontend-syntax-results.txt`: 149 JS/JSX files parsed, no syntax diagnostics. This is **not** a successful React build.
- `sample-bill-smoke-tests.txt`: local PDF extractor exercised on 13 supplied PDF bills, partial data only. Image-only Hyderabad and Kolkata remain unknown until manual input or configured AI; no claim of full accuracy. The PDFs are not distributed with this archive.
- Legacy test collection and full API/browser/production regression are blocked: runtime dependencies (notably Motor and pytest-xdist) absent; package installs unavailable due to network/DNS, and frontend package cache incomplete (zod). No real MongoDB, SMTP or Gemini verification. Do not market or deploy as finished before staging checks pass.

## Implementation paths
`backend/app/energy/{engine,local_extract,extract,tariffs,policy,routes}.py`, `backend/tests/test_energy_engine.py`, `frontend/src/energy/{EnergyWorkspace.jsx,energy.css}`. Integration points: `backend/server.py`, `database.py`, `portal.py`, `requirements.txt`, frontend `App.js`, portal authentication/navigation, admin navigation, shared UI components.
