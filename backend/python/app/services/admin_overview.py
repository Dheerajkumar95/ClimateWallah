"""Permission-scoped admin metrics. Store amounts as integer paise, group in IST."""
import asyncio
from datetime import datetime, timedelta, timezone
from app.services.finance import IST, midnight

PROJECTS = ("total", "active", "pending", "completed")
PEOPLE = ("client", "reviewer", "auditor")


def allowed(user, module):
    return not user.get("delegated") or (user.get("permissions") or {}).get(module) in ("view", "manage")


def month(day, delta):
    year, index = divmod(day.year * 12 + day.month - 1 + delta, 12)
    return day.replace(year=year, month=index + 1, day=1)


def periods(today, span):
    if span == "12m":
        return [month(today, offset) for offset in range(-23, 1)]
    return [today - timedelta(days=i) for i in reversed(range(2 * int(span)))]


async def grouped(collection, match, stamp, monthly, key, value=1):
    timestamp = {"$convert": {"input": "$" + stamp, "to": "date", "onError": None, "onNull": None}}
    bucket = {"$dateToString": {"date": timestamp, "timezone": "Asia/Kolkata",
                                "format": "%Y-%m-01" if monthly else "%Y-%m-%d"}}
    return await collection.aggregate([
        {"$match": match},
        {"$group": {"_id": {"day": bucket, "key": key}, "amount": {"$sum": value}}},
    ]).to_list(None)


async def project_data(collection, scope, module, monthly):
    pending = ["submitted", "forwarded"] if module == "certification" else ["submitted"]
    completed = ["completed", "closed", "reviewed", "certified", "rejected"]
    key = {"$switch": {"branches": [
        {"case": {"$in": ["$status", pending]}, "then": "pending"},
        {"case": {"$in": ["$status", completed]}, "then": "completed"},
    ], "default": "active"}}
    fields = {"_id": 0, "id": 1, "name": 1, "status": 1, "updated_at": 1, "created_at": 1}
    base = {"is_demo": {"$ne": True}, "status": {"$ne": "deleted"}}
    groups, queue, recent = await asyncio.gather(
        grouped(collection, {**base, "created_at": scope}, "created_at", monthly, key),
        collection.find({**base, "status": {"$in": pending}}, fields).sort("updated_at", -1).limit(8).to_list(8),
        collection.find(base, fields).sort("updated_at", -1).limit(8).to_list(8))
    for item in queue + recent:
        item["module"] = module
    return groups, queue, recent


async def overview(db, user, span, now=None):
    now = now or datetime.now(timezone.utc)
    today = now.astimezone(IST).date()
    days = periods(today, span)
    scope = {"$gte": midnight(days[0]), "$lt": midnight(today + timedelta(days=1))}
    monthly = span == "12m"
    keys, tasks = [], []
    for module, collection in (("certification", db.certification_projects), ("energy", db.energy_audits)):
        if allowed(user, module):
            tasks.append(project_data(collection, scope, module, monthly))
    if tasks:
        keys.extend(PROJECTS)
    if allowed(user, "billing"):
        keys.append("revenue")
        tasks.append(grouped(db.payment_orders, {"status": "paid", "paid_at": scope,
            "currency": "INR", "payment_mode": {"$ne": "test"}, "is_demo": {"$ne": True}},
            "paid_at", monthly, "revenue", {"$subtract": ["$amount_paise", {"$ifNull": ["$refunded_paise", 0]}]}))
    if allowed(user, "people"):
        keys.extend(PEOPLE)
        tasks.append(grouped(db.users, {"created_at": scope, "role": {"$in": list(PEOPLE)},
                                        "is_demo": {"$ne": True}}, "created_at", monthly, "$role"))
    series = {key: [0] * len(days) for key in keys}
    offsets = {day.isoformat(): i for i, day in enumerate(days)}
    queue, recent = [], []
    for rows in await asyncio.gather(*tasks):
        if isinstance(rows, tuple):
            groups, pending, updates = rows
            queue.extend(pending)
            recent.extend(updates)
        else:
            groups = rows
        for row in groups:
            idx = offsets.get(row["_id"]["day"])
            key = row["_id"]["key"]
            if idx is not None:
                series[key][idx] += row["amount"]
                if key in PROJECTS:
                    series["total"][idx] += row["amount"]

    def latest(items):
        return sorted(items, key=lambda r: str(r.get("updated_at") or r.get("created_at") or ""), reverse=True)[:8]

    stored = user.get("overview_cards") or []
    return {"series": series, "days": list(offsets), "updated": now.isoformat(),
            "cards": [k for k in stored if k in keys] or keys[:4],
            "queue": latest(queue), "recent": latest(recent)}
