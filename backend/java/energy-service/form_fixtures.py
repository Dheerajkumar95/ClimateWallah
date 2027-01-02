"""Regenerate Java calculation fixtures with PYTHONPATH=backend from the project root."""
from pathlib import Path
import json
from app.energy.form_schema import calculate_section, get_schema


def scenario(populated):
    inputs = {}
    for section in get_schema()["sections"]:
        cells = {}
        if populated:
            for key, spec in section["cells"].items():
                cells[key] = 2 if spec["type"] == "number" else "Y"
            if section["id"] == "1_Project_Site":
                cells.update(D39=150, D40=50, D42=100, D47=75)
            if section["id"] == "9_Electrical_Assets":
                cells["B36"] = "Solar PV"
        inputs[section["id"]] = cells
    return {"input": inputs, "expected": {
        key: calculate_section(key, values, inputs) for key, values in inputs.items()
    }}


if __name__ == "__main__":
    out = Path(__file__).parent / "src/test/resources/form-parity.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({"blank": scenario(False), "filled": scenario(True)},
                              ensure_ascii=False, sort_keys=True, indent=2) + "\n", encoding="utf-8")
