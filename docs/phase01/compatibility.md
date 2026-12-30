# Feature and compatibility register

Each row gives a legacy entry point relative to /api, the present migration boundary and a test to run before transfer. The full method and handler list lives in [inventory.json](inventory.json). These are acceptance criteria. The Phase 01 tests check structure and contract anchors only.

| Area | Legacy operation or module | Current boundary | Required scenario before cutover |
|---|---|---|---|
| Public website, SEO and CMS | GET /public/settings, server.register_crud | Twelve read signatures overlap | Compare ordering, active filters, SEO fallback and hidden drafts. Never send private settings. |
| Client and professional onboarding | POST /auth/client/verify-otp, /auth/reviewer/verify-otp, energy applications | Python | Expiry, resend and duplicate signup preserve status and account identity. |
| Authentication | POST /auth/login, /admin/auth/login, GET /auth/me | Partial preview | Compare admin-only login with unified login. Verify client, reviewer, auditor, delegated admin and root. Reject inactive accounts and mismatched identities. |
| Access and account management | /access/admins, /workspace/profile | Python | Only authorized root actions change delegated rights. Revocation takes effect on the next protected request. |
| Dashboard and analytics | GET /workspace/dashboard, PUT /workspace/dashboard/preferences | TypeScript UI, Python API | Preserve account, year, period and building filters. No unrelated empty service cards. Distinguish zero from unknown usage. |
| Certification project | POST /client/projects, PUT /client/projects/{project_id}/assessment/{slug} | Internal calculation probes | Compare template version, stages, mandatory results, shared water inputs, totals and draft locks. |
| Review and expert assistance | POST /admin/portal/assign, /reviewer/projects/{project_id}/submit-draft | Python writes | Test assisted draft versus normal submission, explicit editing grant, reassignment and former assignee denial. |
| Credit correction | POST /collaboration/{pid}/decision/{key}, /correction/{key} | Decision rules only | Compare claimed and verified points, stale version, request, resubmission, audit diff and in-app recipients. |
| Evidence and guidelines | POST /client/projects/{project_id}/files, GET /uploads/evidence/preview/{pid}/{source}/{fid} | Preflight only | Compare file bytes, names, versions and access. Published checklist PDF must match criterion and version. Multiple uploads and stage filtering are enhancement cases requiring separate approval. |
| Team and invitations | /team, POST /collaboration/{pid}/invite | Python | Test seven-day expiry, block, remove, section grants and rejected escalation. |
| Chat, meetings and activity | /collaboration/{pid}/messages, /activity, app.energy.room | Room rules only | Isolate channels. Check read state, timing, ordering, attachment access and paged activity. |
| Energy audits | POST /energy/drafts, /energy/audits/{id}/submit | Partial rules | Compare month coverage, missing bills, tariff units, confirmed values and auditor scope. |
| AI and reports | POST /energy/audits/{id}/analysis/generate | Rehearsal worker | Require current consent and revision. Compare deterministic totals. Ignore stale output and reconcile provider timeouts. |
| Billing | POST /payments/verify, /webhooks/razorpay | Quotes only | Compare integer paise, test-mode exemption, signature checks, duplicate delivery and failed capture. Refund execution is a separate workstream. |
| Professional accounts | GET /reviewer/account, /reviewer/invoices, POST /webhooks/razorpayx | Eligibility only | Compare subscriptions, final assignee and ledger entries. Replaying an event must not create another payout. |
| Admin operations, legal and notifications | app.api.admin_overview, /admin/portal/notifications, server | Python | Compare scope, unread count, public visibility and delegated actions. |
| GHG, exports and portfolio | app.api.ghg, app.energy.exchange, app.api.portfolio_v1 | Python | Verify units, workbook columns, date boundaries and tenant filters. |

## Contract comparison procedure

1. Derive each request from the pinned legacy route and a sanitized fixture. Record role, owner, revision, flags, stage and expected grants. Include a second organization and a revoked participant. Never copy a real session.
2. Compare verb, route parameters, required fields, omitted versus null values, status, content type, cookies, response keys, stable ordering and errors. Normalize only nondeterministic IDs and timestamps through an explicit mapping. Compare amounts and document hashes exactly.
3. Run write scenarios independently against disposable stores. Compare affected records, before/after audit entries, notifications and outgoing intents. Stub all mail, AI and payment delivery. Do not mirror real writes.
4. Require positive, denied, stale, retry and unavailable-dependency cases. Record mismatches with fixture ID, old/new output and owner. Keep routing on the existing handler while discrepancies remain.

## MongoDB decisions

| Data | Decision and validation |
|---|---|
| users | Hold outside automatic copy. Distinguish principal, professional profile, subscription and permission attributes. Preserve internal and public IDs, case-normalized identifiers and references. Check collisions before creating indexes. |
| team_members | Hold outside automatic copy. Public staff content in server.register_crud and invitation records in app.api.team share this name. Classify by provenance and validated schema. Quarantine ambiguous records. Never expose invitations in public content. |
| Ordinary allowlisted records | Preserve BSON types, nulls, original keys and UTC instants. Compare counts and keys, then compare content. Keep business dates in their original reporting time zone. Do not silently convert ISO strings to BSON dates. |
| uploads_fs and energy_files | Compare each files/chunks pair together, including chunk order, length, checksum, owner and permission references. Fail on missing or orphaned content. |
| Indexes | Compare backend/database.py with actual index metadata on a sanitized restore. Check uniqueness, partial filters, collation and TTL separately. Rehearsal suppresses TTL. Verify bounded tenant queries with execution statistics before enabling traffic. |
| Unknown collections | Exclude, record the missing decision and require owner review. Never infer ownership from a similar name. |

The [Java rehearsal guide](../../backend-java/README.md) describes PLAN, isolated COPY and VERIFY. No operation against production is part of Phase 01.
