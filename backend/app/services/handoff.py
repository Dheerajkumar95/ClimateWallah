"""Build an owner-only working copy for manual submission, without account data."""
import asyncio
import json
import re
from tempfile import SpooledTemporaryFile
from zipfile import ZipFile

MAX_BYTES = 250 * 1024 * 1024


async def build_package(project, template, load):
    if project["status"] != "certified" or (project.get("official_record") or {}).get("decision") != "certified":
        raise ValueError("Internal assessment approval required.")
    stream = SpooledTemporaryFile(max_size=8 * 1024 * 1024)
    total = 0
    try:
        with ZipFile(stream, "w") as archive:
            from app.services.passport import passport
            if project.get("template_snapshot"):
                archive.writestr("passport-v1.json",json.dumps(passport(project),indent=2,ensure_ascii=False))
            overview = {k: project.get(k) for k in (
                "name", "project_type", "certification_type", "occupancy_type", "building_info",
                "location", "version", "submitted_at", "final_score")}
            overview.update(checklist_version=template.get("version"), sections=[])
            for i, category in enumerate(template.get("categories", []), 1):
                rows = []
                overview["sections"].append({"name": category["name"], "criteria": rows})
                for j, row in enumerate(category["criteria"], 1):
                    key = row["id"]
                    claim = (project.get("responses") or {}).get(key, {})
                    final = (project.get("final_responses") or {}).get(key, {})
                    files = []
                    rows.append({"code": row["code"], "name": row["name"], "mandatory": row["mandatory"],
                                 "maximum": row["max_points"], "claim": {k: claim[k] for k in
                                 ("met", "claimed_points", "notes") if k in claim},
                                 "internal_result": final.get("met" if row["mandatory"] else "final_points"),
                                 "files": files})
                    for n, file in enumerate((project.get("evidence") or {}).get(key, []), 1):
                        if file.get("status")=="rejected":
                            continue
                        filename = file["filename"]
                        if not re.fullmatch(r"[a-zA-Z0-9_-]+\.[a-zA-Z0-9]+", filename):
                            raise ValueError("Invalid stored document name.")
                        result = await load(f"evidence/{project['id']}/{filename}")
                        if not result:
                            raise ValueError("Missing evidence. Please contact support.")
                        content = result[0]
                        total += len(content)
                        if total > MAX_BYTES:
                            raise ValueError("Package exceeds 250 MB. Download files individually.")
                        stage = file.get("stage")
                        if stage not in ("Precertification", "Certification"):
                            stage = "Unclassified"
                        path = f"section-{i:02}/item-{j:02}/{stage}/{n:03}-{filename}"
                        await asyncio.to_thread(archive.writestr,path,content)
                        files.append({"path": path, "original_name": file.get("original_name"), "review": file.get("status")})
            lines = ["ClimateWallah  |  Internal assessment", str(overview.get("name") or "Project"),
                     f"Checklist {template.get('version', '')}  |  {project.get('occupancy_type', '')} occupied",
                     "For manual review. No official award or filing."]
            for i, section in enumerate(overview["sections"], 1):
                lines.extend(["", f"{i:02}  {section['name']}"])
                for j, item in enumerate(section["criteria"], 1):
                    score = item["internal_result"]
                    if score is None:
                        score = "Pending"
                    elif item["mandatory"]:
                        score = "Met" if score else "Not met"
                    else:
                        score = f"{score} / {item['maximum']}"
                    lines.append(f"  {j:02}  {item['code']}  {item['name']}  |  {score}")
                    lines.extend(f"      {file['path']}  ({file['review'] or 'pending'})" for file in item["files"])
            archive.writestr("Scorecard.txt", "\n".join(lines))
            archive.writestr("assessment.json", json.dumps(overview, indent=2, ensure_ascii=False, default=str))
            archive.writestr("README.txt", "ClimateWallah internal assessment. No official award or filing.\n"
                             "Use assessment.json to match each document to its criterion.\n"
                             "This private copy includes site details and current evidence excluding rejected files, including unverified files. "
                             "Check applicability and remove confidential material before manual submission.")
        stream.seek(0)
        return stream
    except BaseException:
        stream.close()
        raise
