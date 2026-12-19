from datetime import datetime, timezone
from fastapi import HTTPException
from database import db
from app.services.pricing_service import billing_settings


def paid(settings):
    # Existing installations keep the prior policy until explicitly changed.
    return settings.get("paid_mode", True) is True


def period():
    return datetime.now(timezone.utc).strftime("%Y-%m")


async def reserve(user, pid, settings):
    if not paid(settings) or user.get("is_demo"):
        return
    limit = settings.get(user["role"]+"_monthly_limit", 0)
    if not limit:
        return
    key = user["id"]+"-"+period()
    await db.plan_usage.update_one({"_id":key},{"$setOnInsert":{"projects":[]}},upsert=True)
    result = await db.plan_usage.update_one({"_id":key,"$or":[{"projects":pid},
        {"$expr":{"$lt":[{"$size":"$projects"},limit]}}]}, {"$addToSet":{"projects":pid}})
    if not result.matched_count:
        raise HTTPException(409,"Monthly assignment limit reached.")


async def policy():
    return await billing_settings()
