# Editing PDFs and photos

A client can edit an uploaded PDF or photo inside ClimateWallah, with tools or by describing the change to the AI. Based on PR #49. Tested on disposable local services with invented files.

## State

| Part | State |
|---|---|
| Editor engine, versions, permissions, history | Done and tested in Java |
| Certification evidence and energy documents | Done, played in a real browser on desktop and phone size |
| AI suggestions | The path from the page to the Python worker and back is tested with a stand-in for the provider |
| AI suggestions with the real Gemini service | **Not done.** No approved test key was provided. The quality of real suggestions is unknown |
| Production | **Not available there.** FastAPI is still the production backend and does not have these operations |

The buttons appear only in a build with `REACT_APP_FILE_EDITING=true`. Without it the pages stay as they were. Switch it on together with the Java services.

## What a person can do

| | PDF | Photo (JPG, PNG, WebP) |
|---|---|---|
| Turn, crop, hide areas, highlight, box, circle, arrow, pen, note | yes | yes |
| Remove or move pages, add pages of another file of the same place | yes | no |
| Brightness, contrast, black and white, smaller size | no | yes |

Every change is shown before it is saved, and the last one can be undone.

## Rules that protect the evidence

* **The original stays.** Saving creates a new version. Every earlier version stays stored and can be opened by everyone who may open the file. Restoring makes the original the current file again. The edited versions then leave the file, and the history still says that it was edited and restored.
* **Everyone sees the edit.** The name ends with "(edited)". The page shows who changed what and when. The project history has an entry, and the handoff file lists the edits. An edited file has to be reviewed again.
* **Nothing can be rewritten.** There is no tool that replaces words, numbers, dates, signatures or parts of a photo, and none that covers something with white. A note always has a yellow box, so it cannot look like the document itself.
* **The AI only suggests.** It chooses from the same tools. The worker drops every other step and says so. A note may only contain words from the request of the person. The person checks the result and saves it.
* **Hidden means removed, in the new version.** The page becomes a picture and the document is built again, so the text under a black area is no longer in the file. The original still contains it, and the reviewer can open the original. The editor says this.

## Who can edit

| Place | Who |
|---|---|
| Certification evidence | Whoever may replace the file: the owner while the project is a draft or has requested changes, members only their own files of the current stage |
| Energy documents | Whoever may edit the document checklist. An auditor only if the client allowed editing. Restoring also needs the right to remove documents |
| Nobody | Electricity bills, chat attachments, credentials, invoices and certificates |

Reviewers and administrators see edits but cannot edit evidence.

## Limits

| Limit | Value |
|---|---|
| Result | 15 MB for certification, 10 MB for energy, as for uploads |
| Steps in one save, versions of one file, pages | 60, 20, 500 |
| File for the AI | 5 MB, only after consent for this file, never for demo projects |
| Signed PDF | Refused, because an edit breaks the signature |
| PDF with a password or without permission to change it | Refused |
| Work at the same time | One edit in each service process. Others wait shortly |
| Measured with 256 MB of memory | A 24 megapixel photo: 1.6 seconds. A scan of 30 pages with an area hidden on every page: 11 seconds |

## Operations (Java only)

`{file}` is `/api/collaboration/{pid}/files/{fid}` or `/api/energy/audits/{id}/documents/{did}`.

| Operation | Purpose |
|---|---|
| `POST {file}/edit/preview` | Shows one page with the given steps. Stores nothing |
| `POST {file}/edit/plan` | Asks the AI worker for steps. Stores nothing |
| `POST {file}/edit` | Stores the result as a new version |
| `POST {file}/edit/restore` | Makes the original the current file again |

The worker operation is `/internal/v1/edit-plan`. An answer of the provider can take a minute, so the web server needs a longer time limit for `/edit/plan`.

## Tests

* `FileEditorTest`, `CertificationHttpTest`, `EnergyHttpTest` in `backend/java`, `EditPlanTest` in `backend/python/tests`, `editing.test.ts` in the frontend.
* `backend/java/browser/editing.py` plays the editor in Chromium: suggestion, tools, saving, history, original, restore, phone size, and the view of the reviewer. It runs in GitHub Actions.
