"""Commercial scorecard for new workspaces. Project snapshots remain independent."""
from copy import deepcopy

from rating_template import COMMERCIAL_TEMPLATE
from app.services.evidence_guidance import GUIDANCE

SECTIONS = (
    ("ssp", "Site Selection and Planning",
     ["Local Building Regulations", "Site Management During Construction", "Differently Abled Friendly Design"],
     [("Access to Amenities and Transport", 2), ("Electric Vehicle Charging", 2),
      ("Sustainable Landscape", 5), ("Heat Island Reduction, Roof and Non-roof", 3),
      ("Outdoor Light Pollution Reduction", 1), ("Sustainability Initiatives", 2)]),
    ("wc", "Water Conservation",
     ["Rainwater Harvesting, Roof & Non-roof", "Water Efficient Plumbing Fixtures"],
     [("Water Use Reduction for Construction", 1), ("Rainwater Harvesting, Roof & Non-roof", 4),
      ("Water Efficient Plumbing Fixtures", 5), ("Irrigation Water Reduction", 2),
      ("Wastewater Treatment", 2), ("Alternate Water Use", 4), ("Water Metering & Management", 2)]),
    ("ee", "Energy Efficiency",
     ["Eco-friendly Refrigerants", "Minimum Energy Efficiency", "Commissioning Plan for Building Equipment & Systems"],
     [("Passive Design", 2), ("Enhanced Energy Efficiency", 10, 13), ("Renewable Energy", 10),
      ("Enhanced Commissioning for Building Equipment & Systems", 2), ("Energy Management", 2)]),
    ("bmr", "Building Materials and Resources",
     ["Waste Management, Post-occupancy", "Organic Waste Management, Post-occupancy"],
     [("Building Reuse and Sustainable Materials Procurement", 5), ("Embodied Carbon Assessment", 4),
      ("Organic Waste Management, Post-occupancy", 2), ("Towards Zero Waste to Landfill", 2)]),
    ("ieq", "Indoor Environmental Quality",
     ["Minimum Fresh Air Ventilation", "Tobacco Smoke Control"],
     [("Air Quality Management During Construction", 1), ("Low-emitting Materials", 2),
      ("Indoor Air Quality Monitoring", 4), ("Minimise Indoor and Outdoor Pollutants", 1),
      ("Daylighting and Controls", 5, 2), ("Outdoor Views", 1), ("Occupant Well-being Facilities", 1)]),
    ("id", "Innovation and Decarbonisation in Buildings", [],
     [("Innovation in Design", 4), ("GHG Inventorisation and Roadmap", 2),
      ("Environmental and Social Impact Drivers", 4), ("IGBC Accredited Professional", 1)]),
)


def commercial_pack():
    pack = deepcopy(COMMERCIAL_TEMPLATE)
    pack.update(version="4.0", certification_code="IGBC", categories=[])
    for order, (key, name, required, credits) in enumerate(SECTIONS):
        rows = []
        for kind, entries in (("MR", [(title, 0) for title in required]), ("Credit", credits)):
            for i, entry in enumerate(entries, 1):
                pre, final = GUIDANCE[f"{key}-{kind.lower()}-{i}"]
                rows.append({
                    "documents": {"Precertification": pre.split("|"), "Certification": final.split("|")},
                    "id": f"gnb4-{key}-{kind.lower()}-{i}", "code": f"{key.upper()} {kind} {i}",
                    "order": len(rows), "name": entry[0], "mandatory": kind == "MR",
                    "max_owner": entry[1], "max_tenant": entry[-1],
                })
        maxima = {occ: sum(row[f"max_{occ}"] for row in rows) for occ in ("owner", "tenant")}
        pack["categories"].append(dict(id=key, name=name, order=order, max_points=maxima, criteria=rows))
    return pack


