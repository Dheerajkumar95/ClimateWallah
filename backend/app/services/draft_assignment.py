"""Draft preparation is independent of the formal review lifecycle."""
from typing import Literal
from uuid import uuid4

from fastapi import HTTPException
from pydantic import BaseModel, Field
from database import db
from demo_guard import demo_tags
from seed import now_iso


class DraftAction(BaseModel):
    action: Literal["authorize", "cancel", "allow_submit", "deny_submit",
                    "in_progress", "awaiting_information"]
    note: str = Field(default="", max_length=500)


def require_assignment(p, key):
    if p.get(key) or not p.get("draft_authorized"):
        raise HTTPException(409, "An unassigned draft with client authorization is required.")


def require_submission(p, user, key, edit):
    if (p.get("status") != "draft" or not p.get("draft_authorized")
            or p.get(key) != user["id"] or not p.get(edit) or not p.get("draft_submit")):
        raise HTTPException(403, "The owner must grant editing and submission permission.")


async def alert(p, recipient, title):
    if recipient:
        await db.notifications.insert_one({
            **demo_tags(p), "id": uuid4().hex, "key": uuid4().hex, "user_id": recipient,
            "title": title, "message": p.get("name") or "Project draft",
            "read": False, "created_at": now_iso(),
        })


async def update_draft(p, user, data, *, energy=False):
    key = "auditor_id" if energy else "reviewer_id"
    edit = "auditor_edit" if energy else "assisted"
    collection = db.energy_audits if energy else db.certification_projects
    if p.get("status") != "draft":
        raise HTTPException(409, "This draft is closed.")
    action = data.action
    note = data.note.strip()
    assigned = p.get(key)
    owner = user["role"] == "client" and user["id"] == p["client_id"]
    if owner and not assigned and action in ("authorize", "cancel"):
        enabled = action == "authorize"
        patch = dict(draft_authorized=enabled, draft_submit=False,
                     draft_stage="Awaiting assignment" if enabled else "")
        recipient = None
        title = "Draft assignment authorized" if enabled else "Draft authorization cancelled"
    elif owner and assigned and action in ("allow_submit", "deny_submit"):
        if action == "allow_submit" and not p.get(edit):
            raise HTTPException(409, "Enable editing in Team & access first.")
        patch = dict(draft_submit=action == "allow_submit")
        recipient = assigned
        title = "Submission allowed" if patch["draft_submit"] else "Submission disabled"
    elif (assigned == user["id"] and user["role"] == ("auditor" if energy else "reviewer")
          and action in ("in_progress", "awaiting_information") and p.get("draft_authorized")):
        if action == "awaiting_information" and not note:
            raise HTTPException(422, "Describe the information needed.")
        title = "Awaiting information" if action == "awaiting_information" else "In progress"
        patch = dict(draft_stage=title, draft_note=note if action == "awaiting_information" else "")
        recipient = p["client_id"]
    else:
        raise HTTPException(403, "You cannot perform this draft action.")
    at = now_iso()
    event = dict(event=title, actor=user.get("name"), actor_id=user["id"], at=at, note=patch.get("draft_note",""))
    guard = {"id":p["id"], "status":"draft", key:assigned, "updated_at":p.get("updated_at"),
             edit:p.get(edit), "client_id":p["client_id"]}
    result = await collection.update_one(guard, {"$set":{**patch,"updated_at":at},
                                         "$push":{"draft_history" if energy else "timeline":event}})
    if not result.matched_count:
        raise HTTPException(409, "The draft changed. Refresh and retry.")
    await alert(p, recipient, title)
    return patch
