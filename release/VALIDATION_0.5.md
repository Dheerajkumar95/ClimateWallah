# ClimateWallah 0.5 — validation evidence

Validation date: 29 November 2026. Checks used the production React build,
FastAPI and an isolated local MongoDB 7 database. The live server and live
external services were not used for these checks.

## Build and browser results

| Check | Result |
| --- | --- |
| React production build with `CI=true` | Passed |
| Existing session and role-routing tests | 8 passed |
| Browser acceptance groups | 12 passed |
| Uncaught browser page errors | 0 |
| Theme and shared component syntax / whitespace checks | Passed |

Chromium exercised the following on the built application:

- Normal sign-in for all nine presentation users, without public demo controls.
- Different client portfolios and rejected cross-client audit access.
- Role overviews for client, auditor, reviewer and administrator.
- Historical consumption-year selection using the 2022 records.
- Notification unread dot and mark-all-read operation; equal 44px header buttons.
- Profile edits persisted through reload and a private avatar upload displayed.
- Audit deep links, Bills and Messages tabs and a persisted conversation message.
- Reviewer assessment detail opened from its existing workflow.
- Administrator Website / Software switching retained the shell and session.
- Billing computed colours, raised cards, inset fields, switch keyboard state
  changes, autocomplete metadata and sidebar scroll containment.
- AI settings, administrator client/project lists and website settings rendered
  through the shared palette.
- Client, auditor and reviewer phone dashboards/profiles, billing, AI settings,
  conversation and authentication screens had no horizontal page overflow at
  390px. Desktop verification used 1440px; sidebar containment also used a
  754px-high viewport.
- Leaving software routes removed the software theme from the public website.
  Reduced-motion preferences disabled control transitions.

Screenshots were visually reviewed to check alignment, contrast, input nesting,
profile covers, table scrolling and mobile wrapping. Captures remain private;
no browser screenshots or test credentials are published in this repository.

Backend source, schemas and dependencies are unchanged in this release. The
existing preflight continues to run backend unit and isolated MongoDB/API
checks, alongside the frontend build and role-routing checks. Browser coverage
is limited to the workflows listed above, not every browser or legacy page.

Live Gemini requests, SMTP delivery, Razorpay transactions and payouts were not
triggered. Service activation continues to depend on the existing deployment's
configuration and credentials. No production data was changed by this validation.