def validate_claim(criterion, response, occupancy=None):
    if not isinstance(response, dict) or type(response.get("met", False)) is not bool:
        raise ValueError("Invalid checklist response.")
    points = response.get("claimed_points", 0)
    ceiling = 0 if criterion["mandatory"] else criterion["max_points"]
    if type(points) not in (int, float) or not 0 <= points <= ceiling:
        raise ValueError(f"Points must be between 0 and {ceiling}.")
    if criterion["id"].startswith("gnb4-") and int(points) != points:
        raise ValueError("Claim whole points for this checklist.")
    if not isinstance(response.get("notes", ""), str):
        raise ValueError("Invalid notes.")
    if "pathway" in response:
        paths={"gnb4-ee-credit-2":["ecsbc","ashrae"]+(["prescriptive"] if occupancy=="owner" else []),
               "gnb4-ee-credit-3":["onsite","offsite","combined"]}
        if response["pathway"] not in paths.get(criterion["id"],[]):
            raise ValueError("Invalid calculation method for this criterion and occupancy.")
    values = response.get("inputs", [])
    exclusions = response.get("exceptions", {})
    if not isinstance(values, list) or len(values) > 20 or any(
            v is not None and type(v) is not bool and (not isinstance(v,str) or len(v)>40) for v in values):
        raise ValueError("Invalid worksheet values.")
    if not isinstance(exclusions, dict) or len(exclusions)>100 or any(
            k.startswith("$") or not isinstance(v,str) or len(v)>500 for k,v in exclusions.items()):
        raise ValueError("Invalid applicability notes.")
    return {k: response[k] for k in ("met", "claimed_points", "notes", "inputs", "exceptions", "pathway") if k in response}


def checked_scores(template, values, field):
    criteria = {r["id"]: r for c in template["categories"] for r in c["criteria"]}
    validated = {}
    for key, item in values.items():
        if key not in criteria or not isinstance(item, dict):
            raise ValueError("Unknown score or criterion.")
        row = criteria[key]
        points = item.get(field, 0)
        if points == "":
            points = 0
        validate_claim(row, {"met": item.get("met", False), "claimed_points": points})
        result = {"met": item.get("met", False)} if row["mandatory"] else {field: points}
        if "feedback" in item:
            if not isinstance(item["feedback"], str) or len(item["feedback"]) > 2000:
                raise ValueError("Feedback must be at most 2000 characters.")
            result["feedback"] = item["feedback"].strip()
        validated[key] = result
    return validated


def review_result(criterion, claim, recommendation):
    if not recommendation:
        return None
    if criterion["mandatory"]:
        status = "Met" if recommendation.get("met") else "Changes needed"
    else:
        requested = claim.get("claimed_points", 0) or 0
        recommended = recommendation.get("recommended_points", 0) or 0
        if not requested and not recommended:
            status = "Not claimed"
        elif not recommended:
            status = "Rejected"
        elif recommended < requested:
            status = "Partially accepted"
        else:
            status = "Accepted"
    return {"status": status, **recommendation}


def missing_evidence(project, template, scores=None, field='claimed_points'):
    stage = project.get("evidence_stage")
    if not stage:
        return []
    missing = []
    for section in template.get("categories", []):
        for row in section["criteria"]:
            key = row["id"]
            response = (project.get("responses") or {}).get(key) or {}
            decision = response if scores is None else scores.get(key, {})
            if not row.get("evidence_required") or not (row["mandatory"] or decision.get(field)):
                continue
            files = [f for f in (project.get("evidence") or {}).get(key, [])
                     if f.get("stage") == stage and f.get("status") != "rejected"]
            labels = (row.get("documents") or {}).get(stage, [])
            required = [label for label in labels if label.startswith("! ") or
                        (label.startswith("? ") and not response.get("exceptions", {}).get(label,"").strip())]
            if not files and (not labels or any(not label.startswith("? ") for label in labels)):
                missing.append(row["code"])
            else:
                missing.extend(row["code"]+" · "+label[2:] for label in required if not any(
                    f.get("document") == label for f in files))
    return missing
