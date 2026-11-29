# ClimateWallah presentation accounts

This release provides nine optional presentation accounts in the existing
React / FastAPI / MongoDB application. There is no demo-login button or password
on the public login page. The existing administrator is preserved.

## The nine accounts

All accounts use `/portal/login`; role routing opens the appropriate workspace.

| Email | Profile | Workspace |
| --- | --- | --- |
| client1@gmail.com | Aarav Mehta · Aster Business Parks · Bengaluru | Client |
| client2@gmail.com | Kavya Sharma · Meridian Workplaces · Gurugram | Client |
| client3@gmail.com | Neel Iyer · Verdant Spaces · Pune | Client |
| auditor1@gmail.com | Ishita Rao · Aster portfolio | Auditor |
| auditor2@gmail.com | Vikram Desai · Meridian portfolio | Auditor |
| auditor3@gmail.com | Ananya Nair · Verdant portfolio | Auditor |
| reviewer1@gmail.com | Nandita Sen · Aster assessments | Reviewer |
| reviewer2@gmail.com | Rohan Kapoor · Meridian assessments | Reviewer |
| reviewer3@gmail.com | Meera Joshi · Verdant assessments | Reviewer |

The supplied email strings are identifiers for this presentation. They are not
verified, owned mailboxes. The application suppresses outbound email to all nine
addresses and to other users marked as demo accounts. Profile email and role are
read-only, and demo flags remain server controlled. A demo cannot use the
external AI, payment or payout paths. Its existing bills and equipment records
are available for a complete local walkthrough. Normal accounts continue using
the configured services.

Passwords are deliberately absent from source code, seed data, documentation,
build artifacts and the public login UI. Enter the three passwords supplied by
the project owner at the hidden CLI prompts. Each password is hashed with
bcrypt; no plaintext credential is stored in MongoDB.

## What is created

With a snapshot of 29 November 2026, the data contains:

- 9 users, 6 permanent buildings and 30 annual energy audits across 2022–2026.
- 341 monthly bill records, including confirmed values, values awaiting review,
  missing months and a historical gap that can be backfilled.
- A labeled synthetic PDF original for each bill, stored in the existing private
  energy GridFS bucket; all download links use the usual authorization checks.
- 90 equipment entries, 36 actions and 12 calculated illustrative scenarios.
- 23 demonstration professional review snapshots for complete annual datasets.
- 12 building assessments with different review stages and the existing
  assessment templates; there are no official certificates or real payments.
- 6 site visits, 6 evidence requests, 12 conversation messages, 30 audit events
  and 27 notifications, with a mixture of read and unread items.

Names, companies, utility values, credentials and records are fictional. Each
client's buildings, electricity totals and work stages differ. Each auditor and
reviewer sees only the records assigned to that identity. Year filters use the
bill's consumption period and the assessment reporting year. Partial periods
remain partial and do not create fabricated annual performance results.

## Install manually on the intended database

Deploy the application update first. Run from the checkout actually used by the
service, using the private deployment instructions supplied to the owner. A
separate staging checkout does not update the live application. The seed does
not change the web server, build the frontend, restart the service or change
any settings.

The command reads `backend/.env`; explicitly supplied `MONGO_URL` and `DB_NAME`
take precedence. The read-only plan prints the database name and scope so the
operator can verify the destination without revealing the database URL.

```bash
# Run from the deployed application checkout.
backend/venv/bin/python backend/demo_seed.py seed --as-of 2026-11-29
```

If that target is correct, apply it and enter the three owner-supplied passwords
when prompted. The prompts do not echo the passwords or store them in shell
history.

```bash
CW_DEMO_SEED_ENABLED=true backend/venv/bin/python backend/demo_seed.py seed --apply --as-of 2026-11-29
```

For controlled automation, the equivalent input variables are
`CW_DEMO_CLIENT_PASSWORD`, `CW_DEMO_AUDITOR_PASSWORD` and
`CW_DEMO_REVIEWER_PASSWORD`. Do not put their values in a committed `.env`, shell
script, CI configuration or PR description.

The seed is not run automatically at startup. It checks all identities and
record IDs before writing and refuses to replace a real user or administrator.
An interrupted seed can be run again: stable IDs prevent duplication and existing
demo edits are retained. Existing demo passwords stay unchanged on repeat runs.
Use `seed --apply --reset-passwords` only when intentionally resetting the three
demo role passwords.

## Verify the walkthrough

1. Sign in separately as each of the three clients. Verify the company name,
   two buildings, electricity values and year filter are different.
2. Open an energy audit, download a sample bill and inspect pending months.
3. Sign in as the corresponding auditor. Check assignment scope, action plan,
   site visit and conversation history.
4. Sign in as each reviewer. Open an assigned building assessment and inspect
   the sample responses and comments.
5. Edit a profile, upload a photo and reload. Mark one notification as read and
   verify its unread state persists. The notification dot must reflect unread
   data, not a decorative permanently visible badge.
6. Verify the existing administrator still signs in and the public login page
   contains no presentation shortcut or published password.

Creating source code for these accounts does not make them active on the live
website. Their credentials work only after the seed succeeds against the
database used by that deployment.

## Remove only presentation data later

All seeded documents carry both `is_demo: true` and
`demo_batch_id: climatewallah-showcase-v04`. The cleanup command uses both fields,
never an email suffix or a blanket collection deletion.

Inspect the scope first:

```bash
backend/venv/bin/python backend/demo_seed.py cleanup
```

Remove the tagged batch after the presentation is no longer needed:

```bash
CW_DEMO_SEED_ENABLED=true backend/venv/bin/python backend/demo_seed.py cleanup --apply
```

This also removes the batch's tagged private energy files, profile photos,
reviewer documents, evidence uploads and review assignments. File cleanup checks
the current general upload bucket as well as the private energy bucket.
Existing administrators, real user records, website content, AI settings,
SMTP settings, tariffs and payment configuration are outside its delete scope.
If an untagged record references a demo user, building, project or audit, cleanup
stops before deleting anything. Review that record and explicitly tag it only
if it is part of the demonstration, or move the real reference to the correct
live owner. Never resolve this by dropping the database.

## Automated verification

Pure integrity checks:

```bash
backend/venv/bin/python -m pytest -q backend/tests/test_demo_seed.py
```

The optional lifecycle smoke test creates a randomly named isolated test
database, checks collisions, hashing, repeatability, sample files, dry-run and
selective cleanup, and deletes only that test-created database:

```bash
RUN_DEMO_SEED_SMOKE=1 MONGO_URL=mongodb://127.0.0.1:27017 backend/venv/bin/python -m pytest -q backend/tests/test_demo_seed.py
```
