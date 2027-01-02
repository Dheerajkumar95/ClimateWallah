# Phase 02, Section 09: Complete backend compatibility

FastAPI stays the only production backend. This section makes the Java services answer the existing API the way FastAPI does, and proves it by running both on separate, disposable databases. No route, account, payment, data or deployment was switched.

## Result

* All 382 FastAPI operations have a Java handler. The section started at 376. The six new ones are the four `/api/access/admins` operations and `GET /api/admin/overview` with `PUT /api/admin/overview/cards`.
* Every operation was called on both sides. [contract-matrix.json](contract-matrix.json) holds, per operation: handler, Java target, frontend callers, principals, success shape, statuses, storage effects, test cases, reviewed differences and status. Its `summary` holds the current counts.
* The counts of operations and the counts of comparisons are different numbers. A comparison is one request with one principal and one state.
* Every difference is either fixed or listed with its reason in [accepted.py](../../backend/java/contracts/accepted.py). The matrix repeats the reasons per operation.
* The frontend callers come from a static scan. A computed address can be missed, so an empty list does not prove that an operation is unused.

## Not proven by this comparison

These operations were compared for refusals only. Do not route them to Java before the named check.

| Operation | Why no success case | Needed check |
|---|---|---|
| Client, reviewer and auditor registration, resend of codes, `POST /api/energy/auditor/apply` | FastAPI refuses to register while email is off. The code confirmation and the password reset are compared with prepared codes. | Played in a browser with a loopback mailbox on both sides in [Section 10](section-10.md). A real mail provider is still open |
| Project copilot, document screening, asset photo scan, `ai-settings` save and test | External AI is off | A provider sandbox and an approved key |
| `GET /api/energy/audits/{id}/generation-status` | FastAPI answers 404 for an idle audit because of a defect. Java answers `idle`, as the code intends. | Product decision |
| `GET /api/uploads/payment/{filename}` | No writer and no frontend caller exist | Remove or define the use |

## Decisions that need the owner

1. **Refund and cancel of a transaction** exist only in Java and are limited to full administrators. The frontend has no caller. Decide whether delegated finance administrators may use them.
2. **Certificate and docket files.** FastAPI fails to build them for the current checklist. Java builds them with a simpler layout. The branded layout needs approval before a switch.
3. **Website staff.** FastAPI lists client invitations between public staff, because both share `team_members`. Java separates them.
4. **Deletion of an energy draft** in Java is refused unless the payment database is configured, so that a paid audit can never disappear.

## Data

[Migration](../../backend/java/README.md#section-08--mongodb-rehearsal) has a new read-only mode `RECONCILE`. It reports owners, duplicate identifiers, SHA-256 digests of all stored files, references without a target, files without content, password formats and sealed fields as counts, never as values. It was run on a database filled by the comparison itself. Run it on a sanitized restore before any copy.

| Item | State |
|---|---|
| `users`, `team_members` | Unresolved owner. Both mix records of different services and need the reviewed split. |
| Payment and earning collections | The ownership map names `cw_pay` and `cw_earn`. The payments service reads both from one database. The map or the service must change before a copy. |
| Payout profile, gateway credentials, AI key | Sealed by Python with Fernet. Java uses AES-GCM with its own key. They need a controlled conversion or new input. |
| Reviewer documents and room files | FastAPI stores a path, Java a GridFS identifier. The conversion must keep the digest. |
| Receipts | Java uses the full order number. Existing receipts keep theirs. |

### Indexes and query plans

The comparison copies every FastAPI index into the Java databases, as a migration does. This found two defects, both fixed in this section:

* Four services created an index with the name of an existing one and other options, and stopped at startup. They now keep an existing unique index.
* A partial index on a type condition is never used for lookups by MongoDB. Sign-in, registration, order and webhook lookups scanned the collection. The condition is now a range that MongoDB can use.

`run.py --plans` records the plan of every query of the Java services. The remaining scans are complete lists for an administrator page or export, small fixed collections (settings, checklists, website content), and reports over all orders. The reports need a date range index and load test on realistic volumes before a switch.

## Security checks

* All principals call all operations: anonymous, client, another client, reviewer, second reviewer, auditor, main administrator, and administrators with view, manage, no and blocked grants. Changes without a CSRF token are refused.
* A changed, blocked or removed account and a reassigned reviewer lose access on the next request.
* Seven days without activity end a session. A background renewal does not count as activity. This is tested with a controlled clock.
* The gateway exposes no `/internal` path. The 23 operations that exist only in Java are the two transaction actions above and 21 internal calls. The matrix lists them.
* Payments accept only synthetic fixture keys. No real order, capture, refund or payout can be made.

## Remaining before any traffic

* The gateway forwards the reviewed read operations only. Every other operation needs an explicit route, limits and a rollback plan.
* Load, failover and memory of all services together are not measured.
* A visual comparison of the generated PDF files is not part of this section. The browser run of the frontend against the Java services is in [Section 10](section-10.md).
