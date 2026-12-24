"""Draft preparation is independent of the formal review lifecycle."""
import logging
from typing import Literal
from uuid import uuid4

from fastapi import HTTPException
from pydantic import BaseModel, Field
from database import db
from demo_guard import demo_tags
from seed import now_iso
from app.services.pricing_service import require_client_fee


class DraftAction(BaseModel):
    action: Literal["authorize", "cancel", "allow_submit", "deny_submit",
                    "in_progress", "awaiting_information", "request_expert", "reply"]
    assignment_version: int = Field(default=0,ge=0)
    confirmed: bool = False
    note: str = Field(default="", max_length=500)


def expert_active(p):
    return p.get("status") == "draft" and bool(p.get("expert_request"))


def check_handoff(p, key):
    if expert_active(p) and not p.get(key):
        raise HTTPException(409, "Your expert request is awaiting assignment. You can keep editing the draft.")


async def notify_assigners(p, energy):
    module, action = ("energy", "assign_audits") if energy else ("certification", "assign")
    query = {"active":{"$ne":False}, "$or":[{"delegated":{"$ne":True}},
             {"permissions."+module:"manage","blocked_actions":{"$ne":action}}]}
    prefix = "/admin/energy?audit=" if energy else "/admin/certification/projects?project="
    rows = [{"id":uuid4().hex, "user_id":a["id"], "key":"expert-"+p["id"],
             "title":"Expert assistance requested", "message":p.get("name") or "Draft",
             "level":"info", "read":False, "created_at":now_iso(), "href":prefix+p["id"],
             **demo_tags(p)} async for a in db.admins.find(query,{"id":1}) if a.get("id")]
    if rows:
        await db.notifications.insert_many(rows, ordered=False)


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
    expert = expert_active(p)
    if action == "request_expert":
        if not owner:
            raise HTTPException(403, "Only the client owner may request expert assistance.")
        if not data.confirmed:
            raise HTTPException(422, "Confirm collaborative editing before requesting assistance.")
        if assigned or expert or p.get("under_configuration") or (p.get("template_snapshot") or {}).get("under_configuration"):
            raise HTTPException(409, "This draft is already assigned, requested or unavailable.")
        await require_client_fee(p, user, energy=energy, expert=True)
        patch = dict(draft_authorized=True, draft_submit=False, draft_stage="Awaiting assignment",
                     expert_request={"complimentary": (p.get("review_payment") or {}).get("status") != "paid", "by":user["id"],"at":now_iso(),"note":note,
                                     "role":"auditor" if energy else "reviewer"})
        recipient = None
        title = "Expert assistance requested"
    elif owner and expert and assigned and action == "reply":
        if p.get("draft_stage") != "Awaiting information" or not note:
            raise HTTPException(422, "Reply to an open information request.")
        patch = dict(draft_stage="In progress", draft_reply=note)
        recipient = assigned
        title = "Client supplied information"
    elif owner and not assigned and action in ("authorize", "cancel"):
        if expert:
            raise HTTPException(409, "Expert assistance is already requested.")
        enabled = action == "authorize"
        patch = dict(draft_authorized=enabled, draft_submit=False,
                     draft_stage="Awaiting assignment" if enabled else "")
        recipient = None
        title = "Draft assignment authorized" if enabled else "Draft authorization cancelled"
    elif owner and assigned and action in ("allow_submit", "deny_submit"):
        if data.assignment_version != p.get("assignment_version",0):
            raise HTTPException(409,"Professional changed. Refresh before granting submission access.")
        if action == "allow_submit" and not p.get(edit):
            raise HTTPException(409, "Enable editing in Team & access first.")
        if action == "allow_submit":
            await require_client_fee(p, user, energy=energy, expert=False)
        patch = dict(draft_submit=action == "allow_submit")
        recipient = assigned
        title = "Submission allowed" if patch["draft_submit"] else "Submission disabled"
    elif (assigned == user["id"] and user["role"] == ("auditor" if energy else "reviewer")
          and action in ("in_progress", "awaiting_information") and p.get("draft_authorized")):
        if action == "awaiting_information" and not note:
            raise HTTPException(422, "Describe the information needed.")
        title = "Awaiting information" if action == "awaiting_information" else "In progress"
        patch = dict(draft_stage=title, draft_note=note if action == "awaiting_information" else "")
        if expert:
            patch["draft_reply"] = ""
        recipient = p["client_id"]
    else:
        raise HTTPException(403, "You cannot perform this draft action.")
    at = now_iso()
    event = dict(event=title, actor=user.get("name"), actor_id=user["id"], at=at, note=note if action in ("request_expert","reply","awaiting_information") else "")
    guard = {"id":p["id"], "status":"draft", key:assigned, "updated_at":p.get("updated_at"),
             "expert_request":p.get("expert_request"), edit:p.get(edit), "client_id":p["client_id"]}
    result = await collection.update_one(guard, {"$set":{**patch,"updated_at":at},
                                         "$push":{"draft_history" if energy else "timeline":event}})
    if not result.matched_count:
        raise HTTPException(409, "The draft changed. Refresh and retry.")
    try:
        if action == "request_expert":
            await notify_assigners(p,energy)
        else:
            await alert(p, recipient, title)
    except Exception:
        # The durable project queue remains authoritative if notification delivery fails.
        logging.getLogger(__name__).exception("Draft notification failed for %s",p["id"])
    return patch
