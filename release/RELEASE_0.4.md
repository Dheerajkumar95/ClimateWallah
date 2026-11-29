# ClimateWallah 0.4 — enterprise workspaces and presentation accounts

This release extends the existing React / FastAPI / MongoDB application. It
keeps the normal sign-in flow and the existing administrator. No demo credential
or login shortcut is displayed on the public login page.

## Experience

Client, auditor, reviewer and administrator each have an overview with the
records available to that role. Calendar-year and April–March financial-year
filters select electricity records by consumption month. Building filters,
monthly bill coverage, confirmed electricity totals, assessment stages, actions,
upcoming visits and activity link to the existing detailed workflows.

The visual system uses forest green navigation, light surfaces, consistent
spacing and restrained status colours. Phone navigation is collapsible; wide
record tables scroll within their own surface. Missing bill values are not
displayed as zero, and partial coverage remains visible next to the totals.

Administrators use a persistent **Website / Software** toggle within one shell.
It changes the management area, never the signed-in role. `/admin` is the new
enterprise overview; `/admin/dashboard` retains website management.

The notification and profile buttons have identical 44×44 pixel controls.
Unread counts come from the database, a dot appears for unread items, and
individual/mark-all read actions persist. Profile details include the original
account identity plus contact, organization, designation, city, address and bio.
Profile photos accept validated JPEG, PNG or WebP uploads up to 2 MB, remove image
metadata and are served privately to the signed-in account. Email and role remain
read-only.

Energy workspaces support dashboard deep links, year/search filters and separate
Building Data, Bills, Requests, Visits, Optimization, Action Plan, Reports and
Messages sections. The building Excel template remains available. Conversations
save to MongoDB and refresh every 15 seconds while the Messages section is open.
This is polling, not a WebSocket or a third-party chat service.

## Demonstration data

See [DEMO_DATA.md](DEMO_DATA.md) for the nine exact accounts, distinct portfolios,
manual provisioning, repeatability and cleanup. The seed does not run at startup.
It checks collisions before writing and preserves existing users/settings.
Passwords are provided at hidden prompts or runtime environment variables and
stored only as hashes.

Synthetic data is marked with an explicit demo batch. Demo accounts cannot be
assigned real projects, send mail, call external AI, create payments/payouts, or
issue official certificates. The local assessment and conversation workflows
remain usable. Live accounts retain their existing configured service paths.

## Existing AI and email settings

The existing administrator AI settings continue to configure a shared encrypted
Gemini key. The API key field starts blank and does not expose a saved secret.
Saving a valid model/key and a successful connection test enables the live
account extraction paths. Extracted bill and label data still require human
confirmation. A valid key does not guarantee every document can be read.

Existing SMTP configuration and branded transactional email are retained. A
wrapper parsing bug was corrected so existing HTML content is placed inside the
ClimateWallah email envelope correctly. No live Gemini request or SMTP delivery
was performed while preparing this release.

## Deployment and activation

After review and merge, use the configurable updater in `deploy/update.sh` from
the new revision. The operator supplies the application checkout, service name,
public origin, private backend health origin and backup destination at runtime.
Deployment-specific values and commands are provided privately to the owner.
Do not put production configuration, environment files or credentials in this
repository.

The updater checks that the selected service uses the selected checkout. It
builds a separate worktree, records a software/dependency backup, retains older
hashed assets and activates the new frontend index only after backend health and
workspace-route checks. It then verifies the public release commit and the
homepage's JavaScript/CSS references. A build in a different checkout does not
change the site actually served by the web server.

The updater does not rewrite application secrets or web-server configuration,
and does not provision presentation users. Existing application startup behavior
continues. Keep an independent database backup and use a maintenance window.
There is no automatic rollback: a failure after dependency installation or a
restart may leave the backend updated even if frontend activation stops. The
recorded previous revision, build and dependency snapshot support an operator-led
rollback; the software backup does not restore database contents.

Once the updated application is verified, follow [DEMO_DATA.md](DEMO_DATA.md) to
inspect and explicitly provision the optional presentation dataset. The ordinary
`/portal/login` form routes each account to its saved role. Administrator access
continues to use the existing sign-in flow.

## Validation gates

The local checks passed: **108 backend tests, 8 frontend session-policy tests,
the CI production build and the listed desktop/mobile browser workflows**.
See [VALIDATION_0.4.md](VALIDATION_0.4.md) for the exact validation scope.

The preflight workflow compiles Python and builds React with CI warnings treated
as errors. It runs calculation/auth/workspace/demo-boundary tests and separate
MongoDB 7 HTTP smoke processes for energy, profile/notifications and all nine
demo identities. Separate processes avoid sharing a Motor client across closed
async event loops. The demo lifecycle test verifies collision handling,
idempotent reruns, private synthetic files and scoped cleanup that preserves real
records.

The release was also exercised in a local production-build browser against
FastAPI and an isolated real MongoDB instance. The live VPS and its real service
credentials are deployment-specific and remain to be checked after installation.
