"""Versioned project export. Only allowlisted summaries leave the workspace."""
from rating_template import project_view_template, score_project


def changed_keys(previous, current):
    def values(snapshot,key):
        files=(snapshot.get("evidence") or {}).get(key) or []
        return ((snapshot.get("responses") or {}).get(key),sorted(f.get("id","") for f in files))
    all_keys=set()
    for row in (previous,current):
        for group in ("responses","evidence"):
            all_keys.update(row.get(group) or {})
    return sorted(key for key in all_keys if values(previous,key)!=values(current,key))


def passport(project):
    template=project_view_template(project)
    score=score_project(project)
    codes={i["id"]:i["code"] for c in template["categories"] for i in c["criteria"]}
    versions=[]
    previous={}
    for snapshot in project.get("snapshots") or []:
        versions.append({"revision":snapshot.get("version"),"at":snapshot.get("submitted_at"),
                         "claimed":(snapshot.get("score") or {}).get("claimed_total"),
                         "changed":[codes.get(key,key) for key in changed_keys(previous,snapshot)]})
        previous=snapshot
    award=project.get("authority_award") or {}
    decision=project.get("official_record") or {}
    categories=[]
    for category in template["categories"]:
        cid=category["id"]
        categories.append({"name":category["name"],"maximum":category.get("max_points"),
                           "claimed":score.get("categories",{}).get(cid),
                           "final":((project.get("final_score") or {}).get("categories") or {}).get(cid)})
    return {"schema":"climatewallah.building-passport.v1","project":project["id"],"name":project["name"],
            "city":(project.get("location") or {}).get("city"),"occupancy":project.get("occupancy_type"),
            "system":project.get("certification_type"),"rating_version":template.get("version"),
            "status":project["status"],"claimed":score.get("claimed_total"),"maximum":score.get("total_max"),
            "categories":categories,"submissions":versions,
            "internal":{"decision":decision.get("decision"),"points":decision.get("final_total"),
                        "band":decision.get("band"),"at":decision.get("finalized_at")},
            "authority":{key:award.get(key) for key in ("level","number","verified_at")} if award.get("verified") else None}
