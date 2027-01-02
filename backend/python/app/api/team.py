"""An owner's directory is independent of individual project grants."""
import logging
import os
from datetime import datetime, timedelta, timezone
from html import escape
from typing import Literal
from uuid import uuid4

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, EmailStr, Field
from pymongo.errors import DuplicateKeyError

from database import db
from demo_guard import is_demo_principal, require_same_demo_scope, demo_tags
from email_service import send_email
from portal_auth import current_client, current_client_write
from seed import now_iso
from app.api.collaboration import notify

router = APIRouter(prefix="/api/team")
logger = logging.getLogger(__name__)


def deadline():
    return (datetime.now(timezone.utc) + timedelta(days=7)).isoformat()


def state(m):
    if m["status"] == "pending" and m["expires"] <= now_iso():
        return "expired"
    return m["status"]


class Person(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    email: EmailStr
    designation: str = Field(min_length=1, max_length=100)
    level: Literal["viewer", "contributor", "editor", "manager"]


async def invitation(owner, email, expires, project=None, reminder=False):
    if is_demo_principal(owner):
        return "demo"
    url = os.getenv("FRONTEND_URL", "").rstrip("/")
    if not url.startswith(("https://", "http://localhost")):
        return "unavailable"
    link = url + ("/portal/projects" if project else "/portal/join")
    label = "Project invitation" if project else "Team invitation"
    who = owner.get("name") or "Your project owner"
    target = project or owner.get("organization") or "a ClimateWallah workspace"
    end = datetime.fromisoformat(expires).astimezone(timezone(timedelta(hours=5, minutes=30))).strftime("%d %b %Y, %I:%M %p IST")
    text = f"{who} invited you to {target}. Sign in with {email} by {end}."
    body = f"""<div style="color:#087555;font-weight:600">{label}</div>
    <h1 style="font-size:24px;line-height:1.3">{escape(target)}</h1>
    <p>{escape(who)} invited you to collaborate. Sign in with <b>{escape(email)}</b> to review this invitation.</p>
    <p style="margin:26px 0"><a style="background:#086447;color:white;border-radius:10px;padding:13px 22px;text-decoration:none" href="{escape(link)}">Review invitation &#8594;</a></p>
    <p>Expires {end}</p><p style="color:#536a65">If you were not expecting this invitation, ignore this email. No access is granted until you accept.</p>"""
    try:
        ok = await send_email(email, ("Reminder · " if reminder else "") + label + " · ClimateWallah", text+" "+link, body)
        return "sent" if ok else "unavailable"
    except Exception:
        logger.warning("Invitation delivery failed")
        return "unavailable"


def event(user, action):
    return {"actor":user["name"], "at":now_iso(), "kind":action}


@router.get("")
async def directory(user=Depends(current_client)):
    mine = await db.team_members.find({"owner":user["id"],"status":{"$ne":"removed"}},{"_id":0}).sort("updated",-1).to_list(1000)
    for m in mine:
        m["status"] = state(m)
    incoming = []
    if user.get("email_verified"):
        async for m in db.team_members.find({"email":user["email"].lower(),"status":"pending","expires":{"$gt":now_iso()}},{"_id":0}):
            if m.get("demo_batch_id")==user.get("demo_batch_id") and bool(m.get("is_demo"))==is_demo_principal(user):
                incoming.append({k:m[k] for k in ("id","inviter","designation","expires","level")})
    projects = await db.certification_projects.find({"client_id":user["id"],"status":{"$ne":"deleted"}},
        {"_id":0,"id":1,"name":1,"status":1,"members":1}).to_list(1000)
    return {"members":mine,"incoming":incoming,"projects":projects}


@router.post("")
async def create(data:Person,user=Depends(current_client_write)):
    email=str(data.email).lower()
    if email==user["email"].lower() or not data.name.strip() or not data.designation.strip():
        raise HTTPException(422,"Enter another person's name, designation and email.")
    target=await db.users.find_one({"email":email})
    if target:
        require_same_demo_scope(user,target)
        if target.get("role")!="client" or not target.get("active") or not target.get("email_verified"):
            raise HTTPException(422,"Use an active client account or a new email.")
    elif is_demo_principal(user):
        raise HTTPException(422,"Select a verified member of the same demonstration batch.")
    item={**demo_tags(user),**data.model_dump(),"id":uuid4().hex,"owner":user["id"],
          "email":email,"inviter":user["name"],"updated":now_iso(),"expires":deadline(),
          "status":"pending","history":[event(user,"Invitation sent")]}
    try:
        await db.team_members.insert_one({"_id":user["id"]+"|"+email,**item})
    except DuplicateKeyError:
        raise HTTPException(409,"This person is already in your team or has an invitation.")
    if target:
        await notify(target["id"],None,"Team invitation","/portal/team",item["id"])
    return {"delivery":await invitation(user,email,item["expires"])}


@router.post("/{mid}/{action}")
async def manage(mid:str,action:str,data:Person|None=None,user=Depends(current_client_write)):
    responding=action in ("accept","decline")
    query={"id":mid,"owner":user["id"]} if not responding else {"id":mid,"email":user["email"].lower()}
    m=await db.team_members.find_one(query)
    if not m or state(m)=="removed":
        raise HTTPException(404,"Membership unavailable.")
    status=state(m)
    patch={"updated":now_iso()}
    delivery=None
    action_label=action.capitalize()
    if responding:
        require_same_demo_scope(m,user)
        if not user.get("email_verified") or status!="pending":
            raise HTTPException(409,"Invitation expired or already handled.")
        patch.update(status="active" if action=="accept" else "declined",uid=user["id"])
    elif action=="edit" and data and str(data.email).lower()==m["email"] and data.name.strip() and data.designation.strip():
        patch.update(data.model_dump(exclude={"email"}))
    elif action=="resend" and status in ("pending","expired","declined"):
        patch.update(id=uuid4().hex,status="pending",expires=deadline(),reminders=[])
    elif action=="block" and status=="active":
        patch.update(status="blocked")
    elif action=="unblock" and status=="blocked":
        patch.update(status="active")
    elif action=="remove":
        patch.update(status="removed")
    else:
        raise HTTPException(409,"Action unavailable for this member.")
    result=await db.team_members.update_one({"_id":m["_id"],"id":mid,"updated":m["updated"]},
        {"$set":patch,"$push":{"history":event(user,action_label)}})
    if not result.modified_count:
        raise HTTPException(409,"Team changed. Refresh and retry.")
    uid=m.get("uid")
    if not uid and action in ("resend","block","remove"):
        target=await db.users.find_one({"email":m["email"],"role":"client"},{"id":1})
        uid=target.get("id") if target else None
    if action in ("block","unblock","remove") and uid:
        change={"$pull":{"members":{"id":uid}}} if action=="remove" else {"$set":{"members.$.blocked":action=="block"}}
        change["$push"]={"room_history":event(user,action_label+" · "+m["name"])}
        change.setdefault("$set",{})["updated_at"]=now_iso()
        await db.certification_projects.update_many({"client_id":user["id"],"members.id":uid},change)
        audit_change = {"$inc":{"access_version":1}, "$push":{"access_history":{
            "actor":user["name"],"at":now_iso(),"action":action,"names":[m["name"]]}}}
        if action == "remove":
            audit_change["$pull"] = {"audit_members":{"team_id":mid}}
        await db.energy_audits.update_many({"client_id":user["id"],"audit_members.uid":uid,
                                            "audit_members.team_id":mid},audit_change)
    if action=="remove":
        await db.team_events.insert_one({"owner":m["owner"],"member":mid,"history":m["history"]+[event(user,"Removed")]})
        await db.team_members.delete_one({"id":mid,"status":"removed"})
    if action=="resend":
        delivery=await invitation(user,m["email"],patch["expires"])
    recipient=m["owner"] if responding else uid
    if recipient:
        await notify(recipient,None,"Team · "+action_label+" · "+m["name"],"/portal/team",uuid4().hex)
    return {"delivery":delivery}


async def reminders():
    now=datetime.now(timezone.utc)
    for day in (3,6):
        upper=(now+timedelta(days=7-day)).isoformat()
        lower=(now+timedelta(days=1 if day==3 else 0)).isoformat()
        query={"status":"pending","expires":{"$gt":lower,"$lte":upper},"reminders":{"$ne":day}}
        async for m in db.team_members.find(query).limit(200):
            locked=await db.team_members.update_one({**query,"id":m["id"]},{"$addToSet":{"reminders":day}})
            if locked.modified_count:
                owner=await db.users.find_one({"id":m["owner"],"active":True})
                if owner:
                    await invitation(owner,m["email"],m["expires"],reminder=True)
