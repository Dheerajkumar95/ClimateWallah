"""Project room with individual identities, scoped grants and acknowledged messages."""
from uuid import uuid4
from typing import Literal
from fastapi import APIRouter, Depends, HTTPException, File, Form, UploadFile, Response
from pydantic import BaseModel, Field, EmailStr
from portal_auth import require_role, require_role_write, current_client_write, current_client
from database import db
from seed import now_iso
from app.services import storage
from app.services.gnb_v4 import validate_claim
from rating_template import project_view_template
from demo_guard import require_same_demo_scope

router = APIRouter(prefix="/api/collaboration")
read = require_role("client", "reviewer", "admin")
write = require_role_write("client", "reviewer", "admin")
LOCKED = {"forwarded", "certified", "rejected"}


def access(project, user):
    if not project or project.get("status") == "deleted":
        return None
    if user["role"] == "admin":
        return "admin"
    if user["role"] == "reviewer":
        return "reviewer" if user["id"] == project.get("reviewer_id") else None
    if user["role"] == "client":
        if user["id"] == project["client_id"]:
            return "owner"
        return next((m["level"] for m in project.get("members", []) if m["id"] == user["id"] and m["accepted"]), None)


async def room(pid, user):
    p = await db.certification_projects.find_one({"id":pid}, {"_id":0})
    role = access(p, user)
    if not role:
        raise HTTPException(404, "Project unavailable.")
    return p, role


def edit_allowed(p, role):
    if role == "reviewer":
        return p.get("assisted") and p["status"] in ("assigned","under_review")
    return role in ("owner","editor") and p["status"] in ("draft","changes_requested")


def history(user, kind, **values):
    return {"actor_id":user["id"], "actor":user.get("name"), "at":now_iso(), "kind":kind, **values}


async def modify(p, user, fields, event):
    change = {"$set":{**fields, "updated_at":now_iso()}, "$push":{"room_history":event}}
    if "criterion" in event:
        change["$push"]["score_history"] = event
    result = await db.certification_projects.update_one({"id":p["id"],"status":p["status"],
        "updated_at":p.get("updated_at"),"reviewer_id":p.get("reviewer_id"),"members":p.get("members")}, change)
    if not result.matched_count:
        raise HTTPException(409, "Project changed. Reopen the workspace before editing.")


async def notify(uid, pid, title, href, key):
    await db.notifications.update_one({"user_id":uid,"key":key},{"$setOnInsert":{
        "id":uuid4().hex,"user_id":uid,"key":key,"title":title,"href":href,"read":False,
        "message":"Open the project workspace for details.","created_at":now_iso(),"level":"info"}},upsert=True)


class Invite(BaseModel):
    email: EmailStr
    level: Literal["viewer","editor"]


@router.get("/shared")
async def shared(user=Depends(current_client)):
    rows = await db.certification_projects.find({"members.id":user["id"],"status":{"$ne":"deleted"}},
        {"_id":0,"id":1,"name":1,"members":1}).to_list(500)
    return [{"id":p["id"],"name":p["name"],"accepted":m["accepted"],"level":m["level"]}
            for p in rows for m in p["members"] if m["id"] == user["id"]]


@router.post("/{pid}/invite")
async def invite(pid:str, data:Invite, user=Depends(current_client_write)):
    p, role = await room(pid,user)
    if role != "owner" or p["status"] in LOCKED:
        raise HTTPException(403,"Owner access to an open project required.")
    other = await db.users.find_one({"email":str(data.email).lower(),"role":"client","active":True,"email_verified":True})
    if not other or other["id"] == user["id"]:
        raise HTTPException(422,"Enter another verified client account email.")
    require_same_demo_scope(p,other)
    members = [m for m in p.get("members",[]) if m["id"] != other["id"]]
    member = {"id":other["id"],"name":other["name"],"level":data.level,"accepted":False}
    await modify(p,user,{"members":members+[member]},history(user,"Invitation",member=member))
    await notify(other["id"],pid,"Project invitation","/portal/projects",uuid4().hex)
    return {"invited":True}


@router.post("/{pid}/accept")
async def accept(pid:str,user=Depends(current_client_write)):
    p = await db.certification_projects.find_one({"id":pid,"members":{"$elemMatch":{"id":user["id"],"accepted":False}}})
    if not p or p["status"] in LOCKED | {"deleted"}:
        raise HTTPException(409,"Invitation unavailable.")
    members = [{**m,"accepted":True} if m["id"]==user["id"] else m for m in p["members"]]
    await modify(p,user,{"members":members},history(user,"Invitation accepted"))
    return {"accepted":True}


@router.delete("/{pid}/members/{uid}")
async def revoke(pid:str,uid:str,user=Depends(current_client_write)):
    p,role = await room(pid,user)
    if role != "owner":
        raise HTTPException(403,"Owner only.")
    await modify(p,user,{"members":[m for m in p.get("members",[]) if m["id"]!=uid]},history(user,"Revoked",member_id=uid))
    return {"removed":True}


