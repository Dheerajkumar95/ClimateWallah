# Phase 04: certification workflow, files, PDF text and mail

Based on PR #46. FastAPI stays the only production backend. No server, route, account, payment or production record was touched, and no page of the React application changed. All checks used synthetic data, a mailbox on loopback and local disposable databases.

## What is new in the Java services

### Letters

Java sent only codes. It now sends the same letters as FastAPI at the same events. How to switch it on: [backend-java/README.md](../../backend-java/README.md), section "Phase 04 · Mail".

| Event | Recipient | Delivery |
|---|---|---|
| Team invitation, project invitation, invitation sent again | Invited person | At once. The page shows whether it was sent |
| Reminder on day 3 and day 6 of an open team invitation | Invited person | Check every six hours |
| Reviewer assigned to a submitted project | Reviewer, client | Queue |
| Internal decision on a project | Client, reviewer | Queue |
| Decision on a reviewer application, with the welcome PDF if one was chosen | Applicant | Queue |
| Decision on an auditor application | Applicant | At once. The page shows whether it was sent |
| Steps of an energy audit that already create a notification | Client or auditor | Queue, `ENERGY_EMAIL_NOTIFICATIONS` |
| Official certificate of the authority, with the PDF | Client | At once. A failed delivery can be repeated |
| Enquiry and booking on the website | Desk | Queue |

As in FastAPI, drafts, transfers to another reviewer and removed assignments are announced in the application only.

The queue is stored in the database of the service, survives a restart, tries five times and stores each notice once.

Reminders for professional plans (7, 3 and 1 days before the end, and after it) were also missing. They are notifications in the application, and are created only in the paid mode, which stays off.

### Files

* The preview of a file in the project chat always answered "not found". It now opens for everyone who may read the chat, and for nobody else.
* Photos of phones were shown lying on their side in previews. The orientation note of the camera is now used.
* Guidelines: a PDF that needs a password was refused. It is stored as in FastAPI. A project member lost the guideline when the administrator changed the checklist later. The project keeps it for its members too.
* The delivery of an official certificate could not be repeated after a mail failure.

### PDF text

Names and comments in Hindi and other Indian scripts were printed as question marks. The certificate, docket, review report, energy reports and receipts now print Devanagari, Bengali, Gujarati, Tamil, Telugu, Kannada, Malayalam, Gurmukhi, Odia, extended Latin and the rupee sign with correctly joined letters. Fonts are embedded and reduced to the used letters. The original words stay in the file for search and screen readers, as far as the PDF reader supports it. The layout is unchanged and plain. Labels stay in English.

## Business rules that were checked

| Rule | Checked by |
|---|---|
| Expert help on a draft at once, assignment before submission, joint work, owner consent for submission | `draftAndReviewerConsent`, browser "energy drafts", contract scenario `drafting` |
| A transfer ends the previous access at once | `reviewerDirectoryAndAssignmentRevocation`, `expertHandoffResetsGrantAndRevokesFormerAccess`, browser "certification project" and "energy audit" |
| Editing needs an explicit permission, limited sections, 7-day invitations, revocation | `scopedContributionsAndDownloads`, `sectionRestrictionsAndRevocationApplyOnNextPoll`, `expiredAndRotatedInvitations`, browser "team member" |
| Stages, only applicable evidence, several files, replace, download and delete | `stageIsolationMultipleFilesAndReplacement`, browser "certification project" and "draft project" |
| A published guideline reaches only its requirement, a draft reaches nobody | `publishedGuideReachesExistingProjectWithoutChangingScores`, browser "guideline and chat files" |
| Claimed and approved points, correction, partial approval, history, notifications | `correctionAndFinalization`, browser "certification project" |
| Separate discussion, meeting, action and inspection feeds, unread marks, no early completion of a meeting | `separateFeedsAndTaskState`, `separateChannelsReceiptsAndMeetingLocks` |
| Ten activities at a time | `activityPaginatesAndRedacts` |
| Files of a certified project as ZIP, CSV and workbook exports | contract scenarios `certification`, `money`, `workbooks` |
| Test mode stays free, provider mode stays gated | `settingsAndFreeAccess`, `plansAreAnnouncedOnceBeforeTheyEnd` |

## Checks

Run locally on 2026-12-31 with synthetic data, using the commands of the CI workflow.

| Check | Result |
|---|---|
| Java tests with MongoDB, Redis, RabbitMQ and the Python review worker | 182 passed, none skipped |
| Packaged gateway smoke test, calculator parity, architecture audit | Passed |
| Contract comparison with FastAPI | 6,472 requests, 0 open differences |
| Browser, pages of all roles | 9 journeys, 298 steps, 0 open differences |
| Browser, onboarding, access, enquiries | 8 journeys, 94 steps, 0 open differences |
| Browser, certification, guideline and chat files | 3 journeys, 64 steps, 0 open differences |
| Browser, energy audit | 2 journeys, 40 steps, 0 open differences |
| Browser, payment, refund, plans, payouts | 3 journeys, 53 steps, 0 open differences |
| Letters that both backends sent with the same words | 24 |

The browser comparison now also compares the recipient, subject, words and attachments of every letter at every step. The control run plants an extra letter and proves that it is reported. The earlier exception for missing invitation mail is removed.

## Limits

* Only a loopback mailbox was used. Delivery through a real provider, spam rating and bounces need a sandbox account.
* A mail server can accept a letter just before a crash of the service. The letter is then sent once more with the same Message-ID.
* A letter that failed five times stays marked FAILED in `outgoing_mail`. There is no screen for it.
* Right-to-left scripts, Chinese, Japanese, Korean and emoji are still printed as question marks.
* The servers need `libfreetype` and `fontconfig` for PDF text.
* External AI stayed off.

## Decisions that need the owner

1. Should the certificate, docket and review report keep the plain layout, or follow a branded design?
2. May delegated finance administrators refund and cancel transactions?
3. Which sandbox accounts for mail and AI may be used?
