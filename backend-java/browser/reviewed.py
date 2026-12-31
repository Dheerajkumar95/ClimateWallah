"""Reviewed differences between the two backends in the browser. Every rule states why Java may differ. All others fail."""
import re

import accepted

# step, kind, detail, reason
RULES = [(re.compile(step), kind, re.compile(detail, re.S), why) for step, kind, detail, why in [
    # --- records that only browser journeys create, because they need delivered mail
    ('.*', 'storage', r'^(pending_\w+|energy_auditor_applications)/.*/(nonce|state) \| only in Java', 'Java marks a code as pending until the mail server accepts it.'),
    ('.*', 'storage', r"^(pending_\w+|energy_auditor_applications)/.*/otp_hash \| value \| '[$]2b[$]12[$].* '[$]2a[$]12[$]", 'A different random code with the same algorithm and cost.'),
    ('auditor code sent', 'storage', r'^energy_auditor_applications/added\[\]/(created_at|last_sent|resend_count) \| only in Java', 'Java limits how often a new code can be sent to an auditor.'),
    ('weak password', 'toasts', r'Password must be at least 8 characters with upper, lower and numeric characters[.]$', 'The same sentence without the technical prefix.'),
    # --- known gap, listed in docs/phase02/section-10.md
    ('team member: (member invited|invitation sent again|member assigned)', 'toasts', r'Java \|\| warning · (Invitation saved[.] Email unavailable|Saved[.] Invitation email unavailable)|FastAPI \|\| success · (Invitation sent|Project access updated)',
     'OPEN GAP: Java does not send invitation mail yet. It says so, and the invitation works in the application.'),
    ('plan extended', 'storage', r'^payment_orders/added.*/capture_time [|] only in Java', 'Java keeps the first capture time, so that a retry cannot extend a plan.'),
    ('energy audit: ', 'text', r'^\S+[+]00:00 · (.*) [|][|] \S+Z · \1$', 'The page shows the stored time as it is. Both forms name the same instant in UTC.'),
    ('payment and refund: .* after ', '(storage|forms)', r'^notifications [|] only written by Java|^button [|] Notifications, 3 unread .* Notifications, [45] unread', 'Java also tells the customer about a refund.'),
    ('certification project: project certified', 'storage', r"review_report_pdf_url [|] value [|] '<?[^/]*/?/?[^/]*(/api/uploads/certificates/)[^|]*[|] '\1", 'Same address without the site origin.'),
    ('certification project: (client sees the certificate|finished project)', '(text|picture|forms)', r'^ [|][|] (Internal assessment [(]PDF[)] / Assessment docket|Certificate / Docket)$|pixels',
     'Legacy defect: the certificate and docket builder fails on the current checklist. Java provides both files.'),
    ('certification project: files read', 'text', r'^ [|][|] Internal assessment [(]PDF[)] / Assessment docket$', 'The links of the two files that only Java has.'),
    ('certification project: files read', '(reads|console)', r'^only Java [|][|] GET /api/uploads/certificates/', 'The two files that only Java has.'),
    ('certification project: review report', 'text', r'', 'OPEN DECISION: the Java report has a plain layout. The journey checks that both contain the same facts.'),
    # --- one FastAPI collection holds website staff and client invitations
    ('content pages: /admin/dashboard', 'text', r'^7 \|\| 6$', 'FastAPI also counts client invitations as website staff.'),
    ('content pages: /admin/team', '(text|forms|picture)', r'Kavya Sharma|New Member|invite-1|edit-<id>|pixels', 'FastAPI also lists client invitations as website staff.'),
]]


def reason(step, kind, detail, ops=()):
    for where, what, pattern, why in RULES:
        if re.fullmatch(what, kind) and where.search(step) and pattern.search(detail):
            return why
    if kind == 'storage':
        # The records are compared as in Section 09, so its reviewed differences hold for the same operations.
        return next(filter(None, (accepted.reason(op, kind, [detail]) for op in ops)), None)
    return None