@router.put("/{pid}/assistance")
async def assistance(pid:str, enabled:bool, user=Depends(current_client_write)):
    p,role = await room(pid,user)
    if role != "owner" or p["status"] in LOCKED:
        raise HTTPException(403,"Cannot change assistance.")
    await modify(p,user,{"assisted":enabled},history(user,"Reviewer assistance",enabled=enabled))
    return {"assisted":enabled}


class Contribution(BaseModel):
    key:str
    response:dict


@router.put("/{pid}/contribute")
async def contribute(pid:str,data:Contribution,user=Depends(write)):
    p,role=await room(pid,user)
    if not edit_allowed(p,role):
        raise HTTPException(403,"Editing unavailable.")
    row = next((r for c in project_view_template(p)["categories"] if c["order"] <= p.get("current_category_index",0)
                for r in c["criteria"] if r["id"]==data.key),None)
    if not row:
        raise HTTPException(422,"Criterion unavailable.")
    try:
        result=validate_claim(row,data.response)
    except ValueError as exc:
        raise HTTPException(422,str(exc)) from exc
    responses=p.get("responses") or {}
    await modify(p,user,{"responses":{**responses,data.key:result}},history(user,"Contribution",
        criterion=data.key,before=responses.get(data.key),after=result))
    return {"saved":True}


@router.get("/{pid}")
async def details(pid:str,user=Depends(read)):
    p,role=await room(pid,user)
    sections=project_view_template(p).get("categories",[])
    return {"name":p["name"],"role":role,"me":user["id"],"locked":p["status"] in LOCKED,
        "editable":bool(edit_allowed(p,role)), "members":p.get("members",[]) if role=="owner" else [],
        "assisted":p.get("assisted",False),"history":p.get("room_history",[])[-100:],
        "responses":p.get("responses",{}),"evidence":p.get("evidence",{}),
        "sections":[c for c in sections if c["order"]<=p.get("current_category_index",0)]}


@router.post("/{pid}/messages")
async def send(pid:str,body:str=Form(""),kind:Literal["Message","Meeting","Action","Inspection"]=Form("Message"),
               due:str=Form(""),file:UploadFile|None=File(None),user=Depends(write)):
    p,role=await room(pid,user)
    if role=="viewer" or p["status"] in LOCKED:
        raise HTTPException(403,"Discussion is read-only.")
    if (not body.strip() and not file) or len(body)>4000 or len(due)>40:
        raise HTTPException(422,"Provide a message or attachment.")
    mid=uuid4().hex
    message={"id":mid,"project":pid,"body":body.strip(),"kind":kind,"due":due,"role":role,
             "sender":user["id"],"name":user.get("name"),"created_at":now_iso(),"delivered":[],"seen":[]}
    if file:
        suffix=(file.filename or "").lower().split(".")[-1]
        if suffix not in {"pdf","jpg","png","jpeg","webp","docx","xlsx","csv"}:
            raise HTTPException(422,"Choose an image, PDF, DOCX, CSV or XLSX.")
        content=await file.read(10485761)
        if not content or len(content)>10485760:
            raise HTTPException(422,"Maximum attachment size is 10 MB.")
        key=f"room/{pid}/{mid}.{suffix}"
        await storage.save_bytes(key,content,storage.safe_content_type(key,file.content_type),file.filename,{"project_id":pid})
        message.update(filename=file.filename,key=key)
    await db.room_messages.insert_one(message)
    targets={p["client_id"]:f"/portal/projects/{pid}"}
    if p.get("reviewer_id"):
        targets[p["reviewer_id"]]=f"/reviewer/projects/{pid}"
    for member in p.get("members",[]):
        if member["accepted"]:
            targets[member["id"]]=f"/portal/shared/{pid}"
    for uid,href in targets.items():
        if uid!=user["id"]:
            await notify(uid,pid,f"{kind} · {p['name']}",href,mid)
    return {"id":mid}


@router.get("/{pid}/messages")
async def messages(pid:str, before:str="", user=Depends(read)):
    await room(pid,user)
    query={"project":pid}
    if before:
        query["created_at"]={"$lt":before}
    rows=await db.room_messages.find(query,{"_id":0,"key":0}).sort("created_at",-1).to_list(100)
    return list(reversed(rows))


class Receipt(BaseModel):
    ids:list[str]=Field(max_length=100)
    seen:bool


@router.put("/{pid}/receipts")
async def receipt(pid:str,data:Receipt,user=Depends(write)):
    await room(pid,user)
    patch={"delivered":user["id"]}
    if data.seen:
        patch["seen"]=user["id"]
    await db.room_messages.update_many({"project":pid,"id":{"$in":data.ids},"sender":{"$ne":user["id"]}},
                                       {"$addToSet":patch})
    return {"ok":True}


