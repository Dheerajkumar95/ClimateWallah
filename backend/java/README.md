# ClimateWallah Java foundation

Sections 06–08 use an isolated Java 21 Maven reactor. The existing FastAPI process remains the only production backend. For ordinary builds no database, broker, live credentials, UI switch or Nginx change is needed.

* `platform-web` provides explicit Spring MVC configuration, safe request IDs, logging context cleanup and a shared error envelope. IDs are for correlation only.
* `certification-service` is the first executable Spring Boot module. Business endpoints require the isolated project-preview profile. Health reports process state only.
* `gateway` is a separate Spring Cloud Gateway WebFlux application. It does not import the shared servlet module.

## Verify from the repository root

Use a full JDK 21, Maven 3.9.x, Bash and curl.

```sh
mvn -B -ntp -f backend/java/pom.xml clean verify
bash backend/java/smoke.sh
```

The smoke test runs both packaged JARs on random loopback ports, checks the routed health response and the stopped-upstream case, then shuts down the processes. The Java integration suite also uses a random port and a test-only request handler.

## Run separately for local development

```sh
java -jar backend/java/certification-service/target/certification-service-0.1.0-SNAPSHOT.jar
```

In another terminal:

```sh
curl -i http://127.0.0.1:18083/api/health
curl -i http://127.0.0.1:18083/actuator/health/liveness
curl -i http://127.0.0.1:18083/actuator/health/readiness
```

The first endpoint keeps the existing status and UTC time contract. An optional X-Request-Id containing 1–64 letters, numbers, dots, underscores or hyphens is echoed. Invalid values receive a generated UUID. To change the local port, set SERVER_PORT. Keep the listener private. This is not the gateway or the authentication service.

## Gateway (Section 07)

Leave the certification process running. Start the second application in another terminal:

```sh
java -jar backend/java/gateway/target/gateway-0.1.0-SNAPSHOT.jar
```

```sh
curl -i -H 'X-Request-Id: cw-demo' http://127.0.0.1:18080/api/health
curl -i http://127.0.0.1:18080/actuator/health/readiness
```

