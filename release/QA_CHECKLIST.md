# Staging acceptance gate (not completed)

Use anonymized test bills, seeded test accounts, a dedicated database, and a test-only AI key. No production writes.

1. Install exact locked frontend dependencies and backend requirements. Run Python compile, `pytest -q` in backend (requires configured test backend and pytest-xdist), `npm run build` and browser tests.
2. Verify all existing public pages, registration, login/reset, certification project creation, evidence upload, score, reviewer assignment, invoices and existing payments regressions with test credentials.
3. Create two unrelated clients; verify cross-client audit and original PDF URLs deny access. Verify pending/suspended auditor cannot read assigned data; approved auditor only sees assigned audit. Verify CSRF rejection for every modifying route and role denial for reviewer/client/admin restricted actions.
4. Create rolling Apr–Mar audit, import workbook with actual populated fields, check blank/sample values, edit a cell, verify persistence and no silent overwrite. Check malformed/oversized workbook and PDF rejection. Confirm duplicate month and duplicate file hash return 409. Test backup and restore of GridFS.
5. Upload one anonymized bill per city/provider, compare field-by-field with original including bill and consumption dates, units, gross/net energy, PF and wheeling. Specifically inspect scanned bills, multi-document PDF and reimbursement invoices. Validate both AI enabled/disabled paths and consent. Do not approve incomplete or inaccurate results.
6. Confirm all 12 months for one account. Check missing months, extra months, unknown values and mixed units. Verify tariff versions for exact provider/category/month/unit and overlapping matches fail closed. Validate demand and monthly totals independently.
7. Test auditor pending account creation, credential verification, approval email, password recovery, assignment, requests for extra bills, messages and visits. Confirm notifications and email failure handling; test timezone and simultaneous slot selection. Do not enable public onboarding until its safeguards are built.
8. Download preliminary and professional review PDF; verify dates, page breaks, Unicode, billing totals, scope and disclaimers. Ensure no official BEE or statutory claims. Verify immutable snapshots against subsequent edits.
9. Browser tests at desktop/tablet/mobile, keyboard navigation and screen-reader labels. Complete full shared UI redesign and accessibility audit; confirm that all navigation paths resolve.
10. Test capacity, limits, uploaded document scanning, AI cost caps, rate limiting, concurrent edits, pagination, backups, security headers and production observability. Add remaining scope and independent security review before launch.
