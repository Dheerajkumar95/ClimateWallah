from datetime import datetime, timezone
from fastapi import HTTPException
from database import db
from app.services.pricing_service import billing_settings, plan_terms


def paid(settings):
    # Existing installations keep the prior policy until explicitly changed.
    return settings.get("paid_mode", True) is True


def requires_plan(user, settings):
    role = user["role"]
    return bool(paid(settings) and not user.get("is_demo")
                and (role == "auditor" or user.get("requires_subscription", False))
                and plan_terms(settings, role)["subtotal_paise"] > 0)


def period():
    return datetime.now(timezone.utc).strftime("%Y-%m")


async def reserve(user, pid, settings):
    if not paid(settings) or user.get("is_demo"):
        return
    limit = settings.get(user["role"]+"_monthly_limit", 0)
    key = user["id"]+"-"+period()
    await db.plan_usage.update_one({"_id":key},{"$setOnInsert":{"projects":[]}},upsert=True)
    query = {"_id": key}
    if limit:
        query["$or"] = [{"projects": pid}, {"$expr": {"$lt": [{"$size": "$projects"}, limit]}}]
    result = await db.plan_usage.update_one(query, {"$addToSet": {"projects": pid}})
    if not result.matched_count:
        raise HTTPException(409,"Monthly assignment limit reached.")


    return key if result.modified_count else None


async def release_failed(key, pid, user, collection):
    """A lost optimistic assignment must not consume the monthly allowance."""
    if key and not await collection.find_one({"id": pid, user["role"]+"_id": user["id"]}, {"_id": 1}):
        await db.plan_usage.update_one({"_id": key}, {"$pull": {"projects": pid}})


async def policy():
    return await billing_settings()