@router.get("/{pid}/messages/{mid}/file")
async def download(pid:str,mid:str,user=Depends(read)):
    await room(pid,user)
    row=await db.room_messages.find_one({"project":pid,"id":mid})
    data=await storage.open_by_key(row["key"]) if row and row.get("key") else None
    if not data:
        raise HTTPException(404,"File unavailable.")
    return Response(content=data[0],media_type="application/octet-stream",headers={
        "Content-Disposition":storage.content_disposition("attachment",row["filename"]),"Cache-Control":"private,no-store",
        "X-Content-Type-Options":"nosniff"})


@router.get("/{pid}/award/status")
async def award_status(pid:str,user=Depends(read)):
    p,role=await room(pid,user)
    if role not in ("admin","owner"):
        raise HTTPException(403,"Owner or administrator required.")
    award=p.get("authority_award") or {}
    return {"eligible":p.get("status")=="certified", "award":award if role=="admin" or award.get("verified") else {}}


@router.post("/{pid}/award/upload")
async def upload_award(pid:str,number:str=Form(...),level:Literal["Certified","Silver","Gold","Platinum"]=Form(...),
                       file:UploadFile=File(...),user=Depends(write)):
    from demo_guard import block_demo_external
    p,role=await room(pid,user)
    if role!="admin" or p["status"]!="certified" or p.get("certification_type")!="IGBC":
        raise HTTPException(403,"Internal assessment and administrator access required.")
    block_demo_external(p,"Official certificate")
    content=await file.read(8388609)
    if len(content)>8388608 or not content.startswith(b"%PDF-") or b"%%EOF" not in content[-2048:] or not 1<=len(number.strip())<=120:
        raise HTTPException(422,"Enter a certificate number and select a PDF up to 8 MB.")
    aid=uuid4().hex
    key=f"awards/{pid}/{aid}.pdf"
    await storage.save_bytes(key,content,"application/pdf","IGBC-certificate.pdf",{"uploaded_by":user["id"]})
    award={"id":aid,"number":number.strip(),"level":level,"uploaded_by":user["id"],"uploaded_at":now_iso(),"verified":False}
    result=await db.certification_projects.update_one({"id":pid,"status":"certified","authority_award.verified":{"$ne":True}},
        {"$set":{"authority_award":award},"$push":{"room_history":history(user,"Authority PDF uploaded",award=aid)}})
    if not result.matched_count:
        await storage.delete_by_key(key)
        raise HTTPException(409,"Verified record is locked.")
    return award


async def award_bytes(pid,award):
    doc=await storage.open_by_key(f"awards/{pid}/{award['id']}.pdf")
    if not doc:
        raise HTTPException(404,"Certificate file unavailable.")
    return doc[0]


@router.get("/{pid}/award/pdf")
async def award_pdf(pid:str,user=Depends(read)):
    p,role=await room(pid,user)
    award=p.get("authority_award") or {}
    if not award or not (role=="admin" or (role=="owner" and award.get("verified"))):
        raise HTTPException(404,"No verified award available.")
    return Response(content=await award_bytes(pid,award),media_type="application/pdf",
        headers={"Cache-Control":"private, no-store","Content-Security-Policy":"sandbox",
                 "Content-Disposition":'inline; filename="IGBC-certificate.pdf"'})


class Confirmation(BaseModel):
    number:str
    verified_against_authority:Literal[True]


@router.post("/{pid}/award/{aid}/publish")
async def publish(pid:str,aid:str,confirmation:Confirmation,user=Depends(write)):
    from demo_guard import block_demo_external
    from email_service import send_email
    p,role=await room(pid,user)
    award=p.get("authority_award") or {}
    if role!="admin" or not award or award["id"]!=aid or confirmation.number.strip()!=award["number"]:
        raise HTTPException(403,"Check administrator rights and certificate reference.")
    block_demo_external(p,"Official certificate delivery")
    owner=await db.users.find_one({"id":p["client_id"],"active":True,"email_verified":True},{"email":1})
    if not owner:
        raise HTTPException(409,"Verified recipient required.")
    content=await award_bytes(pid,award)
    result=await db.certification_projects.update_one({"id":pid,"status":"certified","authority_award.id":aid,
        "authority_award.delivery":{"$nin":["sending","sent"]}},
        {"$set":{"authority_award.verified":True,"authority_award.verified_at":now_iso(),
                  "authority_award.verified_by":user["id"],"authority_award.delivery":"sending"},
         "$push":{"room_history":history(user,"Administrator verified award",award=aid)}})
    if not result.matched_count:
        raise HTTPException(409,"Delivery already queued or completed.")
    text="Congratulations! Your official IGBC certificate is attached. A copy is available in your project."
    try:
        sent=await send_email(owner["email"],"Your IGBC certificate is available",text,"<p>"+text+"</p>",
            attachments=[{"content":content,"filename":"IGBC-certificate.pdf","content_type":"application/pdf"}])
    except Exception:
        sent=False
    state="sent" if sent else "failed"
    await db.certification_projects.update_one({"id":pid,"authority_award.id":aid},
        {"$set":{"authority_award.delivery":state}})
    await notify(p["client_id"],pid,"Official certificate available",f"/portal/projects/{pid}",aid)
    return {"delivery":state}
