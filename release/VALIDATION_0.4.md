# ClimateWallah 0.4 — validation evidence

Validation date: 29 November 2026. These checks used the production React build,
FastAPI and a dedicated local MongoDB 7.0.16 database. They did not use the live
VPS or its database. All people, companies, bills and projects in the screenshots
are presentation records.

## Automated results

| Check | Result |
| --- | --- |
| Calculation, authentication, workspace and marketplace tests | 78 passed |
| Energy API smoke test with real MongoDB | 1 passed |
| Profile, notification and workspace API smoke test | 1 passed |
| Demo seed integrity, collision, repeatability and cleanup tests | 6 passed |
| All nine demo logins and access isolation API smoke test | 1 passed |
| Demo assignment, fee waiver and external-service boundary tests | 21 passed |
| **Backend total** | **108 passed** |
| Frontend session and role-routing tests | 8 passed |
| React production build with `CI=true` | Passed |
| Python dependency consistency (`pip check`) | No broken requirements |
| Deployment script syntax (`bash -n`) | Passed |

The HTTP smoke suites run as separate processes so the asynchronous MongoDB
client is never reused across closed event loops. Tests require an explicitly
named `cw_ci_` database; they must not be run against live customer data.

## Browser acceptance

Chromium exercised the actual built frontend, API and seeded database at a
1440px desktop viewport and a 390px phone viewport. The checks passed with no
uncaught page errors:

- Ordinary sign-in form, with no demo shortcut or public credentials.
- All three clients, three auditors and three reviewers sign in and reach their
  own role overview; client portfolios contain different buildings and audits.
- Direct cross-client audit access is rejected. API checks additionally exercise
  auditor/reviewer scope, notification ownership and denial of administrator access.
- Notification unread dot, mark-all-read persistence and equal 44px notification
  and profile controls.
- Profile edits persist after reload; a validated private avatar upload displays
  in the account view.
- The 2022 dashboard selects historical bill records, rather than the year they
  were uploaded.
- Dashboard audit links open the selected audit; Bills and Messages tabs work;
  a posted conversation message persists.
- Reviewer assessment detail opens from the existing review workflow.
- The administrator's Website / Software toggle retains the same authenticated
  administrator and navigation shell.
- Dashboard and profile fit the phone viewport without horizontal page overflow.

Screenshots were visually reviewed for alignment, chart readability, form
wrapping, table scrolling and mobile controls. A final profile copy adjustment
explains that an administrator manages presentation-account passwords; production
accounts retain the existing password-reset route.

## Screenshots

The client, auditor, reviewer, administrator and phone screenshots were reviewed
privately and supplied through the project conversation. They are not published
in this public repository.

## Checks after VPS installation

The actual VPS deployment script, domain/CDN caching, live Gemini extraction,
SMTP delivery, live payment processing and the owner's production credentials
were not exercised here. Use [RELEASE_0.4.md](RELEASE_0.4.md) to install the update,
verify its served commit and provision the optional nine accounts. Existing
external-service paths remain configurable; demo accounts are isolated from
external AI, email, payments, payouts and official certificate issuance.

Browser checks validate the listed workflows; they do not represent a complete
regression of every legacy website page or every device/browser combination.
