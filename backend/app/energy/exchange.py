"""Monthly site totals for the selected audit. No account or meter identifiers."""
from fastapi import Depends, HTTPException
from fastapi.responses import JSONResponse
from .routes import router, read, access, db


@router.get("/audits/{id}/v1/monthly-consumption")
async def consumption(id:str,u=Depends(read)):
    audit=await access(id,u,{"expected":1,"_id":0})
    months=audit.get("expected") or []
    if not months:
        raise HTTPException(409,"Set the reporting period first.")
    query={"audit_id":id,"confirmed":True,"month":{"$in":months}}
    rows=await db.energy_bills.find(query,{"_id":0,"month":1,"data.kwh":1}).to_list(len(months))
    values={row["month"]:(row.get("data") or {}).get("kwh") for row in rows}
    return JSONResponse({"schema":"climatewallah.consumption.v1","unit":"kWh","audit":id,
                         "months":[{"month":m,"kwh":values.get(m)} for m in months]},
                        headers={"Cache-Control":"private, no-store","Content-Disposition":'attachment; filename="monthly-consumption.json"'})
