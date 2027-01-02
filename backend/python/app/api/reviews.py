"""Explicit per-criterion publication. Draft scores never determine a decision."""
from app.services import project_access as policy
from uuid import uuid4
from typing import Literal
from urllib.parse import quote
from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, Field
from app.api.collaboration import room, history, modify, notify, read
from portal_auth import current_client_write, current_reviewer_write
from app.services.gnb_v4 import validate_claim
from rating_template import project_view_template
from database import db
from seed import now_iso

router=APIRouter(prefix="/api/collaboration")
FINAL={"Approved","Partial approval","Rejected"}


def rows(p):
    return {r["id"]:r for c in project_view_template(p).get("categories",[]) for r in c["criteria"]}


def unresolved(p):
    result=[]
    for k,row in rows(p).items():
        claim=(p.get("responses") or {}).get(k,{})
        d=p.get("decisions",{}).get(k,{})
        if d.get("status") in ("Changes requested","Resubmitted") or (
            (row["mandatory"] or claim.get("claimed_points")) and d.get("status") not in FINAL):
            result.append(row["code"])
    return result


def recommendation(d):
    return {k:d[k] for k in ("recommended_points","met","feedback") if k in d}


def confirmed(p):
    return {k:recommendation(d) for k,d in p.get("decisions",{}).items() if d["status"] in FINAL}


class Decision(BaseModel):
    action:Literal["approve","partial","reject","request"]
    feedback:str=Field(default="",max_length=2000)
    points:int=Field(default=0,ge=0,strict=True)
    version:str


def decide(row,claim,data):
    amount=claim.get("claimed_points",0)
    if not row["mandatory"] and not amount:
        raise HTTPException(422,"Add the authorised claim before reviewing it.")
    if data.action!="approve" and not data.feedback.strip():
        raise HTTPException(422,"Please explain the decision.")
    if data.action=="partial" and (row["mandatory"] or not 0<data.points<amount):
        raise HTTPException(422,"Select fewer points than claimed and at least one.")
    status={"approve":"Approved","reject":"Rejected","partial":"Partial approval","request":"Changes requested"}[data.action]
    d={"status":status,"feedback":data.feedback.strip(),"at":now_iso()}
    if data.action!="request":
        if row["mandatory"]:
            d["met"]=data.action=="approve"
        else:
            d["recommended_points"]=amount if data.action=="approve" else data.points if data.action=="partial" else 0
    return d


@router.post("/{pid}/decision/{key}")
async def publish_decision(pid:str,key:str,data:Decision,user=Depends(current_reviewer_write)):
    p,role=await room(pid,user)
    row=rows(p).get(key)
    if not row or role!="reviewer" or p["status"] not in ("submitted","assigned","under_review"):
        raise HTTPException(403,"An active assignment is required.")
    previous=p.get("decisions",{}).get(key,{})
    if data.version!=(p.get("updated_at") or "") or previous.get("status")=="Changes requested":
        raise HTTPException(409,"Project changed. Refresh before confirming.")
    d=decide(row,p.get("responses",{}).get(key,{}),data)
    d.update(actor=user["name"],reviewer_id=user["id"])
    rec=dict(p.get("reviewer_recommendations") or {})
    if data.action=="request":
        rec.pop(key,None)
    else:
        rec[key]=recommendation(d)
    fields={"status":"under_review","decisions":{**p.get("decisions",{}),key:d},"reviewer_recommendations":rec}
    await modify(p,user,fields,history(user,d["status"],criterion=key,before=previous,after=d))
    url="?credit="+quote(key,safe="")
    title=p["name"]+" · "+row["code"]+" · "+d["status"]
    await notify(p["client_id"],pid,title,"/portal/projects/"+pid+url,uuid4().hex)
    if data.action=="request":
        for m in p.get("members",[]):
            if m["accepted"] and not m.get("blocked") and key in policy.permitted_keys(p,m,m["level"],"edit"):
                await notify(m["id"],pid,title,"/portal/shared/"+pid+url,uuid4().hex)
    return d


class Correction(BaseModel):
    response:dict
    reply:str=Field(min_length=1,max_length=1500)
    version:str


