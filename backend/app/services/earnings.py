"""Professional compensation. Only a completed assignment can create a claim."""
from datetime import datetime, timezone
from decimal import Decimal, ROUND_HALF_UP
from uuid import uuid4

from fastapi import HTTPException
from database import db
from demo_guard import is_demo_principal


def stamp():
    return datetime.now(timezone.utc).isoformat()


def amounts(base, rate):
    tax = int((Decimal(base) * Decimal(str(rate)) / 100).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    return {"base_paise": base, "gst_rate": rate, "gst_paise": tax, "gross_paise": base + tax}


async def accrue(project, settings, *, energy=False):
    role = "auditor" if energy else "reviewer"
    owner = project.get(role + "_id")
    base = settings.get(role + "_project_earning_paise", 0 if energy else 29900)
    if (settings.get("paid_mode") is not True or not owner or not base or base < 0
            or project.get("complimentary_submission") or is_demo_principal(project)):
        return
    person = await db.users.find_one({"id": owner, "role": role})
    if not person or is_demo_principal(person):
        return
    rate = settings.get("gst_rate", 18) if (person.get("payout_profile") or {}).get("gst_registered") else 0
    key = {"project_id": project["id"], "kind": "energy_audit" if energy else "project_review"}
    await db.reviewer_earnings.update_one(key, {"$setOnInsert": {
        "_id": ("energy-" if energy else "cert-") + project["id"],
        "id": str(uuid4()), "professional_role": role, "reviewer_id": owner,
        "assignment_version": project.get("assignment_version", 0), "project_name": project.get("name"),
        "status": "pending", "currency": "INR", "payment_mode": "live", "created_at": stamp(),
        **amounts(base, rate),
    }}, upsert=True)


async def validate_final(rows, person):
    energy = person["role"] == "auditor"
    source = db.energy_audits if energy else db.certification_projects
    ids = [r["project_id"] for r in rows]
    query = {"id": {"$in": ids}, person["role"] + "_id": person["id"],
             "status": "completed" if energy else {"$in": ["certified", "rejected"]},
             "complimentary_submission": {"$ne": True}}
    fields = {"id": 1, "assignment_version": 1, "forwarded_by": 1, "latest_review_id": 1,
              "is_demo": 1, "demo_batch_id": 1}
    projects = {p["id"]: p async for p in source.find(query, fields)}
    if energy:
        issued = {(r["audit_id"], r["id"]) async for r in db.energy_reviews.find(
            {"audit_id": {"$in": ids}, "status": "issued", "auditor_id": person["id"]},
            {"audit_id": 1, "id": 1})}
    for row in rows:
        p = projects.get(row["project_id"])
        if (not p or is_demo_principal(p) or is_demo_principal(person)
                or row["reviewer_id"] != person["id"] or row.get("payment_mode", "live") != "live"
                or row.get("kind") != ("energy_audit" if energy else "project_review")
                or ("assignment_version" in row and row["assignment_version"] != p.get("assignment_version", 0))
                or (energy and (p["id"], p.get("latest_review_id")) not in issued)
                or (not energy and p.get("forwarded_by", person["id"]) != person["id"])):
            raise HTTPException(409, "Earning does not match the final professional assignment.")


async def release(batch):
    await db.reviewer_earnings.update_many({"payout_id": batch, "status": {"$in": ["processing", "paid"]}},
        {"$set": {"status": "approved"}, "$unset": {"payout_id": "", "payout_reserved_at": "", "paid_at": "", "utr": ""}})


async def settle(payout, entity):
    """Apply signed events and direct provider replies through the same transition."""
    status = entity.get("status")
    failed = {"failed", "rejected", "cancelled", "reversed"}
    if (not entity.get("id") or entity.get("amount") != payout["amount_paise"]
            or entity.get("currency") != "INR" or entity.get("reference_id") != payout["id"]):
        raise HTTPException(409, "Payout reference or amount mismatch.")
    if status not in failed | {"processed", "queued", "pending", "processing", "scheduled"}:
        raise HTTPException(409, "Unrecognized transfer state.")
    guard = {"id": payout["id"], "provider": "razorpayx", "razorpay_payout_id": {"$in": [None, entity["id"]]},
             "status": {"$nin": list(failed) + ([] if status == "reversed" else ["processed"])}}
    changes = {"status": status, "razorpay_payout_id": entity["id"], "updated_at": stamp()}
    if status == "processed":
        changes.update(paid_at=stamp(), utr=entity.get("utr"))
    result = await db.payouts.update_one(guard, {"$set": changes})
    current = await db.payouts.find_one({"id": payout["id"], "razorpay_payout_id": entity["id"]})
    if current and current["status"] == "processed":
        await mark_earnings_paid(current)
    elif current and current["status"] in failed:
        await release(current["id"])
    return bool(result.matched_count)


async def mark_earnings_paid(payout):
    await db.reviewer_earnings.update_many({"payout_id": payout["id"], "status": "processing"},
        {"$set": {"status": "paid", "paid_at": payout.get("paid_at") or payout["updated_at"], "utr": payout.get("utr")}})
