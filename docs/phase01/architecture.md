# Migration design

## Decisions

1. Keep one repository with a Java 21 Maven reactor, the existing FastAPI application and a single React build during migration. Keep the UI route tree stable. Future independently released frontend modules must first agree on session ownership, shared UI versions and failure isolation.
2. Give each domain a single write authority. The Java rehearsal runs on isolated stores. FastAPI retains existing writes until a route has passed comparison and a separately approved rollout. A calculation endpoint is never an authorization decision.
3. Use synchronous HTTP for interactive reads and validated commands. Use durable asynchronous work for analysis and other slow effects. Keep Python for the analysis engine. Use Redis only for approved public data and retain MongoDB as the durable record.
4. Preserve public request and response shapes through adapters. Keep existing unversioned and v1 routes stable. Add a new version for incompatible changes. Keep internal endpoints private.
5. Avoid exposing ten listeners on the current host. Evaluate co-location and individual scaling with measurements during deployment planning. Routing, migrations and payment activation each need independent rollback decisions.

## High-level design

The solid path is the existing application boundary. Dotted paths are isolated rehearsals or proposed integration points.

```mermaid
flowchart TD
  UI["React workspace"] --> Web["Nginx"]
  Web --> PY["FastAPI"]
  PY --> Live["Existing MongoDB and GridFS"]
  Web -.-> Edge["Gateway preview"]
  Edge -.-> Health["Certification health"]
  Edge -.-> Reads["Allowlisted public reads"]
  Reads -.-> PY
  Edge -.-> Services["Future domain routes"]
  Services -.-> Identity["Identity and grants"]
  Services -.-> Stage["Isolated owner stores"]
  Stage -.-> Queue["Outbox and RabbitMQ"]
  Queue -.-> Worker["Job worker"]
  Worker -.-> AI["Private Python analysis"]
  Worker -.-> Stage
```

| Owner | Runtime | Responsibility |
|---|---|---|
| Edge | gateway 18080 | Exact GET allowlist for preview. Never forward arbitrary identity assertions. |
| identity | identity-service 18081 | Authentication, rotation, revocation and administrative rights. Resource owners check project grants. |
| public | public-service 18082 | Published catalog and public settings projections. |
| cert | certification-service 18083 | Criteria, scoring, project transitions, review and assignment. |
| energy | energy-service 18084 | Buildings, audits, confirmed bills and revisioned reports. |
| docs | documents-service 18085 | Content policy and proposed blob lifecycle. Owning domain grants document access. |
| pay | payments-service 18086 | Pricing and proposed order, capture and refund state. |
| earn | earnings-service 18087 | Professional eligibility and proposed payout ledger. |
| room | collaboration-service 18088 | Channels, task state and messages. |
| views | insights-service 18089 | Derived diagnostics and projections. Never the source of payment or permission truth. |
| ai | Python analysis and job-worker | Private analysis by reference. The owner map separates AI settings from energy reports. |

The platform-web library owns transport conventions only. The offline mongo-migration module owns no customer domain. See the [full physical collection map](inventory.json) for the current rehearsal boundaries.

## Low-level design

### Authentication and role resolution

The shared React session represents loading with null, signed out with false, and authenticated with a validated principal. Resolve role from the server. Super Admin is an admin with a server-controlled capability. App routing cannot grant privileges. Keep the dedicated admin endpoint distinct from the unified login contract. The latter currently checks admin accounts first. Do not silently change collision handling during migration.

Read the current principal on reload. For protected writes require the existing cookie and CSRF protocol. Share concurrent refreshes. Reject stale responses when the session generation changes. A renewed session may retry a safe GET or HEAD once. Never replay an upload, decision or financial write automatically. A network failure must remain distinguishable from a confirmed logout. Reject a different principal when resuming a locked tab.

### Review and correction

```mermaid
flowchart TD
  Request["Decision request"] --> Scope{"Current assignment and criterion?"}
  Scope -->|No| Deny["403"]
  Scope -->|Yes| Version{"Current version?"}
  Version -->|No| Conflict["409 and reload"]
  Version -->|Yes| Validate{"Valid score and action?"}
  Validate -->|No| Invalid["422"]
  Validate -->|Yes| Save["Conditional project update and history"]
  Save -->|Changes requested| Notice["Notify eligible editors"]
  Notice --> Correction["Authorized correction with reply"]
  Correction --> Recheck{"Still requested and current?"}
  Recheck -->|No| Stop["Reject stale or unauthorized write"]
  Recheck -->|Yes| Review["Return criterion for review"]
  Save -->|Decision| Result["Refresh criterion and score"]
```

Use `backend/python/app/api/reviews.py` and `backend/python/app/services/project_access.py` as behavior references. Resolve actor, project and criterion server-side. Preserve the project version token and role checks on every update. A reviewer decision requires submitted, assigned or under_review state. A correction requires under_review and Changes requested on that specific key. Validate mandatory compliance separately from positive optional claims. Store the previous and resulting values with actor and criterion. A notification is not proof of access. Recheck membership on the linked read.

### Files, payments and asynchronous results

| Command | Preconditions | Commit point and recovery target |
|---|---|---|
| Replace evidence | Current membership, section rights, expected version and permitted content | Stage content privately. Commit a conditional reference swap and history. Retain the old reference until success. Collect orphan staging files separately. |
| Submit project | Stage-specific requirements, valid claims, current owner or delegated grant, applicable fee state | Re-read authoritative pricing and status. Transition once with the expected revision. A repeated request returns the original outcome or a conflict. |
| Apply payment | Verified provider response, expected account, order, currency and integer amount | Deduplicate provider event and order transition. Persist effect intent before acknowledgement. On an unknown result reconcile provider state before retry. |
| Assign professional | Authorized admin and current assignment | Replace the association conditionally. Invalidate old editing rights and pending jobs. Determine earnings from the eligible final completion record. |
| Generate analysis | Current consent, input revision, account scope and immutable bill snapshot | Use event ID, owner reference and revision. Deduplicate deliveries in the inbox. Recheck before persisting. Discard stale output and reconcile uncertain paid calls. |

These are target write contracts. Rehearsal rules do not implement all persistence or external effects. For each operation log a sanitized request ID, domain, outcome and elapsed time. Exclude credentials, OTPs, raw files and payment payloads. Track denied requests, conflicts, queue age, stale results and duplicate suppression separately.

### Rollback boundaries

Shift one verified read at a time. On a mismatch restore its previous upstream. For writes, stop intake, drain outstanding commands, reconcile committed effects and restore the authoritative owner before restoring routing. Never send the same write to both systems. No automatic fallback after a payment or payout attempt.
