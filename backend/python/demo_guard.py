"""Small, explicit boundary between presentation accounts and external services.

The nine addresses were supplied for a sales demonstration; they are not owned
mailboxes and must never receive OTPs, notifications or account messages. Demo
identities retain their flags when their profile is edited.
"""
from email.utils import parseaddr

DEMO_BATCH_ID = "climatewallah-showcase-v04"
DEMO_EMAILS = frozenset(
    f"{role}{index}@gmail.com"
    for role in ("client", "auditor", "reviewer")
    for index in range(1, 4)
)


def is_demo_email(value: str | None) -> bool:
    return parseaddr(value or "")[1].strip().casefold() in DEMO_EMAILS


def is_demo_principal(principal: dict | None) -> bool:
    principal = principal or {}
    return bool(principal.get("is_demo") or is_demo_email(principal.get("email")))


def demo_tags(source: dict | None) -> dict:
    """Carry the owning account/audit's cleanup scope into a new child record."""
    if not is_demo_principal(source):
        return {}
    return {"is_demo": True, "demo_batch_id": source.get("demo_batch_id") or DEMO_BATCH_ID}


def block_demo_external(principal: dict | None, action: str = "This external service") -> None:
    if is_demo_principal(principal):
        from fastapi import HTTPException
        raise HTTPException(
            status_code=403,
            detail=f"{action} is disabled for this demonstration account. Use your live account to continue.",
        )


def demo_review_waiver(user: dict, project: dict) -> bool:
    """Only an owned, explicitly seeded showcase may bypass the review fee."""
    payment = project.get("review_payment") or {}
    return bool(
        user.get("is_demo") is True and project.get("is_demo") is True
        and user.get("demo_batch_id") == project.get("demo_batch_id") == DEMO_BATCH_ID
        and user.get("role") == "client" and project.get("client_id") == user.get("id")
        and payment.get("status") == "demo_waived"
        and payment.get("provider") == "demonstration" and payment.get("amount_paise") == 0
    )


def require_same_demo_scope(record: dict, assignee: dict) -> None:
    """Do not grant publicly known demonstration credentials access to live work."""
    demo_record, demo_assignee = is_demo_principal(record), is_demo_principal(assignee)
    if demo_record != demo_assignee or (demo_record and (
        record.get("is_demo") is not True or assignee.get("is_demo") is not True
        or not record.get("demo_batch_id")
        or record.get("demo_batch_id") != assignee.get("demo_batch_id")
    )):
        from fastapi import HTTPException
        raise HTTPException(409, "Assign demonstration work only to accounts in the same demonstration batch.")


async def suppress_demo_email(address: str) -> bool:
    """Fail closed for demo recipients; real mail still uses the existing SMTP path."""
    if is_demo_email(address):
        return True
    from database import db
    normalized = parseaddr(address or "")[1].strip().casefold()
    user = await db.users.find_one(
        {"email": normalized}, {"_id": 0, "is_demo": 1, "outbound_email_disabled": 1}
    )
    return bool(user and (user.get("is_demo") or user.get("outbound_email_disabled")))
