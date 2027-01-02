"""Freeze the legacy scoring inputs without copying the UI or guideline content."""
import json
import runpy
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RESOURCE = ROOT / "certification-service/src/main/resources/legacy-scores.json"


def templates():
    source = runpy.run_path(str(ROOT.parent / "backend/rating_template.py"))
    output = {}
    for project_type, template in source["PROJECT_TYPE_TEMPLATE"].items():
        if not template:
            continue
        for occupancy in ("owner", "tenant"):
            view = source["view_template"](project_type, occupancy)
            output[project_type + "/" + occupancy] = {
                "total_max": view["total_max"],
                "thresholds": view["thresholds"],
                "under_configuration": False,
                "categories": [
                    {"id": c["id"], "max_points": c["max_points"],
                     "criteria": [{key: row[key] for key in ("id", "mandatory", "max_points", "code")}
                                  for row in c["criteria"]]}
                    for c in view["categories"]
                ],
            }
    return output


if __name__ == "__main__":
    if sys.argv[1:] == ["--write"]:
        RESOURCE.write_text(json.dumps(templates(), sort_keys=True, indent=2) + "\n")
    elif json.loads(RESOURCE.read_text()) != templates():
        raise SystemExit("Review differences in legacy project scoring inputs")
