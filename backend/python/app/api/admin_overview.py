from typing import Literal
from fastapi import APIRouter, Depends, HTTPException, Response
from pydantic import BaseModel, ConfigDict, Field

from auth import get_current_admin, admin_write
from database import db
from app.services.admin_overview import overview, allowed, PROJECTS, PEOPLE

router = APIRouter(prefix="/api/admin/overview")


@router.get("")
async def summary(response: Response, period: Literal["7", "30", "12m"] = "30", user=Depends(get_current_admin)):
    response.headers["Cache-Control"] = "private, no-store"
    return await overview(db, user, period)


class Selection(BaseModel):
    model_config = ConfigDict(extra="forbid")
    cards: list[str] = Field(min_length=1, max_length=4)


@router.put("/cards")
async def save_cards(selection: Selection, user=Depends(admin_write)):
    permitted = set()
    if allowed(user, "energy") or allowed(user, "certification"):
        permitted.update(PROJECTS)
    if allowed(user, "people"):
        permitted.update(PEOPLE)
    if allowed(user, "billing"):
        permitted.add("revenue")
    cards = selection.cards
    if len(set(cards)) != len(cards) or not set(cards).issubset(permitted):
        raise HTTPException(422, "Select distinct cards available to your account.")
    result = await db.admins.update_one({"id": user["id"]}, {"$set": {"overview_cards": cards}})
    if not result.matched_count:
        raise HTTPException(404, "Administrator unavailable.")
    return {"cards": cards}
