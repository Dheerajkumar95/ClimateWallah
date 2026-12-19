# ClimateWallah workspace design and verification map

The source table gives 12 ranges totalling 262. This is a group-level map. No per-item acceptance text was supplied with that table. The 25-item PR tracker is a separate list.

## System boundaries

```mermaid
flowchart TD
  A[React route] --> B[Session and CSRF checks]
  B --> C[Role and module authorization]
  C --> D[Project membership and edit state]
  D --> E[Certification and project room]
  D --> F[Energy workflow]
  C --> G[Billing and administration]
  E --> H[(MongoDB and private files)]
  F --> H
  G --> H
  E --> I[Authorized export or provider call]
  F --> I
  G --> I
```

Role authorization runs on the server. Buttons express the current UI state. A contact is separate from a login. Invitations require a verified client identity and acceptance. Revoking project access does not erase history. Never use a shared client password for staff.

| Source range | Count | Code and behavior | Verification remaining before rollout |
|---|---:|---|---|
| 1–22 | 22 | App.js splits routes. EnergyWorkspace and workflow.py load generation state separately, preserve the 12-bill check and guard access. | Mobile, tablet, desktop and real bill layouts |
| 23–49 | 27 | certification_service, gnb_v4, Worksheet and calculations.mjs handle commercial owner and tenant variants. Projects retain their template snapshot. | Technical review of alternative paths and active published evidence labels |
| 50–67 | 18 | CookiePreferences, ChecklistBuilder and Access provide preferences, document guidance, tutorials and admin controls. | Audit all deployed third-party scripts against consent |
| 68–100 | 33 | Room, collaboration and ProjectTools handle invitations, scope, evidence, message receipts and history. | Multi-device receipt timing and network recovery |
| 101–120 | 20 | Bounded list queries, batched lookups, route chunks, versioned exports and separated services. | Production volume and latency measurement |
| 121–136 | 16 | Review, partial decisions, evidence checks, finalization and internal assessment documents in portal.py. | Real office document and wording approval |
| 137–166 | 30 | Reviewer and auditor profiles, verification, quota, renewal reminders and earnings. | Staging checkout, renewal, scheduler and reconciliation |
| 167–178 | 12 | access.py module grants, eight restricted operations and recent grant history. | Review existing unrestricted accounts, test production role assignments |
| 179–198 | 20 | Owner handoff ZIP, manual filing, separate authority PDF upload, verification and publication. | Authorized external filing and SMTP delivery |
| 199–218 | 20 | Submission snapshots, change comparisons, agenda, change requests and forwarded lock. | Exercise concurrent reassignment and late updates |
| 219–248 | 30 | Readiness, scenarios, selected document review, Copilot, reuse, inspection and professional outcomes. | Live provider accuracy, site camera and organization-wide analytics |
| 249–262 | 14 | Versioned passport JSON, private file endpoints and provider boundaries. | Third-party contracts, supported hardware and authority approvals |

## Assignment and version rules

A draft can be edited by its owner or accepted editors. On submission the server stores a version snapshot. The project is routed through admin assignment or back to its existing reviewer. Reviewer assistance requires opt-in and an active assignment. A changes request reopens client work. The reviewer forwards to admin after mandatory and applicable evidence checks. The admin records the final internal decision. An authority-issued document is a separate record. Only an administrator can verify and publish it. Verification is manual.

The project passport can be read by its owner, assigned reviewer or authorized administrator. It excludes file bytes, storage keys, contact lists, unverified authority references and discussion content. The downloadable ZIP contains private evidence, excludes rejected items and is limited to 250 MB of evidence. Confirm each document before manual filing.

## API contracts

| Method and path under /api | Return and policy |
|---|---|
| GET /collaboration/{pid}/v1/passport | climatewallah.building-passport.v1 JSON. Optional download=true. Null authority until verified. |
| POST /collaboration/{pid}/v1/evidence/{fid}/screen | Explicit owner consent. Up to 5 MB PDF, JPEG or PNG. Summary, observations and gaps. Advisory response only. |
| GET /collaboration/{pid}/feed | Newest 40 entries. Pass before and cursor from the earliest timestamp and ID for older entries. Poll with revision to skip unchanged content. |
| GET /collaboration/{pid}/agenda | Open or closed items. Offset pagination, 25 per page. |
| GET /energy/audits/{id}/generation-status | Authorized audit state, generating or idle. The full audit supplies the final report. |

Use the existing session and CSRF handling. No anonymous export URLs. Changes to v1 should be additive. Introduce a separate version for incompatible changes. No automatic submission to IGBC, external building system, utility or other authority.

## Performance and release checks

- Portfolio list endpoints batch user lookup. A regression test exercises 1,000 summaries and requires one user lookup. Mongo projections omit project evidence and history.
- Chat checks membership before returning an unchanged response. Polling pauses in hidden tabs. Older pages use an ID tie-breaker. The agenda is separate from recent chat.
- Energy detail reads independent collections concurrently. Progress calculation skips full workbook calculation. Report polling reads the generation state.
- The professional dashboard uses the current assignee. It shows median turnaround and a six-month series in India time. Unknown dates are omitted from duration metrics. Quotas use UTC calendar months. Mean absolute points adjustment is descriptive and should not be used to rank professionals.
- Before release measure cold and warm browser loads, API p50/p95, response sizes and database query plans with representative data. CI checks correctness and query counts. CI does not measure production speed.
- Confirm SUPER_ADMIN_ID, existing billing policy and applicable grants. Run the isolated workflow and check identity isolation, old version exports, publication retries and payment reconciliation with staging providers. Monitor index creation on existing deployments.

## Additional coverage for the five partial groups

These ranges identify the discussion groups. Their sizes alone cannot establish individual acceptance results.

- 23–49. Commercial EE 2 and 3 use a method selection with occupancy checks. Switching methods clears incompatible inputs after confirmation. Estimates remain subject to review.
- 137–166. Plan renewals use an order identifier and a conditional update. Retrying an applied order must not extend a subscription twice. Distinct concurrent renewals must both count. Verify live provider callbacks separately in an authorized environment.
- 179–198. Administrators record authority events, references and dates after external filing. Clarifications and resubmissions retain the locked review record. No authority credentials or direct submission are involved.
- 219–248. Open Portfolio analytics in certification projects. Results load on demand. Filter by year, city, occupancy or status and export the selection. Compare only similar rating versions. The award metric requires a verified record.
- 249–262. GET /api/collaboration/v1/portfolio returns up to 100 summaries per page. Pass next as after until null. Clients see their own projects. GET /api/energy/audits/{id}/v1/monthly-consumption applies audit access checks and exports only confirmed monthly kWh, with null for unknown readings. In Bills, compare a local UTF-8 CSV with header month,kwh and one YYYY-MM row per available month. Missing readings are excluded and zero bills have no percentage. This exchange does not connect to live hardware or BIM.
