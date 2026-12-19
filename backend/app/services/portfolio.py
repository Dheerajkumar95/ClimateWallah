"""Professional outcomes. Workload uses current ownership and project status."""
from collections import Counter
from datetime import date, datetime, timedelta, timezone
from statistics import median

IST = timezone(timedelta(hours=5, minutes=30))


def local(value):
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
        return (dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)).astimezone(IST)
    except (AttributeError, TypeError, ValueError, OverflowError):
        return None


def metrics(rows, auditor, now):
    today = now.astimezone(IST).date()
    month = today.replace(day=1)
    months = []
    for _ in range(6):
        months.insert(0, month.isoformat()[:7])
        month = (month - timedelta(days=1)).replace(day=1)
    completed = {"completed"} if auditor else {"forwarded","certified","rejected"}
    counts, buckets = Counter(), Counter()
    hours, deviations = [], []
    on_time = dated = overdue = 0
    for row in rows:
        status = row.get("status")
        if status == "deleted":
            continue
        counts[status] += 1
        assignment = row.get("assignment") or {}
        start = local(row.get("assigned_at") if auditor else assignment.get("assigned_at"))
        end = local(row.get("review_completed_at") if auditor else row.get("forwarded_at"))
        try:
            due = date.fromisoformat(assignment.get("due_date"))
        except (ValueError,TypeError):
            due = None
        if status not in completed:
            if due and due < today:
                overdue += 1
            continue
        if end and end <= now and (not start or start <= end):
            buckets[end.strftime("%Y-%m")] += 1
            if start:
                hours.append((end-start).total_seconds()/3600)
            if due:
                dated += 1
                on_time += int(end.date() <= due)
        if not auditor and status in ("certified","rejected"):
            rec = (row.get("recommended_score") or {}).get("claimed_total")
            final = (row.get("final_score") or {}).get("claimed_total")
            if isinstance(rec,(float,int)) and isinstance(final,(float,int)):
                deviations.append(abs(final-rec))
    total=sum(counts.values())
    resolved=sum(counts[k] for k in completed)
    return {"total":total, "active":total-resolved, "returned":counts["changes_requested"],
            "completed":resolved,"completion":round(100*resolved/total) if total else None,
            "finalized":counts["certified"],"rejected":counts["rejected"],
            "median_hours":round(median(hours),1) if hours else None,"timed":len(hours),
            "on_time":on_time,"dated":dated,"overdue":overdue,
            "mean_change":round(sum(deviations)/len(deviations),1) if deviations else None,
            "compared":len(deviations),"months":[{"month":k,"count":buckets[k]} for k in months]}


async def professional_metrics(db,user,now):
    auditor=user["role"]=="auditor"
    col=db.energy_audits if auditor else db.certification_projects
    owner="auditor_id" if auditor else "reviewer_id"
    fields={"_id":0,"status":1,"assigned_at":1,"assignment.assigned_at":1,
            "assignment.due_date":1,"review_completed_at":1,"forwarded_at":1,
            "recommended_score.claimed_total":1,"final_score.claimed_total":1}
    query={owner:user["id"],"status":{"$ne":"deleted"}}
    report=metrics(await col.find(query,fields).to_list(None),auditor,now)
    if auditor:
        group=db.energy_requests.aggregate([
            {"$match":{"requested_by":user["id"]}},
            {"$group":{"_id":"$status","count":{"$sum":1}}}])
        requests={r["_id"]:r["count"] async for r in group}
        report.update(requests=sum(requests.values()),resolved=requests.get("resolved",0))
    return report
