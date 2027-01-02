"""Admin INR reports by order creation date (IST), with lifetime professional balances."""
import csv
import io
import re
from datetime import date, datetime, time, timedelta, timezone
from typing import Literal

from fastapi import HTTPException, Query
from database import db

IST = timezone(timedelta(hours=5, minutes=30))
PAGE_SIZE = 10
ROLES = {"reviewer_monthly_plan": "reviewer", "auditor_monthly_plan": "auditor",
         "client_review_fee": "client"}


def filters(start: date | None = None, end: date | None = None,
            role: Literal["client", "auditor", "reviewer"] | None = None,
            service: Literal["certification", "energy", "reviewer", "auditor", "other"] | None = None,
            state: Literal["successful", "pending", "failed", "refunded", "attention"] | None = None,
            q: str = Query("", max_length=100)):
    if (start and end and start > end) or end == date.max or start == date.min:
        raise HTTPException(422, "Check the report date range.")
    return dict(start=start, end=end, role=role, service=service, state=state, q=q.strip())


def midnight(day):
    return datetime.combine(day, time.min, IST).astimezone(timezone.utc).isoformat()


def permission(user, export=False):
    if user.get("delegated"):
        access = (user.get("permissions") or {}).get("billing")
        if access not in ("manage", "view") or (export and access != "manage"):
            raise HTTPException(403, "Billing access required.")
        return access == "manage"
    return True


async def processed_refund(entity):
    """Record a signed processed event once. Preserve the original receipt and access."""
    rid, payment, amount = (entity.get(k) for k in ("id", "payment_id", "amount"))
    if (not isinstance(rid, str) or not rid or not isinstance(payment, str) or not payment
            or type(amount) is not int or amount <= 0 or entity.get("currency") != "INR"
            or entity.get("status") != "processed"):
        raise HTTPException(400, "Invalid processed refund.")
    key = {"transaction_id": payment, "provider": "razorpay", "status": "paid", "currency": "INR"}
    result = await db.payment_orders.update_one({
        **key, "refunds.id": {"$ne": rid},
        "$expr": {"$lte": [{"$add": [{"$ifNull": ["$refunded_paise", 0]}, amount]}, "$amount_paise"]}},
        {"$inc": {"refunded_paise": amount}, "$push": {"refunds": {"id": rid, "amount_paise": amount}}})
    if not result.matched_count and not await db.payment_orders.find_one(
            {**key, "refunds": {"$elemMatch": {"id": rid, "amount_paise": amount}}}, {"id": 1}):
        raise HTTPException(409, "Refund does not match a settled order.")


def pipeline(f):
    match = {"is_demo": {"$ne": True}, "payment_mode": {"$ne": "test"}, "currency": {"$in": ["INR", None]}}
    dates = {}
    if f["start"]:
        dates["$gte"] = midnight(f["start"])
    if f["end"]:
        dates["$lt"] = midnight(f["end"] + timedelta(days=1))
    if dates:
        match["created_at"] = dates
    if f["role"]:
        match["kind"] = next(k for k, v in ROLES.items() if v == f["role"])
    if f["state"] == "refunded":
        match["refunded_paise"] = {"$gt": 0}
    stages = [{"$match": match}, {"$sort": {"created_at": -1, "id": -1}},
              {"$project": {
                  "_id": 0, "id": 1, "owner_id": 1, "created_at": 1, "amount_paise": 1, "status": 1,
                  "invoice_number": 1, "provider": 1, "project_id": 1, "provider_order_id": 1,
                  "reference": {"$ifNull": ["$transaction_id", "$provider_order_id", "$id"]},
                  "refunded_paise": {"$ifNull": ["$refunded_paise", 0]},
                  "role": {"$switch": {"branches": [{"case": {"$eq": ["$kind", k]}, "then": v}
                                                   for k, v in ROLES.items()], "default": "other"}},
                  "service": {"$switch": {"branches": [
                      {"case": {"$eq": ["$kind", "client_review_fee"]},
                       "then": {"$cond": [{"$eq": ["$quote.product", "energy"]}, "energy", "certification"]}},
                      *[{"case": {"$eq": ["$kind", k]}, "then": v} for k, v in ROLES.items() if v != "client"]],
                      "default": "other"}},
                  "plan": "$quote.service",
                  "state": {"$switch": {"branches": [
                      {"case": {"$eq": ["$status", "paid"]}, "then": "successful"},
                      {"case": {"$in": ["$status", ["failed", "cancelled", "expired"]]}, "then": "failed"},
                      {"case": {"$eq": ["$status", "apply_failed"]}, "then": "attention"}], "default": "pending"}},
              }}]
    if f["service"]:
        stages.append({"$match": {"service": f["service"]}})
    if f["state"] and f["state"] != "refunded":
        stages.append({"$match": {"state": f["state"]}})
    if f["q"]:
        pattern = re.compile(re.escape(f["q"]), re.I)
        stages.extend(owner_fields())
        stages.append({"$match": {"$or": [{k: pattern} for k in (
            "id", "owner_id", "project_id", "reference", "invoice_number", "provider_order_id", "name", "public_id")]}})
    return stages


