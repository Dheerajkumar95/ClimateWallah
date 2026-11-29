# AI Energy Audit 0.7 — validation record

Validated in the isolated development checkout on 29 November 2026.

| Check | Result |
| --- | --- |
| Backend regression suite, including workbook schema and recommendation calculations | 151 passed; 1 optional MongoDB test skipped in this unit run |
| Isolated MongoDB guided-audit workflow | Passed, including final concurrent-edit and professional-attestation regressions |
| Existing energy API smoke test | Passed |
| Existing workspace API smoke test | Passed |
| Nine demonstration-account access API test | Passed |
| Demonstration seed/cleanup suite against isolated MongoDB | 6 passed, including the test skipped in the unit run |
| Frontend energy interaction tests | 22 passed across 4 suites |
| Existing role/session-routing checks | 8 passed |
| Frontend production build with `CI=true` | Passed |
| Generated analysis PDF | Rendered and visually inspected; embedded fonts, monthly table, recommendations and pagination checked |

The MongoDB runs used a dedicated local `cw_ci_energy_workflow` database, with
outbound email disabled. They did not connect to the live VPS database.

## Behaviours exercised

- Persisted drafts; all twelve workbook sections; validation, save/resume and
  conflicting saves that preserve existing data.
- Twelve PDF uploads and confirmations; period locking; original-file access;
  replacement; bill revisions; missing core values and explicit zero values.
- Client/auditor/admin boundaries, CSRF protection and cross-client isolation.
- Full-page portfolio navigation, audit deep links, year filtering, duplicate
  create clicks, load/retry recovery and unsaved same-route navigation.
- Bill edit preservation during refresh and after a failed save; stale edit
  rejection; original-PDF Escape, focus restoration and object-URL cleanup.
- Report generation/download gates, concurrent generation and input changes
  during generation. Unconfigured, malformed and timed-out Gemini responses
  were tested using controlled stubs.
- Assignment, requests, repeated response/resolution histories and timeline.
- Both directions of the form-edit/professional-attestation race. A stale review
  cannot overwrite changed data as completed; substantive evidence changes
  reopen review while preserving historical issued records.
- Legacy generic area is preserved without inventing a conditioned-area basis.
- Tagged report/document cleanup is included in the existing demonstration
  cleanup flow without deleting untagged records.

## Verification limits

No production deployment was performed from this workspace. Authenticated
desktop/mobile browser verification against the deployed application remains
necessary. The interaction tests use React and JSDOM; they are not a claim of
completed browser end-to-end testing.

No live Gemini request or outbound email delivery was performed. A configured
key/model, provider quota and consent are needed to verify the live AI path;
email delivery needs the deployment's configured mail service. External AI
remains disabled for demonstration accounts by design.

Existing dependency deprecation notices remain (FastAPI lifecycle APIs,
python-multipart import naming and Motor's event-loop warning in isolated
unit imports). They did not fail these runs. The production frontend build
passed with CI warning enforcement enabled.