@router.post("/{pid}/correction/{key}")
async def correct(pid:str,key:str,data:Correction,user=Depends(current_client_write)):
    p,role=await room(pid,user)
    old=p.get("decisions",{}).get(key,{})
    row=rows(p).get(key)
    if not row or role not in policy.MEMBER | {"owner"} or p["status"]!="under_review" or old.get("status")!="Changes requested":
        raise HTTPException(403,"Only a requested correction is editable.")
    if data.version!=p.get("updated_at") or not data.reply.strip():
        raise HTTPException(409,"Check your reply and refresh the latest version.")
    try:
        value=validate_claim(row,data.response,p.get("occupancy_type","owner"))
    except ValueError as e:
        raise HTTPException(422,str(e)) from e
    before=p.get("responses",{}).get(key,{})
    policy.criterion(p,user,role,"edit",key,value)
    if not row["mandatory"] and not value.get("claimed_points"):
        raise HTTPException(422,"Enter a positive claim for resubmission.")
    if row["mandatory"]:
        if not value.get("met"):
            raise HTTPException(422,"Confirm mandatory compliance before resubmitting.")
    update={**old,"status":"Resubmitted","reply":data.reply.strip(),"author":user["name"],"at":now_iso(),"previous":before}
    await modify(p,user,{"responses":{**p["responses"],key:value},"decisions":{**p["decisions"],key:update}},
        history(user,"Correction submitted",criterion=key,before=before,after=value,reason=data.reply.strip()))
    await notify(p["reviewer_id"],pid,row["name"]+" · Resubmitted","/reviewer/projects/"+pid+"?credit="+quote(key,safe=""),uuid4().hex)
    return {"saved":True}


@router.get("/{pid}/activity")
async def activity(pid:str,offset:int=Query(0,ge=0),user=Depends(read)):
    p,role=await room(pid,user,fields=("template_snapshot","project_type","occupancy_type","evidence"))
    # Page in Mongo, returning only ten entries and a continuation marker.
    rules=[{"events.private":{"$ne":True}}] if role not in ("owner","admin") else []
    if role in policy.MEMBER:
        keys=policy.permitted_keys(p,user,role,"assessment")
        docs=policy.permitted_keys(p,user,role,"documents")
        rules.append({"$or":[{"events.criterion":{"$exists":False}},
            {"events.criterion":{"$in":list(keys & docs)}},
            {"events.criterion":{"$in":list(keys)},"events.kind":{"$in":["Draft","Contribution","Correction submitted"]}},
            {"events.criterion":{"$in":list(docs)},"events.kind":{"$in":["Evidence","Evidence replaced"]}}]})
        if not policy.allowed(p,user,role,"read_chat"):
            rules.append({"events.channel":{"$exists":False}})
    pipeline=[{"$match":{"id":pid,"updated_at":p.get("updated_at")}},
        {"$project":{"events":{"$concatArrays":[{"$ifNull":["$score_history",[]]},
            {"$filter":{"input":{"$ifNull":["$room_history",[]]},"as":"e","cond":{"$not":["$$e.criterion"]}}},
            {"$ifNull":["$timeline",[]]}]}}},
        {"$unwind":{"path":"$events","includeArrayIndex":"pos"}},
        *[{"$match":rule} for rule in rules],{"$sort":{"events.at":-1,"pos":-1}},{"$skip":offset},{"$limit":11},
        {"$replaceRoot":{"newRoot":"$events"}}]
    events=await db.certification_projects.aggregate(pipeline).to_list(11)
    if events:
        index=rows(p)
        for h in events:
            key=h.get("criterion")
            h["title"]=index.get(key,{}).get("name",h.get("title",""))
            name=(h.get("after") or {}).get("file") if isinstance(h.get("after"),dict) else None
            matches=[f for f in (p.get("evidence") or {}).get(key,[]) if
                     (f["id"]==h["file_id"] if h.get("file_id") else name and f.get("original_name")==name)]
            if len(matches)==1:
                h["attachment"]=matches[0]
    return {"items":events[:10],"more":len(events)>10}


@router.get("/{pid}/project-files")
async def project_files(pid:str,user=Depends(read)):
    p,role=await room(pid,user,fields=("template_snapshot","project_type","occupancy_type","media","evidence"))
    if role in policy.MEMBER:
        raise HTTPException(403,"Use the assigned assessment sections.")
    def public_file(f):
        return {key:f[key] for key in ("filename","original_name","id") if key in f}
    result=[{**public_file(f),"group":"Project"} for f in p.get("media",[]) if role in ("owner","admin","reviewer")]
    index=rows(p)
    for k,files in p.get("evidence",{}).items():
        result.extend({**public_file(f),"group":"Evidence","title":index.get(k,{}).get("name")} for f in files)
    async for m in db.room_messages.find({"project":pid,"filename":{"$ne":None}},{"id":1,"filename":1}).sort("created_at",-1):
        if m.get("filename"):
            result.append({"group":"Chat","original_name":m["filename"],"id":m["id"]})
    return result