| GET path | Destination |
| --- | --- |
| /api/health | Certification service (`CW_CERTIFICATION_URL`, default http://127.0.0.1:18083) |
| /api/public/about and /api/public/services | Existing FastAPI public reads, enabled only with `CW_LEGACY_URL` |
| /actuator/health, /actuator/health/liveness, /actuator/health/readiness | Local gateway process only |

Configure origins as trusted HTTP(S) scheme, host and optional port. Point them at internal listeners, never back at the edge. To try a local FastAPI instance on port 8000, set `CW_LEGACY_URL=http://127.0.0.1:8000` when launching only the gateway. Do not point production traffic at this preview.

Only exact registered GET paths are proxied. Other business routes, protected requests and writes stay outside the gateway for now. The edge sends a JSON accept header and a validated request ID, drops incoming credentials and user assertions, and strips response cookies. Normal upstream HTTP statuses pass through. An unreachable local service returns 502 and a response timeout returns 504. The fixed connection pool uses a 1 s acquisition limit, 1 s connect limit and 3 s response timeout. The gateway never redirects a failed certification request to FastAPI.

Integration tests run against independent local HTTP fixtures. The packaged smoke test runs with the optional legacy routes disabled. Authentication, message delivery and production cutover are separate migration steps.

## Section 08 · MongoDB rehearsal

This is an offline staging tool. Do not connect it to a live deployment. Use a frozen, sanitized, plain-collection snapshot on an isolated MongoDB instance, with read-only snapshot access and write access limited to fresh staging databases. Use default simple collation and acknowledged writes. Supply CW_SNAPSHOT_URI through a secret manager and CW_SNAPSHOT_DB as the restored database name. No credentials belong in command arguments. The gateway and running certification service have no new routes or database configuration.

After building from the repository root:

```sh
jar=backend/java/mongo-migration/target/mongo-migration-0.1.0-SNAPSHOT.jar
java -jar "$jar" PLAN
java -jar "$jar" RECONCILE
java -jar "$jar" SEALS
export CW_STAGE_RUN=trial01
java -jar "$jar" COPY
java -jar "$jar" VERIFY
```

* PLAN (default) lists estimated counts and logical owners. COPY populates only cw_<owner>_stage_<run> databases. Use a new run name after any partial failure. No overwrite, cleanup or cutover is performed. Never run concurrent writers against the same stage.
* RECONCILE is a read-only dry run on the source. It prints one line per check with the records seen and the problems found: unresolved owners, duplicate identifiers, SHA-256 digests of the stored files, references without a target, missing files, password formats and values sealed by Python. It prints no record values. Review every line with problems before COPY.
  * MONEY lines compare receipts, project fees, plans, refunds, earnings and payouts with each other. Explain each problem before a copy.
  * OPEN lines count checkouts, payments and payouts without a final result. Finish or cancel them in the existing application first, because they depend on its gateway key.
  * NOTE lines count older record forms. The Java services read them.
* SEALS opens every payout profile sealed by Python and checks its conversion in memory. It writes nothing and prints counts only. It needs CW_LEGACY_DATA_KEY (the Fernet key of the existing application) and CW_PAY_PREVIEW_KEY from a secret manager. RESEAL does the same and stores account identifier and converted text in a new cw_seal_stage_<run> database. Gateway keys are never converted. An administrator enters them again.
* COPY verifies raw BSON in _id order, including binary chunks. VERIFY repeats this comparison independently. Keep the same immutable source for both. Both GridFS collections per present bucket are required. This checks fidelity, not whether the original references or files were valid.
* 65 direct collections and four GridFS collections are allowlisted. The 67-reference design also includes users and team_members. These mixed records and unknown collections are EXCLUDED, requiring a separate reviewed split. A successful run covers only the mapped collections present in that snapshot and cannot authorize cutover.
* Standard indexes are replayed without TTL expiration to keep the snapshot stable. No collection validators, special collection options, permissions or retention settings are promoted. Review those, exclusions and application-level reconciliation before any later release. Stage copies of sensitive data require the same protection and approved retention controls as the source.
* ProjectDirectory is an internal client/reviewer lookup for trusted actors with homogeneous ObjectId keys and string project IDs. It projects summary fields and seeks by (id, _id) using staging indexes prefixed by client_id or reviewer_id. Do not expose this as an authorization decision. Existing portfolio APIs are unchanged.
* For integration tests use a disposable local MongoDB on loopback and set CW_TEST_MONGO=true (CW_TEST_PORT defaults to 27017). Tests create and drop only randomized fixture databases. CI runs against MongoDB 8.0. Tests check raw type drift, index plans, visibility, duplicate IDs, pagination, staged reruns and GridFS data.

### Release databases

`IMPORT`, `CHECK` and `RETURN` are for the go-live and its rehearsal. `deploy/docker/cw` runs them, see [docs/go-live](../../docs/go-live/README.md).

* IMPORT copies a loaded backup of FastAPI into `cw_<owner>_release_<run>`, in the form that the services open: FastAPI keeps every upload in one bucket under a path, each service has buckets of its own. `Release.into` and `Release.place` are the complete list of changes. Sessions are left out, and paid mode is switched off. A collection without an owner stops the import before anything is written.
* CHECK turns every stored record and file back into the old form and compares it with the source. IMPORT ends with the same comparison. It is valid until the services start, because people then change records.
* RETURN writes all records, with new ones, into a new database for FastAPI.
* A service opens a release only when `CW_DATA_RELEASE` names its run (`Databases` in `platform-web`). Preview databases need no setting.

## Section 09 · Isolated identity preview

Only use synthetic accounts on a disposable local MongoDB. The service binds to 127.0.0.1:18081.
Set CW_IDENTITY_URI, CW_IDENTITY_DATABASE (cw_identity_preview_ plus a short lowercase suffix),
CW_IDENTITY_SECRET (independent high-entropy signing key of at least 32 bytes) and CW_IDENTITY_ROOT
(ID of the main administrator. While it is unset, the account with the login in ADMIN_LOGIN_ID is used, as in FastAPI). Keep all values external.
After verification run java -jar backend/java/identity-service/target/identity-service-0.1.0-SNAPSHOT.jar.
Never use the live secret or proxy a production hostname to this preview. Browser testing requires
an isolated HTTPS origin for Secure cookies. No production gateway or UI routing changes.

* POST /api/auth/login checks bcrypt against admins and users. Five tries per direct peer and normalized
  identifier per 15 minutes. Do not trust browser-supplied forwarding headers. GET /api/auth/me
  verifies signed access, server session and current account. Responses exclude password and session fields.
* GET /api/auth/csrf and /api/auth/refresh-csrf restore the session token. POST /api/auth/refresh
  and /logout require matching session, cookie and X-CSRF-Token. Access lasts at most 15 minutes.
  Only foreground refresh with active=true slides seven days. Rotation allows 30 seconds for
  overlapping tabs without issuing another refresh cookie. Logout deletes the server session.
* POST /api/auth/password/reset consumes an existing pending_password_resets challenge using user_id,
  attempts, ISO UTC expires_at and bcrypt otp_hash. The fifth attempt is the last. Reset invalidates
  sessions. Registration, issuing and emailing OTPs, subscriptions and production account splitting
  remain with FastAPI. No automatic trust of existing live cookies.
* Permissions is an internal policy for verified principals and authoritative resources. Domain services
  must reload grants, assignments and edit rights before each decision. No client-provided permissions.
  Before cutover integrate policy with domain handlers, validate full UI payload parity, configure the
  trusted proxy and validate revocation across every instance. This preview is not a production switch.
* With CW_TEST_MONGO=true the existing Java CI runs HTTP tests against a random preview database.

## Section 10 · Business rules rehearsal

The rehearsal profile is disabled by default. Only run on a disposable, trusted test host on loopback.
The internal calculators accept synthetic snapshots and contain no authority to change a project,
collect money, send messages or release files. They have no authentication boundary of their own.
Do not expose these ports or forward untrusted inputs to them. Production stays on FastAPI.

| Module | Port | Preview scope |
| --- | --- | --- |
| public-service | 18082 | 15 read-only catalog routes under /api/public |
| certification-service | 18083 | Snapshot scoring, unresolved criteria, decision and external filing validation |
| energy-service | 18084 | Months, tariff demand floors, analysis of normalized electricity bills |
| documents-service | 18085 | Attachment metadata and size limits, default 15 MiB certification limit |
| payments-service | 18086 | Standard and expert quotes, plan prices, tax and complimentary coverage |
| earnings-service | 18087 | Final assignment eligibility and gross compensation |
| collaboration-service | 18088 | Room channels, scheduled completion and duplicate status guards |
| insights-service | 18089 | Six-month outcomes, cycle time and score deviations in India time |

Use the existing Java verification commands and then run python3 backend/java/parity.py from the repository root.
The script loads named Python functions from the same trusted checkout without starting the old application.
It runs packaged services sequentially on random loopback ports and uses synthetic cases. Catalog tests run
in Maven with CW_TEST_MONGO=true. To run the catalog manually set CW_CATALOG_URI to a read-only disposable
instance, CW_CATALOG_DATABASE to cw_public_preview_<name> or cw_public_stage_<run>, and use the rehearsal profile.
Only use sanitized public fixtures. Secret-bearing settings must never be supplied.

These are partial business ports. Keep the existing routes until authentication and membership checks,
revision-guarded writes, multi-service side effects, full request/response contracts, content inspection,
AI/report generation, payment capture/refund/payout and end-to-end comparisons pass. In particular a
quote or eligibility calculation is never a payment or payout authorization. No production switch is included.

## Section 11 · Isolated job delivery and public cache

The preview worker uses MongoDB, RabbitMQ and opaque event references. Existing live producers stay on
FastAPI. No email, OTP or AI provider is called. The Java catalog uses Redis only when CW_CATALOG_REDIS
is set. Its single active-services key includes the database name and has a 30-second lifetime.
A cache miss or Redis outage reads MongoDB. Never cache identity, grants, payment or private evidence here.

Use disposable infrastructure only. The Java workflow runs MongoDB 8, Redis 7 and RabbitMQ 4.
For local integration tests set CW_TEST_MONGO=true, CW_TEST_JOBS=true and CW_TEST_AMQP to the
disposable broker URI. Redis must listen on loopback 6379. Run the Java verification commands above.
Tests use randomized preview databases and queue prefixes and remove their own fixtures.

After packaging, supply CW_JOB_MONGO_URI, CW_JOB_AMQP_URI and CW_JOB_DATABASE (cw_jobs_preview_ plus
a short lowercase suffix) externally. Run from the repository root:

```sh
java -jar backend/java/job-worker/target/job-worker-0.1.0-SNAPSHOT.jar
```

* The preview producer uses Outbox.commit on a requests document. Always include a trusted owner and
  expected revision in the predicate and increment revision in the same update. A false return means
  no update occurred. Each record holds at most 100 pending jobs. Use the same event ID across retries.
* Relay removes one pending entry per record only after a mandatory persistent publish is confirmed.
  Four durable queues carry OTP, email, notification or AI report references, never addresses, secrets
  or message bodies. The consumer acknowledges after durable inbox acceptance. A crash can redeliver.
* The inbox key is consumer kind plus event ID. Workers claim a 60-second lease and fence updates with
  the claim token. Preview effects upsert by that same key in mail_preview, notifications or
  analysis_requests. A real adapter must recheck current ownership, expiry and revision at delivery
  and use provider idempotency or reconcile unknown outcomes before retrying.
* Retries wait 5, 10 and 20 seconds. Exhausted or expired work goes to the corresponding .failed queue.
  Inspect inbox state DEAD and reason before replay. Use the same command with arguments replay KIND UUID
  only after addressing the cause. Replay preserves the original idempotency key. Expired jobs require
  a new request. Failed queue entries remain diagnostic records. No automatic deletion of inbox keys.
* No production routing or shared database is configured. In production the outbox belongs to each
  issuing domain and the inbox to each consumer. Separate credentials, retention policy, provider
  reconciliation, integration with real producers and operational monitoring remain rollout gates.

## Section 12 · Python energy analysis bridge

An opt-in loopback bridge consumes AI_REPORT jobs through the Section 11 inbox. RabbitMQ carries an
opaque reference, event ID and input revision. Java reads the trusted snapshot from the preview database,
calls the Python calculation process with a private bearer token and only attaches a result to the
unchanged snapshot. Do not give browsers access to the process or the job database.

To verify, use the disposable services from Section 11 and the Python dependencies pinned in the Java
workflow. Run bash backend/java/ai-verify.sh from the repository root. It creates a temporary token,
disables Gemini, starts and stops a loopback process and runs the Python and Maven suites. Set
CW_TEST_JOBS=true and CW_TEST_MONGO=true for integration coverage, as in CI.

For manual rehearsal on a single trusted host, pass the same independently generated 32-byte URL-safe
secret as CW_AI_BRIDGE_TOKEN to both processes and set CW_AI_BRIDGE_PORT=18912. From the repository
root run the following in separate terminals with the Section 11 worker settings:

```sh
PYTHONPATH=backend python3 -m uvicorn app.energy.ai_worker:app --host 127.0.0.1 --port 18912 --no-access-log
java -jar backend/java/job-worker/target/job-worker-0.1.0-SNAPSHOT.jar
```

Use WorkerTest.insertAudit as the synthetic requests fixture. The document holds a UUID string _id,
revision and input with audit, actor, bills, rules and explicit consent. The audit ID and input_revision
must match. Only a trusted domain producer may build it from current authorization and approved rules.
Increment revision on any change to inputs, grants, ownership or consent, invalidate earlier reports and
never reuse an old revision. Submit a prepared snapshot with the same worker command followed by
analysis UUID REVISION. Inspect analysisState, analysisEvent and report in requests. INPUT_REJECTED
requires corrected data and a new revision. On transport failure inspect inbox and the failed queue
by event ID. An obsolete event never publishes a current report. All consumers of this queue must have
the bridge configured. With no bridge the older reference-only jobs still use the Section 11 preview sink.

The Python worker reuses the legacy energy engine, tariff matching, recommendations and input fingerprint.
The model can provide a narrative only. A consented, non-demo request may use the existing ai_config
adapter only with CW_AI_ENABLE_GEMINI=true and the full Python backend dependencies and settings installed.
Keep external calls disabled in tests. An unavailable model, invalid response or 20-second model timeout
leaves verified calculations available. The Java HTTP timeout is 35 seconds, below the 60-second lease.
Result writes are guarded, but a transport retry could repeat provider charges. Production needs provider
reconciliation, service identity beyond a single host, live access revalidation and the real audit/report
persistence and UI adapters. No live routes, AI settings, billing, PDF downloads or customer data are changed.

## Phase 02 integration checkpoint

All changes here are isolated. There is no change to FastAPI, frontend endpoints or production deployment.

* With a sanitized rehearsal catalog, set CW_CATALOG_URL to its loopback origin to opt into the gateway allowlist. It takes precedence over legacy reads. Only explicit public GETs are admitted. Settings, team records, identity and private resources stay outside this edge. Without the setting the previous two legacy reads remain available. Projects and blogs search for literal text, limited to 160 characters, unlike legacy regex search. Facets include published records independently of filters.
* Migration checks GridFS metadata, chunk positions, sizes and orphan records before creating stage collections. The client list has a compound staging index for client, descending creation time and descending BSON ID. Public staff and invitation records still need a reviewed split. Do not import live users.
* The dedicated /api/admin/auth/login, /me and /logout operations use the same session store as unified login. The dedicated login does not fall back to a client account. The two profile endpoints emit absolute expiry hints in epoch seconds. Configure only a synthetic identity preview.
* The certification-service project-preview profile is independent of rehearsal. Supply CW_PROJECTS_URI for an isolated Mongo instance, CW_PROJECTS_DATABASE matching cw_cert_preview_<run> or cw_cert_stage_<run> and CW_PROJECTS_IDENTITY_PORT (default 18081). It reads the access_token cookie, checks it against local identity on each request and scopes GET /api/client/projects by current client ID. No caller-supplied tenant or role is used. A stored template takes precedence. For earlier projects the packaged owner and tenant scoring data comes from backend/python/rating_template.py. Run python3 backend/java/legacy_templates.py to compare against that source. Unknown legacy types stay pending. This route is not exposed through the anonymous gateway.
* Redis service hits require active rows and no internal IDs. Inbox lease selection has a deterministic tie breaker. AI delivery checks snapshot account, assignment, revision and consent type before contacting Python. Real grant revalidation against live services and reconciliation of paid calls remain open.

### Content and certification rehearsal

The public service with both `rehearsal,content-preview` profiles accepts website CRUD on a disposable `cw_public_preview_*` database only. The identity listener on loopback (`cw.catalog.identity-port`, default 18081) must verify a non-delegated admin account with email on every request. Writes require the matching session CSRF cookie and header. No admin routes are forwarded at the edge. The content preview creates unique id and sparse slug indexes. Use clean synthetic data. Website staff belong to `public_staff`, never to the invitation collection. The mixed legacy records still require offline classification before migration.

The public catalog gateway opt-in includes home, events and capability profile. With the certification service's `project-preview` profile and `cw.edge.certification-catalog=true`, the gateway also exposes read-only certification types. Only published checklist types are included. Neither setting changes the production router.

The generated inventory counts 405 Spring operations after expanding finite collection names. All 382 FastAPI method/path pairs match. This is a routing inventory, not behavioral acceptance. The behavior is compared by [contracts](contracts/README.md), with the results and open points in [Phase 02, Section 09](../../docs/phase02/section-09.md). Complete journeys in a real browser are compared by [browser](browser/README.md), with the results in [Section 10](../../docs/phase02/section-10.md). Keep FastAPI serving production.

### Notification inbox

Use the insights service with profile `notification-preview`, a loopback identity service (`cw.views.identity-port`, default 18081), `cw.views.uri` and a disposable `cw_views_preview_*` database in `cw.views.database`. Indexes support per-user lookup, date order and unread counts. The ten notification endpoints use identity-bound user IDs and require session CSRF on writes. Delegated admins can use their own workspace inbox only. This preview handles reading and marking records. Delivery and email remain separate.

### Identity preview

Workspace profile reads and edits expose only approved fields. Profile photos are read by both role and user ID. Upload and deletion still use the existing application. Admin password changes check the current password and session CSRF and revoke sessions tied to the previous credential. Sign in again after password rotation.

The content preview also supports filtered lead, enquiry and booking lists, status and note edits, follow-up dates for leads, deletion, and paginated assessment and certification results. Pagination is capped at 250 rows. Search is literal and case-insensitive. Enquiry detail with automatic read marking, exports and contact submission are still on FastAPI.

### Energy workspace rehearsal

Run the energy service with profile `energy-preview`, `cw.energy.uri`, `cw.energy.database=cw_energy_preview_<testid>` and a loopback identity service on `cw.energy.identity-port` (default 18081). Use synthetic fixtures. No energy paths are enabled at the gateway. Delegated admins are excluded pending permission migration.

A client can create and list buildings, create a 12-month draft from an owned building, register equipment and track actions. Assigned approved auditors can manage actions and equipment. Full admins may view equipment and manage actions. Scenario history includes time-of-day, open-access, equipment and demand simulations. Demand requires twelve distinct comparable confirmed months and a single approved non-historical rule. Public verification excludes report contents and signature bytes. The unique asset tag index is per audit. Review starts, information requests and site visits write a pending event with each state mutation. Startup replays undelivered events using stable IDs. In-app alerts use the same MongoDB server and a separate cw_views_preview_ database with the same suffix. Set cw.energy.inbox to override its preview name. No outbound email is sent. Production assignment and billing remain on FastAPI. The preview lifecycle is described below.

The workbook resource is packaged from backend/python/app/energy/template.xlsx. The schema is generated from the same workbook and the existing Python form_schema.get_schema() during migration. Refresh the snapshot with the schema tool when the workbook or field definitions change. No Python call is required at request time.

The access directory reads only active project team records from the separate identity preview database with the same suffix, overridable via cw.energy.identity-database. Use synthetic team records only. Owner changes use a version check. Invitations expire after seven days. Blocking an account removes it from shared discovery. This migration does not by itself enable delegated form or document editing.

Supporting files in the preview use the energy_files GridFS bucket. The documents API checks section grants, active membership, audit state, and the owning audit on the blob. It accepts PNG, JPEG and PDF uploads of at most 10,000,000 bytes. PDF checks use the existing header rule only. Download originals as attachments. The same access policy guards bill downloads. Document removals mark the row before cleaning up its blob and are retried on startup.

Energy rooms separate Message, Meeting, Action and Inspection. The feed supports cursor pagination, revisions and receipts. Activity pages return ten entries. Meeting completion requires a past or current scheduled time and cannot be reopened. Team access is rechecked on every request. In this isolated preview the energy service uses local energy_messages, energy_files and energy_events collections. Dedicated room and document service ownership still requires a cross-service adapter before cutover. Preview rendering uses PDFBox and ImageIO, with downloads for office documents and CSV. Image orientation parity, resource isolation for untrusted documents, and delegated administrator routing remain open.

Energy bill operations accept monthly PDFs up to 10,000,000 bytes and use the loopback AI worker on CW_AI_BRIDGE_PORT with CW_AI_BRIDGE_TOKEN. Local extraction runs when configured. Remote extraction requires an owner's explicit consent on a non-demo audit and CW_AI_ENABLE_GEMINI=true on the private worker. Missing or failed extraction keeps an unconfirmed manual draft. The bridge accepts calls only from trusted services and must remain private. GridFS retains previous files when a bill is replaced. Guided confirmation requires the current SHA-256, revision, provider, account, matching month, kWh and payable value. Pending changes invalidate analysis and reopen completed assigned audits. No third-party provider is called by CI.

The portfolio checks payment_orders in the explicit cw.energy.pay-database (cw_pay_preview_*). Without this preview setting the delete action is disabled. Run with isolated fixtures and no concurrent payment writer. Cross-service coordination of a payment racing deletion remains necessary before production. Only eligible drafts can be soft-deleted. The auditor directory projects public account fields and aggregates active assignment counts. A separate credentials authorization path permits verified applicants to supply private qualification files without granting audit access.

### Energy forms, analysis and reports

All these routes require the isolated energy-preview profile. Keep production on FastAPI.

* Java validates typed sections against the bundled schema. Saves compare the form revision, access version, assignment and input revision. Team responses calculate only authorized sections. Regenerate the test fixtures with `PYTHONPATH=backend python backend/java/energy-service/form_fixtures.py` and inspect the diff when changing the Python rules. The two examples check 922 calculated cell results, including unavailable values. They do not exhaust all input combinations.
* Legacy workbook imports use the supplied template for input permissions, bound the decompressed archive, and ignore formatting-only rows. Exports start from the bundled template. Test real client workbooks, Excel date conversions and unsupported formulas before migration.
* Start the private Python bridge using the same token and port as the energy service. The analysis workflow acquires a five-minute lease, calls the private calculator and checks the current inputs before attaching the report. Existing reports require the bridge to recompute the fingerprint. Keep external AI disabled during rehearsal. Simulate interrupted writes and reconcile unlinked reports before cutover.
* PDF downloads require a current generated report or an issued, non-revoked professional review. Legacy preliminary reports remain available for earlier audits. FRONTEND_URL sets the optional verification QR origin. Layout differs from the legacy renderer. The standard PDF fonts substitute unsupported glyphs. Multilingual font coverage and visual acceptance are outstanding.
* Audit detail omits internal file references, bill replacement history and private activity payloads. Historical timeline entries without actor names use a fallback. Verify older clients and legacy data before enabling these routes.

### Dashboard and public intake rehearsal

Use isolated databases ending with the same test suffix. The insights service reads scoped projections from the energy, certification and identity preview databases and notifications from the views database. These reads need service-owned adapters before cutover. Roles are resolved by the internal identity listener. Validate calendar and financial windows, record ownership, duplicate evidence, missing values and dashboard cards with representative samples. The workspace avatar upload and deletion paths require a single identity writer during rehearsal.

Public media uses the uploads_fs bucket in the matching cw_docs_preview database. Only images, public documents and legacy payment assets have public read routes. Private evidence and certification records require their own authorization and are not mounted here. Set FRONTEND_URL to the canonical site origin and UPLOAD_MAX_SIZE_MB to the intended upload bound. Rehearse GridFS cleanup if metadata writes or deletes fail. Signature checks on upload do not replace full file inspection.

The desk receives a letter for every booking and enquiry when mail is on, see Mail below. Single-instance submission throttling is scoped to the socket address. Validate trusted proxy configuration before staging. The public calculator and assessment rules are snapshots from the existing Python definitions. Compare them again if factors or scoring rules change.

All preview profiles are isolated. A green build is not authorization to switch traffic.

### Energy workflow preview
Use disposable databases only. Set marketplace_settings in the payment preview database to a document with id=billing and paid_mode=false for complimentary test assignments. Missing policy blocks new unpaid work. Live gateway settlement, pricing exceptions, a real mail provider and distributed workload limits need separate verification. Review calculations use the private Python worker with no external consent. Pending activity replay issues the snapshot and records eligible earnings.

For settings, install the backend dependencies in the worker and set DB_NAME to the same cw_energy_preview_* database as Java, MONGO_URL to the disposable instance, a preview JWT_SECRET and an independent AI_CONFIG_ENCRYPTION_SECRET. Keep CW_AI_ENABLE_GEMINI=false unless testing the provider with approved data. Images require explicit consent and are decoded and re-encoded before transfer. Never use production keys or records here.

### Certification project preview

Only cw_cert_preview_<suffix> permits writes. Use isolated cw_identity_preview_, cw_pay_preview_ and cw_views_preview_ databases with the same suffix. Seed the billing record (marketplace_settings, id=billing, paid_mode=false for complimentary testing) and active certification_types. Snapshot published checklists by code, project type and occupancy. The bundled IGBC fallback is derived from the repository commercial pack and evidence guidance. Authentication calls the private identity service and validates CSRF for writes. Delegated admin policy remains outside this preview.

Verify draft and section locks, dual-stage evidence, reviewer assignment and replacement, individual revisions, forwarding and internal approval on synthetic projects. Evidence is stored in the certification_files GridFS bucket. Existing storage needs migration and validation before any traffic switch. Attachment signatures are basic format checks only. The owner ZIP excludes rejected evidence. External authority integration, legacy branded PDF layout, a real mail provider and live payment or earning reconciliation need separate verification. No production gateway routes changed.

## Phase 02 · Project collaboration preview

The 41 additional HTTP operations run in certification-service under project-preview. This keeps the project version guard and authorization alongside the assessment. The standalone collaboration rehearsal remains separate. Use only disposable records with matching cw_cert_preview_, cw_energy_preview_, cw_identity_preview_, cw_pay_preview_ and cw_views_preview_ suffixes. No public gateway route changes.

* Accept the team invitation first, then accept the separate project invitation. Enforce active membership on every poll and file read. Check expired, blocked, removed, reassigned, stale-version and section-restricted cases. Only the owner can delegate team management and submission to a manager.
* Select Message, Action, Meeting or Inspection through the feed kind parameter. Follow the oldest created_at and id as before and cursor. Use revision for polling. Store chat records in room_messages and binary attachments in room_files. Activity returns ten entries at a time.
* Exercise draft collaboration, evidence changes, authorized reviewer claims, readiness, portfolio, passport and authority filing with synthetic projects. The library routes preserve API compatibility without adding a UI. The authority_awards bucket is independent of the internal assessment PDF. Authority verification requires administrator confirmation. This preview does not contact an issuing authority.
* The private Python bridge accepts limited counts or one explicitly consented document on loopback. Use the existing bridge token and port. External inference is disabled by default. CI exercises stub responses and refusal paths only.
* Notifications are in-app, and the letters listed under Mail follow the same events. While mail is off, invitation delivery reports unavailable and award delivery reports failed, and both can be repeated. Validate existing file imports, notification deep links, legacy invitations, multi-service races and full browser parity before switching traffic. Directory updates across preview databases are not one atomic transaction.

## Phase 04 · Mail

`platform-web` holds one implementation for all services. Mail is off unless `EMAIL_ENABLED=true` and `SMTP_HOST`, `SMTP_USERNAME` and `SMTP_PASSWORD` are set. The other names are those of FastAPI: `SMTP_PORT`, `SMTP_USE_SSL` or `SMTP_USE_TLS`, `SMTP_FROM_EMAIL`, `SMTP_FROM_NAME`, `SMTP_REPLY_TO`, `ENQUIRY_NOTIFY_EMAIL`, `FRONTEND_URL` and `ENERGY_EMAIL_NOTIFICATIONS`.

* The preview services write only to addresses in `CW_MAIL_PREVIEW_RECIPIENT`, separated by commas. Without it nothing is sent. Demonstration accounts and accounts with `outbound_email_disabled` never receive mail. Codes keep their own list, `CW_OTP_PREVIEW_RECIPIENT`.
* `CW_MAIL_AUDIENCE=everyone` removes the lists. It works only together with `CW_DATA_RELEASE`, so a preview can never write to everybody.
* `Letters.post` stores a notice in `outgoing_mail` of the service that owns the event, once for each key. A background worker delivers it. After a failure it waits 1, 5, 30 and 120 minutes and then marks the record FAILED. A lease of five minutes lets another instance continue after a crash. The recipient is read again before the delivery. A finished record keeps no text.
* A mail server can accept a letter just before a crash. The letter is then sent again with the same Message-ID.
* `Letters.now` sends at once. It is used where the page shows the result: invitations, auditor decisions and the official certificate.
* `cw.reminders.first` sets the delay of the first check for invitation reminders and ending plans (default one minute, then every six hours).

## Phase 04 · Scripts in PDF files

`PdfText` writes names and comments in Devanagari, Bengali, Gujarati, Tamil, Telugu, Kannada, Malayalam, Gurmukhi, Odia and extended Latin. It needs `libfreetype` and `fontconfig` on the machine, which slim container images may lack. Right-to-left and East Asian scripts and symbols such as emoji are written as a question mark. The Noto Sans fonts in `platform-web/src/main/resources/fonts` are under the SIL Open Font License.

## Phase 02 · Payments and marketplace preview

Run payments-service on loopback with profile payments-preview, cw.pay.uri=mongodb://127.0.0.1:27017 and cw.pay.database=cw_pay_preview_<suffix>. Use only disposable records. The matching cw_identity_preview_, cw_energy_preview_, cw_cert_preview_ and cw_views_preview_ databases must be on the same local instance. Use the same suffix and cw.pay.identity-port for the private identity service. Do not expose the service on the public gateway. It accepts full admins only for staff operations. Delegated access is a separate migration.

The initial billing record is complimentary. Test mode cannot create chargeable orders or payouts. Set CW_PAY_PREVIEW_KEY to a private Base64-encoded 32-byte random key for gateway and bank profile encryption. Keep it outside the repository. Payout profiles sealed by Python are converted by the migration tool (RESEAL). The admin settings API simulates live pricing using test keys only. Real rzp_live_ keys are rejected. CI uses an in-process mock server with synthetic fixture credentials and no external calls. An optional Razorpay test account requires CW_PAY_ALLOW_RAZORPAY_SANDBOX=true and test credentials, see [Phase 05](../../docs/phase05/README.md). Do not enable it in CI. The v2 energy readiness check needs the existing private review bridge. Review invoices use a preview PDF.

* Check client certification and audit quotes, professional plans, expected amounts, previous subscription order, checkout ownership, captured amount, currency and signatures. Repeated callbacks must add one receipt and one entitlement. Check refunds against the captured transaction. A refund preserves the original receipt and entitlement.
* POST /api/admin/portal/transactions/{id}/cancel takes confirmed=true and reason. This closes an unpaid local checkout only. A late capture requires reconciliation. POST /api/admin/portal/transactions/{id}/refund takes confirmed=true, reason, amount_paise and a stable request_id of 10–36 letters, digits, underscores or hyphens. Reuse the same id and body after an uncertain response. A pending provider response does not increase the refunded total. Edit the draft refund_policy in billing settings before rollout.
* Professional payouts use the manual recording path by default. This is separate from client checkout. RazorpayX creation needs CW_PAY_PREVIEW_X_ACCOUNT and CW_PAY_PREVIEW_X_SECRET, and runs against loopback fixtures or the test account only. Never use real financial data. Verify final assignment and version at approval and reservation. Inspect pending_review_earning on certification projects after a failed ledger write. Restart replays by project id.
* Every ten minutes the service looks at checkouts, refunds and payouts without a final result (`Recovery`, first run after `cw.recovery.first`, default two minutes). It reads the state from the provider and applies it like a signed event. It never starts a payment, refund or transfer. Checks of one record slow down to once a day and stop after 20.
* Remaining rollout checks include provider sandbox validation, secret rotation, legacy document import, a real mail provider, multi-instance fault recovery, tax invoice review and end-to-end browser testing. No live routing changes.

## Phase 06 · Operation and limits

All services import `cw-platform.yml` from `platform-web`. The gateway holds the same values in its own file.

* **Database.** `Mongo.open` sets one policy: 5 seconds to find the server, 20 seconds for an answer, confirmation from the journal of the majority. An outage gives 503 with a clear text, and the service continues without a restart.
* **Limits.** Defaults that a deployment can change:

| Property | Default | Meaning |
|---|---|---|
| `cw.limits.body` | 4 MB | Request body without files. Uploads keep their own limits |
| `cw.limits.open-body` | 256 KB | The same for pages without a login |
| `cw.limits.public-writes` | 30 | Forms, calculations and downloads for one address in one minute |
| `cw.identity.address-failures` | 60 | Refused logins for one address in 15 minutes. The limit of 5 for one account stays |
| `cw.identity.password-checks` | processors | Password checks at the same time |

* The address of a visitor comes from `X-Forwarded-For`, and only if the sender is on the loopback address. The web server must set this header itself.
* The limits count in the memory of one process. With several copies of a service each copy counts alone.
* [Monitoring and alerts](monitoring/README.md), [backup and restore](recovery/README.md), [assurance checks and release gate](assurance/README.md), [retention](../../docs/phase06/audit-retention.md).

## Editing of stored files

`FileEditor` in `platform-web` applies a fixed list of steps to a PDF or photo. `FileEditing` (certification) and `EnergyDocuments` (energy) check the rights and store each result as a new version. `EditPlanner` asks the private Python worker for suggestions and uses `CW_AI_BRIDGE_TOKEN` and `CW_AI_BRIDGE_PORT` like the energy analysis. Rules, limits and what is not proven: [docs/file-editing](../../docs/file-editing/README.md).

## Verification of reviewers and auditors

`Kyc`, `KycFields`, `Duplicates`, `SmsCodes` and `RoleChange` in `payments-service` hold the verification form, its fields, the search for reused details, codes by SMS and the correction of a wrong role. They live beside the payout details, because those are part of the form. New collections: `professional_kyc`, `professional_kyc_documents`, `professional_role_changes`, `kyc_fields`, `sms_limits`. Codes by SMS are off until a full administrator stores a key. Outside the tests only numbers in `CW_SMS_PREVIEW_RECIPIENT` can receive one. Rules, limits and what is not proven: [docs/professional-kyc](../../docs/professional-kyc/README.md).
