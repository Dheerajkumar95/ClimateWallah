# Phase 02, Section 10: Browser journeys on isolated staging

FastAPI stays the only production backend. This section plays complete journeys in a real browser, with the unchanged production build of the React application, once against FastAPI and once against the Java services. "Staging" is a set of local, disposable databases and services with synthetic data. No server, route, account, payment or deployment was touched.

How it works and how to run it: [backend-java/browser](../../backend-java/browser/README.md).

## What was played

| Role | Journeys |
|---|---|
| Visitor | All public pages with details, on a desktop and a phone size |
| Client | Registration with a mailed code, wrong and expired codes, resend, password recovery, project form, evidence, submission, correction, certificate, energy audit from the empty form to the signed review, checkout, receipt, refund, deletion of drafts |
| Project member | Invitation, joining, limited access, expired invitation |
| Reviewer | Application, approval, plan purchase and expiry, evidence review, correction request, partial approval, forwarding, loss of access after a reassignment, payout account and payout |
| Auditor | Application, approval, plan purchase and expiry, information request, site visit, review record, signature, loss of access after a reassignment |
| Delegated administrator | Full, view only, no modules and blocked actions; assignment and reassignment |
| Super administrator | All content and software pages, administrator grants, payment settings, prices, final decision, earnings, payouts |

Sessions, accounts, invitations and codes were also played after their expiry. Every step compares visible text, form controls, a full page picture, short messages, console errors, API requests and the stored records.

## Result

| Group | Journeys | Steps compared | Open differences | Reviewed differences |
|---|---|---|---|---|
| Pages of all roles | 9 | 289 | 0 | 8 |
| Onboarding, access, expiry, recovery | 7 | 84 | 0 | 49 |
| Certification project and drafts | 2 | 52 | 0 | 94 |
| Energy audit and drafts | 2 | 38 | 0 | 18 |
| Payment, refund, plans, payouts | 3 | 50 | 0 | 86 |
| Total | 23 | 513 | 0 | 255 |

A reviewed difference is counted each time it appears, so one reason can count many times. No journey and no step is skipped. A separate control run changes the Java side on purpose and passes only if the comparison reports every change.

The website tour was repeated once after its picture step was made independent of the moving slides of the home page. The table shows that second run.

## Defects found and fixed in Java

These did not show in the comparison of single requests, or were noted there as a difference in wording only.

1. **Checkout never opened.** A submission or expert request that must be paid answered 402 without the price. The page needs the price to open the payment panel, so no client could pay for a project or an audit. The answer now holds the same quote as FastAPI, and a sentence for a person who is not the owner. The price calculation is shared by the payments, certification and energy services.
2. **Weak password.** Registration, change and reset showed a general message. They now name the rule that is not met.
3. **Energy bills.** Refused uploads and confirmations showed a general message. They now give the same reasons as FastAPI, for example for a file that is not a PDF or a month that already has a bill.
4. **Review report.** The PDF had no client, reviewer, claimed points, evidence state, recommended score or reviewer observations, and lines broke inside words. The facts are now complete. The layout stays plain, see below.
5. **Payout note.** An empty note was stored as an empty text instead of no value.

The allow list of the preview mailbox (`CW_OTP_PREVIEW_RECIPIENT`) now takes several addresses separated by commas. Without it, still nothing is sent.

## Open gaps

* **Invitation, assignment and decision mail.** Java sends mailed codes only. It creates the invitation, shows it in the application and says that no mail was sent. This needs a decision and an implementation before a switch.
* **External AI, a real mail provider and the real payment provider** were not used. The mailbox and the payment provider are loopback fixtures. Payment keys are synthetic, and no money can move.
* **Production routing.** The test site sends each API path directly to the service that owns it. The gateway forwards reviewed read operations only, as described in Section 09.
* **Other browsers.** Only Chromium was used. Load, several instances and failover were not tested.

## Decisions that need the owner

1. May delegated finance administrators refund and cancel transactions? The application has no button for either. The journeys play refunds as signed events of the provider.
2. Certificate, docket and review report have a plain layout in Java. Is it enough, or should Java reproduce a branded layout?
3. Which sandbox accounts for mail and AI may be used for the remaining checks?

## Visible differences that were reviewed

* Receipt numbers are longer in Java, because they hold the full order number. They wrap in narrow table columns.
* Java offers the certificate and the docket for download. FastAPI does not produce them for the current checklist.
* FastAPI lists client invitations between the website staff. Java separates them.
* Java also tells the client in the application about a refund.
* A stored time that a page prints without formatting ends in `Z` in Java and in `+00:00` in FastAPI. Both name the same instant.

The complete list with reasons is in [reviewed.py](../../backend-java/browser/reviewed.py).
