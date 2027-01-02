"""One active professional per project. The project record is the access authority."""
import logging
from uuid import uuid4

from fastapi import HTTPException
from pydantic import BaseModel, Field, StrictBool
from database import db
from demo_guard import demo_tags
from seed import now_iso
from app.services.plans import reserve, release_failed

logger = logging.getLogger(__name__)


class AssignmentIntent(BaseModel):
    previous_id: str | None = None
    assignment_version: int = Field(default=0, ge=0)
    reason: str = Field(default="", max_length=500)
    confirmed: StrictBool = False


def validate_intent(project, key, data):
    current = project.get(key)
    if (data.previous_id != current or
            data.assignment_version != project.get("assignment_version",0)):
        raise HTTPException(409, "The assignment changed. Refresh and select the professional again.")
    if current and (not data.confirmed or not data.reason.strip()):
        raise HTTPException(422, "Enter a reason and confirm the transfer of access.")
    if project["status"] == "draft" and not project.get("draft_authorized"):
        raise HTTPException(409,"Client authorization is required for draft assignments.")
    if project["status"] not in ("draft","submitted","assigned","under_review","changes_requested"):
        raise HTTPException(409,"Locked or completed work cannot be reassigned.")
    return bool(current)


async def transfer(project, professional, data, admin, settings, *, energy=False):
    """Commit identity, permission reset, lifecycle and history in the same write."""
    key = "auditor_id" if energy else "reviewer_id"
    label = "Auditor" if energy else "Reviewer"
    collection = db.energy_audits if energy else db.certification_projects
    previous = project[key]
    pid = project["id"]
    prior = await db.users.find_one({"id":previous},{"name":1}) or {}
    old_name = prior.get("name") or previous
    new_name = professional.get("name") or professional["id"]
    at = now_iso()
    status = project["status"]
    event_id = uuid4().hex
    instructions = (data.instructions or "").strip()
    assignment = {"instructions":instructions,"assigned_at":at}
    if not energy:
        assignment.update(due_date=data.due_date, priority=data.priority)
    event = {
        "id":event_id, "at":at, "action":"reassigned", "by":admin.get("name") or "Admin",
        "admin_id":admin["id"], "status":status, "reason":data.reason.strip(),
        "previous_"+key:previous, key:professional["id"],
        "previous_name":old_name, "new_name":new_name,
        "before":project.get("assignment"), "after":assignment,
        "version":data.assignment_version+1,
    }
    # Only the owner's ongoing expert agreement applies to a replacement.
    # Personal editing and submission authorizations never transfer.
    expert = status=="draft" and bool(project.get("expert_request"))
    patch = {key:professional["id"], "assignment":assignment, "updated_at":at,
             "draft_submit":False, "auditor_edit" if energy else "assisted":expert}
    if energy:
        patch["assigned_at"] = at
    elif status=="draft":
        patch["draft_professional"] = new_name
    increments = {"assignment_version":1}
    pushes = {"assignment_history":event}
    if energy:
        increments["access_version"] = 1
    else:
        pushes["timeline"] = {"event":"Reviewer reassigned", "from":status, "to":status,
                              "actor":event["by"], "at":at, "note":old_name+" → "+new_name}
    guard = {field:project.get(field) for field in
             ("id",key,"status","assignment_version","updated_at","access_version")}
    reservation = await reserve(professional,pid,settings)
    result = await collection.update_one(guard,{"$set":patch,"$inc":increments,"$push":pushes})
    if not result.matched_count:
        await release_failed(reservation, pid, professional, collection)
        raise HTTPException(409,"Project changed during reassignment. Refresh before retrying.")

    # The history on the project remains authoritative even if a secondary write fails.
    try:
        if energy:
            from app.energy.routes import log
            await log(pid,admin,"Auditor reassigned",before={"auditor":old_name},after={"auditor":new_name},
                      previous_auditor_id=previous,auditor_id=professional["id"],auditor_name=new_name)
        else:
            await db.review_assignments.insert_one({**demo_tags(project),"id":event_id,
                "project_id":pid,"reviewer_id":professional["id"],"assigned_by":admin["id"],"assigned_at":at})
    except Exception:
        logger.exception("Secondary assignment log failed for %s",event_id)

    name = project.get("name") or "Project"
    notices = [
        (previous, "Assignment ended", f"{name} · Your project access has ended.", None),
        (professional["id"], "Project reassigned to you", f"{name} · Review the existing work and handover.",
         "/auditor/energy?audit="+pid if energy else "/reviewer/projects/"+pid),
        (project["client_id"], label+" changed", f"{name} · {old_name} → {new_name}",
         "/portal/energy?audit="+pid if energy else "/portal/projects/"+pid),
    ]
    delivered = True
    try:
        await db.notifications.insert_many([
            {**demo_tags(project),"id":uuid4().hex, "key":event_id+"-"+recipient,
             "user_id":recipient,"title":title,"message":body,"read":False,
             "created_at":at,"level":"info",**({"href":href} if href else {})}
            for recipient,title,body,href in notices],ordered=False)
    except Exception:
        delivered = False
        logger.exception("Reassignment notification delivery failed for %s",event_id)
    return {"ok":True,"assigned":True,"reassigned":True,"notifications_sent":delivered,
            "assignment_version":event["version"]}