def owner_fields():
    return [{"$lookup": {"from": "users", "localField": "owner_id", "foreignField": "id",
                         "pipeline": [{"$project": {"_id": 0, "name": 1, "public_id": 1}}], "as": "owner"}},
            {"$set": {"name": {"$first": "$owner.name"}, "public_id": {"$first": "$owner.public_id"}}},
            {"$unset": "owner"}]


async def report(f, page):
    stages = pipeline(f)
    rows = [{"$skip": (page - 1) * PAGE_SIZE}, {"$limit": PAGE_SIZE}]
    if not f["q"]:
        rows.extend(owner_fields())
    stages.append({"$facet": {"rows": rows, "groups": [{"$group": {
        "_id": {"service": "$service", "state": "$state"}, "count": {"$sum": 1},
        "gross": {"$sum": {"$cond": [{"$eq": ["$state", "successful"]}, "$amount_paise", 0]}},
        "refund": {"$sum": "$refunded_paise"},
    }}]}})
    result = (await db.payment_orders.aggregate(stages, allowDiskUse=True).to_list(1))[0]
    result["total"] = sum(g["count"] for g in result["groups"])
    result["page_size"] = PAGE_SIZE
    return result


async def balances():
    return await db.reviewer_earnings.aggregate([
        {"$match": {"payment_mode": {"$ne": "test"}, "is_demo": {"$ne": True}}},
        {"$group": {"_id": {"kind": "$kind", "status": "$status"},
                    "amount": {"$sum": {"$ifNull": ["$gross_paise", "$base_paise"]}}}}
    ]).to_list(100)


def safe(value):
    value = str(value or "")
    return "'" + value if value.lstrip().startswith(("=", "+", "-", "@")) or value.startswith(("\t", "\r", "\n")) else value


async def export_rows(f):
    stages = pipeline(f)
    if not f["q"]:
        stages.extend(owner_fields())
    buffer = io.StringIO()
    writer = csv.writer(buffer)
    writer.writerow(["Created (UTC)", "Order ID", "Reference", "Invoice", "Customer", "Account", "Role",
                     "Service", "Plan", "Provider", "Status", "Order INR", "Collected INR", "Refunded INR", "Net INR"])
    yield "\ufeff" + buffer.getvalue()
    async for row in db.payment_orders.aggregate(stages, allowDiskUse=True, batchSize=250):
        buffer.seek(0)
        buffer.truncate()
        gross = row["amount_paise"] if row["state"] == "successful" else 0
        refund = row["refunded_paise"]
        writer.writerow([safe(row.get(k)) for k in ("created_at", "id", "reference", "invoice_number", "name",
                         "public_id", "role", "service", "plan", "provider", "status")] +
                        [f"{v/100:.2f}" for v in (row["amount_paise"], gross, refund, gross-refund)])
        yield buffer.getvalue()
