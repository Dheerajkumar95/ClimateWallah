"""Track external filing without changing any submitted project answer."""
from datetime import date, datetime, timedelta, timezone
from typing import Literal
from pydantic import BaseModel, Field

TRANSITIONS={
    "Ready":["Filed"],
    "Filed":["Under review","Clarification requested","Declined"],
    "Under review":["Clarification requested","Declined"],
    "Clarification requested":["Response filed","Declined"],
    "Response filed":["Under review","Clarification requested","Declined"],
    "Declined":["Filed"],
    "Verified":[]
}


class FilingUpdate(BaseModel):
    expected_revision:int=Field(ge=0)
    status:Literal["Filed","Under review","Clarification requested","Response filed","Declined"]
    reference:str=Field(min_length=1,max_length=100)
    occurred:date
    note:str=Field(default="",max_length=1000)


def filing_state(p):
    events=p.get("filing_events") or []
    last=events[-1] if events else {}
    status="Verified" if (p.get("authority_award") or {}).get("verified") else last.get("status","Ready")
    return {"revision":len(events),"status":status,"reference":last.get("reference",""),
            "events":events,"next":TRANSITIONS[status]}


def next_event(p,data,user,stamp):
    state=filing_state(p)
    if data.expected_revision!=state["revision"] or data.status not in state["next"]:
        raise ValueError("Filing changed or transition unavailable. Refresh the project.")
    ref=data.reference.strip()
    if not ref or (data.status!="Filed" and ref!=state["reference"]):
        raise ValueError("Use the existing filing reference.")
    today=datetime.fromisoformat(stamp).astimezone(timezone(timedelta(hours=5,minutes=30))).date()
    prior=state["events"][-1]["occurred"] if state["events"] else None
    if data.occurred>today or (prior and data.occurred.isoformat()<prior):
        raise ValueError("Use a date from the last update through today.")
    if data.status in ("Clarification requested","Response filed","Declined") and not data.note.strip():
        raise ValueError("Provide a short explanation for the project owner.")
    return {"status":data.status,"reference":ref,"occurred":data.occurred.isoformat(),
            "note":data.note.strip(),"actor":user.get("name") or "Administrator","at":stamp}
