"""Role-scoped records for portfolio analysis. No file or contact data."""
from fastapi import APIRouter, Depends, Query
from fastapi.responses import JSONResponse
from database import db
from portal_auth import require_role

router=APIRouter(prefix="/api/collaboration/v1",tags=["Portfolio v1"])


@router.get("/portfolio")
async def portfolio(after:str=Query(default="",max_length=128),user=Depends(require_role("client","admin"))):
    from portal import SUMMARY_FIELDS, _project_summary
    query={"status":{"$ne":"deleted"}}
    if user["role"]=="client":
        query["client_id"]=user["id"]
    if after:
        query["id"]={"$gt":after}
    fields={**SUMMARY_FIELDS,"official_record.final_total":1,"authority_award.verified":1,
            "authority_award.level":1,"template_snapshot.version":1}
    fields.pop("review_payment",None)
    docs=await db.certification_projects.find(query,fields).sort("id",1).to_list(101)
    items=[]
    for doc in docs[:100]:
        summary=_project_summary(doc)
        row={k:summary[k] for k in ("id","name","city","certification_type","occupancy_type","status",
                                     "claimed_total","total_max","under_configuration")}
        award=doc.get("authority_award") or {}
        row.update(year=str(summary.get("reporting_year") or summary.get("created_at") or "")[:4],
                   version=(doc.get("template_snapshot") or {}).get("version"),
                   final=(doc.get("official_record") or {}).get("final_total"),
                   authority_level=award.get("level") if award.get("verified") else None)
        items.append(row)
    return JSONResponse({"schema":"climatewallah.portfolio.v1","items":items,
                         "next":items[-1]["id"] if len(docs)>100 else None},
                        headers={"Cache-Control":"private, no-store"})
