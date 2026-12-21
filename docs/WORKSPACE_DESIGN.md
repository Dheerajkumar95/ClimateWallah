# ClimateWallah workspace architecture and verification

This design covers client membership, certification, reviewer decisions, project collaboration and their shared application services. The energy and billing modules use the same session boundary. They own their own state machines. See [the product map](workspace-design.md) for adjacent modules.

## High-level design

```mermaid
flowchart TB
    UI["React role routes"] --> H["Session and CSRF client"]
    H --> API["FastAPI authentication and error handlers"]
    API --> T["Team directory"]
    API --> R["Certification and project room"]
    API --> A["Administration and delegated permissions"]
    API --> E["Energy and billing"]
    R --> S["Private file service"]
    R --> D[("MongoDB")]
    T --> D
    A --> D
    E --> D
    T --> M["Transactional email"]
    J["Six-hour reminder loop"] --> T
    D --> N["User-scoped notification feed"]
    N --> UI
```

The browser requests a role-specific route and sends session credentials. Identity comes from the active server account. Every project read checks ownership, reviewer assignment, administrative scope or an accepted grant. The server checks writes again. The UI can disable an action for clarity but never grants access.

A client owns a team directory. Accepting membership grants no project access. Each project requires a separate accepted invitation with its own access level. For grants with a team ID, a blocked or absent membership denies access even while project snapshots are catching up. Older project grants without a team ID continue to use project membership. A contact is descriptive data only.

### Deployment and trust boundaries

* Serve the production bundle from the web origin and route /api to FastAPI. Keep MongoDB, SMTP credentials and signing secrets server-side. Set FRONTEND_URL to the intended HTTPS public origin and restrict CORS_ORIGINS to deployed web origins.
* Store project evidence privately. File links go through authenticated handlers. Team members can read evidence and project conversation attachments. Project media is restricted to owner, assigned reviewer and authorised admin.
* OTP mail and invitation mail share the existing mail transport and HTML wrapper. Sign-in and acceptance are separate operations. Never put a password or session token in the invitation URL. A failed SMTP send leaves a pending invitation that can be resent.
* Per-credit decisions and replies use the in-app feed. An internal recommendation and an authority-issued certificate have distinct states. Official filing and payment processing are outside this change.

## Low-level design

### Membership and permission contracts

| Operation | Server guard | Persisted result |
| --- | --- | --- |
| POST /api/team | Client, verified account if already registered, matching demo scope, distinct recipient | Owner and normalized email form the unique membership key. Pending invite has an opaque ID and seven-day expiry. |
| POST /api/team/{id}/{action} | Owner for management, verified recipient for accept or decline, compare current ID and timestamp | Accept binds user ID. Resend rotates ID and resets reminder markers. Block closes access. Removal archives history and revokes grants. |
| POST /api/collaboration/{pid}/invite | Owner, active team member, open project | Pending project grant for seven days |
| POST /api/collaboration/{pid}/accept | Invited verified user, unexpired, unblocked, active directory link | Accepted viewer or editor |
| PUT or DELETE /api/collaboration/{pid}/members/{uid} | Project owner, role changes on open projects only | Change access or revoke, append activity |
| GET /api/collaboration/{pid}/activity | Authorised room participant | Ten newest permitted events and a continuation flag |

The reminder loop claims each day-three and day-six marker atomically. It applies to team invitations. A marker records an attempted delivery. SMTP and MongoDB do not share a transaction. A failed send may require manual resend. Multiple processes can run the scheduler.

### Review transitions

```mermaid
stateDiagram-v2
    [*] --> Pending
    Pending --> Draft: Save private scores
    Draft --> Confirmed: Confirm decision
    Pending --> Confirmed: Confirm decision
    Pending --> Requested: Request correction
    Draft --> Requested: Request correction
    Requested --> Resubmitted: Owner or editor replies
    Resubmitted --> Requested: More information
    Resubmitted --> Confirmed: Reviewer decides
    Confirmed --> Requested: Reopen before forwarding
    Confirmed --> Forwarded: All gates pass
    Forwarded --> [*]
```

1. API resolution uses the project template snapshot, with a legacy fallback. Each criterion has its own key. Mandatory items use met. Optional items use claimed and recommended points.
2. Only the assigned reviewer can POST a decision. A partial award must be positive and strictly below the claim. A reason is required for partial approval, rejection and correction. Unclaimed optional items require an authorised claim first.
3. Only the owner or an editor can POST a correction while the item is awaiting changes. Revalidate the claim and reply. The reviewer receives a link to the resubmitted item. Reviewer-assisted changes require the owner's assistance flag, explicit confirmation and a reason.
4. Compare the project version on publication and correction. The database update compares status, reviewer, membership and timestamp, plus any changed response or evidence snapshots. A stale update returns HTTP 409. Refresh and reconcile manually. Do not replay writes automatically.
5. Store each new criterion event once in score_history. Other room events go to room_history. Activity merges both with timeline and suppresses legacy duplicate criterion entries and private events for unauthorised readers.
6. Forwarding derives scores from confirmed decisions. Mandatory compliance, open corrections, undecided claims and stage evidence are checked by the server. The forwarded project is locked for client and reviewer edits. The admin makes the final internal assessment.

### Query plans and scale limits

| Read | Index or data reduction |
| --- | --- |
| Team directory | owner and updated descending |
| Incoming invitations | email, status and expires |
| Membership or assignment | unique membership ID and owner, uid, status |
| Reminder window | status and expires |
| Notification selection | user_id and id, existing read and created_at indexes |
| Room polling and files | Access-only projection or selected evidence metadata. Fetch attachment bytes on demand. |
| Shared project list | Project member projection and one batched active membership lookup |

Startup creates indexes idempotently. Inspect index creation errors before rollout. The isolated test uses a new random database, checks execution plans on 5,000 synthetic memberships and reports median client time for 15 reads. This measures indexed reads on the CI host. Production latency and concurrent capacity require separate measurements.

The directory currently caps lists at 1,000 and shared projects at 500. Activity pages bound the response size, but MongoDB still sorts embedded history. Chat attachment listings and project history can grow. Track document sizes and query timings. For large tenants, move events to a separate collection with a project and descending time index, and migrate to cursor pagination before approaching document limits. Project updates and notification delivery are separate writes. Reconcile persisted state after uncertain network outcomes.

### Errors and verification

FastAPI retains the detail field and adds a request ID. Validation responses exclude raw inputs and context. Server errors return a generic message and log a reference, route pattern, method and exception class. A reverse proxy can still supply its own error page. Review logging and retention settings separately. The React helper formats session expiry, rate limits, validation, network failures and service errors. The client only shares in-flight CSRF lookups.

* Run the enterprise preflight workflow on every pull request. Its isolated MongoDB job exercises directory membership, stale decisions, correction, locks, index plans and error responses. The email tests use a fake transport.
* Browser tests serve the compiled bundle with synthetic API fixtures. They check interactions and document and dialog overflow at seven CSS viewport sizes. They exercise browser layout rather than physical device hardware.
* Before a live rollout verify the deployed revision, HTTPS origin, authorised test account, actual invitation delivery, private file access and status after refresh. Do not treat a green build as evidence of SMTP delivery, physical device compatibility, a security certification or a load test.
* When rolling back, restore matching frontend and backend revisions together. Keep the additive indexes. Avoid downgrading to a version unaware of blocked memberships or pending corrections while those records exist.
