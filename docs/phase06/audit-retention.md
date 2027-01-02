# Retention of audit and personal data

Nothing is deleted automatically today, except expired sessions and registration limits. **No period below is active.** The periods are decisions of the owner, with advice from a lawyer and an accountant: tax records, the Digital Personal Data Protection Act and the terms of the website all have a say.

| Data | Where | Grows with | Now | Decision needed |
|---|---|---|---|---|
| Audit log of administrators | `audit_logs` | every change | kept forever | Period. The archive tool is ready |
| Sessions | `auth_sessions` | logins | removed when expired | none |
| Orders, refunds, payouts, earnings | `payment_orders`, `payouts`, `reviewer_earnings` | sales | kept forever | Never delete without the accountant |
| Projects, evidence, certificates | `certification_projects` and files | projects | kept forever | Period after the end of a certificate |
| Activity of a project room | `room_history` inside the project | every action | kept forever | See below |
| Chat messages | `room_messages` | use | kept forever | Period after the project ends |
| Energy bills and audits | `energy_bills`, `energy_audits`, `energy_documents` and files | clients | kept forever | Period after the end of the contract |
| Leads, enquiries, bookings, assessments | `leads`, `enquiries`, `bookings`, `assessment_results` | visitors | kept forever | Period for people who never became clients |
| Applications of professionals | `reviewer_applications`, `reviewer_documents` | applicants | kept forever | Period after a refusal |
| Notices | `notifications` | events | kept forever | Period |
| Request logs | log files of the server | requests | depends on the server | 90 days is usual. They hold no names or addresses |
| Backups | backup folder | nights | newest 14 | Deleted data stays in backups until they are replaced |

## Archive tool

`mongo-migration` has the mode `ARCHIVE` for `audit_logs`. It writes records older than the limit to a compressed file, reads the file back, compares every record with the database, and removes nothing unless `CW_ARCHIVE_REMOVE=yes`. A removal is itself recorded in the audit log.

```sh
export CW_SNAPSHOT_URI=mongodb://127.0.0.1:27017 CW_SNAPSHOT_DB=...
export CW_ARCHIVE_DIR=/safe/folder CW_AUDIT_KEEP_DAYS=730     # at least 400
java -jar backend/java/mongo-migration/target/mongo-migration-*.jar ARCHIVE
```

Copy the file and its `.sha256` to a second place. `mongoimport` reads it again.

## Known limit

The activity of a project is stored inside the project record, as in FastAPI. MongoDB refuses a record above 16 MB. At roughly 300 bytes for an entry that is tens of thousands of actions in one project, so it is not urgent, but the history should move to its own collection after the cutover. Doing it now would break the shared data format.
