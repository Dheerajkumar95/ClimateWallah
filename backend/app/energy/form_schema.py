"""Trusted workbook layout for the guided audit form.

The workbook is read only to describe its fields. Uploaded/user formulas are never
evaluated, examples are never copied into a new audit, and missing inputs do not
become zero. Calculations below are explicit, reviewable arithmetic.
"""
from copy import deepcopy
from datetime import date
from functools import lru_cache
from pathlib import Path
import math
import re

from openpyxl import load_workbook
from openpyxl.utils import get_column_letter

SCHEMA_VERSION = 1
SECTION_IDS = (
    "1_Project_Site", "2_Operations", "3_Schedules", "4_Envelope_Opaque",
    "5_Fenestration", "6_Zones_Spaces", "7_HVAC", "8_Lighting",
    "9_Electrical_Assets", "10_Plug_Process", "12_Document_Checklist",
    "11_Energy_Bills",
)
TITLES = (
    "Project & building details", "Building operations", "Operating schedules",
    "Walls, roof & floors", "Windows & glazing", "Zones & spaces", "HVAC systems",
    "Lighting", "Electrical assets", "Plug & process loads", "Documents & drawings",
    "12-month energy bills",
)
DESCRIPTIONS = (
    "Identify the building, location and areas used in this assessment.",
    "Describe actual operating hours, occupancy and indoor conditions.",
    "Enter actual hourly profiles. Usage fractions range from 0 to 1; cooling set points use °C.",
    "Record construction layers and their sources. Code limits require independent verification.",
    "Record facade areas, glass properties and shading from drawings or datasheets.",
    "Add one space or thermal zone per row, with its floor and area.",
    "Record installed systems and equipment using nameplates, drawings and measurements.",
    "Add fixtures by floor and zone. Identify the same zone consistently when adding fixture types.",
    "Record power supply, backup, renewable energy, lifts and pumping equipment.",
    "Record equipment quantities, actual usage and operating hours.",
    "Set the status of each requested document and record where it can be found.",
    "Upload and confirm each monthly bill. Add actual supporting utility data where available.",
)
INPUT_FILLS = {"FFFFF2CC", "FFF2F2F2"}


def _is_input(cell):
    return (cell.data_type != "f" and cell.fill.fgColor.type == "rgb"
            and cell.fill.fgColor.rgb in INPUT_FILLS)


def _field(cell, label, unit="", kind="text", **extra):
    field = {"cell": cell, "label": str(label), "unit": str(unit or ""),
             "type": kind, "required": False, **extra}
    if kind == "number":
        field.setdefault("min", 0)
        field.setdefault("max", 1_000_000_000_000)
    return field


def _put(section, descriptor, calculated=False):
    if calculated:
        descriptor.update(computed=True, required=False)
    section["calculated_cells" if calculated else "cells"][descriptor["cell"]] = descriptor
    return descriptor


def _fields_sections(sheet, section):
    group = None
    for row in range(5, sheet.max_row + 1):
        marker, label, unit = (sheet.cell(row, col).value for col in (1, 2, 3))
        if marker and not label:
            group = {"id": f"fields_{row}", "title": re.sub(r"^[A-Z]\.\s*", "", str(marker)),
                     "type": "fields", "fields": []}
            section["groups"].append(group)
            continue
        if not marker or not label or group is None:
            continue
        coord = f"D{row}"
        kind = "text" if unit in {"text", "list", "hh:mm"} else "number"
        if unit == "date":
            kind = "date"
        extra = {"guidance": str(sheet.cell(row, 6).value or ""), "ref": str(marker)}
        if unit == "list":
            options = str(sheet.cell(row, 6).value or "").split(" / ")
            if len(options) > 1:
                kind, extra["options"] = "select", options
        if section["id"] == "1_Project_Site":
            if row in (22, 23):  # paired dry-bulb / wet-bulb values
                kind = "text"
            if row == 16:
                extra.update(min=-90, max=90)
            elif row == 17:
                extra.update(min=-180, max=180)
            elif row == 18:
                extra.update(min=-500, max=10000)
            elif row == 24:
                extra.update(min=-100, max=100)
            elif row == 26:
                extra.update(min=0, max=360)
            elif row == 12:
                extra.update(min=1800, max=date.today().year + 10, integer=True)
            elif row in (32, 33, 46):
                extra["integer"] = True
            if row in (6, 7, 8, 9, 15, 39, 42):
                extra["required"] = True
            if row == 39:
                extra["exclusive_min"] = 0
            if row == 6:
                extra["max_length"] = 150
            if row == 15:
                extra["max_length"] = 100
            if row == 8:
                extra["max_length"] = 500
        else:
            if row == 24:
                kind = "text"  # a temperature or an explicit OFF setting
            if row in (6, 7, 16, 17):
                extra["required"] = True
            if row == 6:
                extra.update(min=0, max=7, integer=True)
            if row == 10:
                extra.update(min=0, max=366, integer=True)
            if row in (12, 13):
                extra["max"] = 24
            if row in (16, 17, 20):
                extra["integer"] = True
            if row in (18, 26):
                extra["max"] = 100
            if row in (23, 25, 27):
                extra.update(min=-100, max=100)
        descriptor = _field(coord, label, unit, kind, **extra)
        calculated = sheet[coord].data_type == "f"
        if not calculated:
            descriptor["source_cell"] = f"E{row}"
            _put(section, _field(f"E{row}", f"Source / remarks for {label}", max_length=2000))
        elif coord == "D44":
            descriptor["unit"] = "fraction (0–1)"
        _put(section, descriptor, calculated)
        group["fields"].append(descriptor)


def _table(sheet, section, header, first, last, title, numeric="", required="",
           fixed_rows=False, initial_rows=1, types=None, options=None):
    types, options = types or {}, options or {}
    numeric = set(numeric.split())
    required = set(required.split())
    columns = []
    for column in range(1, sheet.max_column + 1):
        label = sheet.cell(header, column).value
        if label is None:
            continue
        letter = get_column_letter(column)
        kind = types.get(letter, "number" if letter in numeric else "text")
        if letter in options:
            kind = "select"
        col = {"key": letter, "label": str(label), "type": kind}
        columns.append(col)
        for row in range(first, last + 1):
            c = sheet.cell(row, column)
            desc = _field(c.coordinate, label, "", kind, required=letter in required,
                          group=f"table_{header}", row=row)
            if letter in options:
                desc["options"] = options[letter]
            if _is_input(c):
                if "%" in c.number_format:
                    desc.update(type="number", unit="fraction (0–1)", max=1)
                if kind == "number" and ("Qty" in str(label) or str(label) in {"Year", "Year installed", "Layer no. (outside→inside)"}):
                    desc["integer"] = True
                    if str(label).startswith("Year"):
                        desc.update(min=1800, max=date.today().year + 10)
                if "hrs/day" in str(label):
                    desc["max"] = 24
                if "PF" in str(label) and "Projection" not in str(label):
                    desc["max"] = 1
                if "Diversity" in str(label) or str(label) in {"SHGC", "SHGC multiplier (M)"}:
                    desc["max"] = 1
                if section["id"] == "9_Electrical_Assets" and header == 15 and letter == "I":
                    desc.update(unit="fraction (0–1)", max=1, exclusive_min=0)
                if section["id"] == "7_HVAC" and header == 25 and letter == "H":
                    desc.update(type="number", min=1, max=5, integer=True)
                if (section["id"] == "6_Zones_Spaces" and letter == "M") or (section["id"] == "7_HVAC" and header == 35 and letter == "L"):
                    desc.update(min=-100, max=100)
                _put(section, desc)
            elif c.data_type == "f":
                desc["type"] = "number"
                if "%" in c.number_format or "Loading (%)" in str(label):
                    desc["unit"] = "fraction (0–1)"
                _put(section, desc, True)
            elif c.value is not None:
                section["fixed_cells"][c.coordinate] = c.value
    group = {"id": f"table_{header}", "title": title, "type": "table", "columns": columns,
             "row_start": first, "row_end": last, "initial_rows": last-first+1 if fixed_rows else initial_rows,
             "fixed_rows": fixed_rows, "required_columns": [c["key"] for c in columns if c["key"] in required]}
    section["groups"].append(group)
    return group


def _summary(sheet, section, entries, title="Calculated summary"):
    group = {"id": "summary_"+str(len(section["groups"])), "title": title,
             "type": "fields", "fields": []}
    for coord, label, unit in entries:
        desc = _field(coord, label, unit, "number")
        _put(section, desc, not _is_input(sheet[coord]))
        group["fields"].append(desc)
    section["groups"].append(group)


@lru_cache(maxsize=1)
def _schema():
    workbook = load_workbook(Path(__file__).with_name("template.xlsx"), data_only=False, keep_links=False)
    sections = []
    for index, sid in enumerate(SECTION_IDS):
        sheet = workbook[sid]
        section = {"id": sid, "title": TITLES[index], "description": DESCRIPTIONS[index],
                   "step": index+1, "groups": [], "cells": {}, "calculated_cells": {},
                   "fixed_cells": {}, "defaults": {}, "is_bill_step": sid == "11_Energy_Bills",
                   "allow_not_applicable": sid not in {"1_Project_Site", "2_Operations", "12_Document_Checklist", "11_Energy_Bills"}}
        if sid in {"1_Project_Site", "2_Operations"}:
            _fields_sections(sheet, section)
        elif sid == "3_Schedules":
            for row in range(5, 23, 3):
                # Each schedule is a small three-day grid, rather than one 18-row wall.
                group = _table(sheet, section, 4, row, row+2, str(sheet[f"A{row}"].value),
                               " ".join(get_column_letter(c) for c in range(3, 27)), fixed_rows=True)
                group["id"] = f"schedule_{row}"
                if row == 17:
                    group["columns"] = [c for c in group["columns"] if c["key"] != "AA"]
                for r in range(row, row+3):
                    for c in range(3, 27):
                        f = section["cells"][f"{get_column_letter(c)}{r}"]
                        f.update(min=-100 if row == 17 else 0, max=100 if row == 17 else 1,
                                 unit="°C" if row == 17 else "fraction (0–1)")
        elif sid == "4_Envelope_Opaque":
            _table(sheet, section, 4, 5, 40, "Construction layers", "D F G H I K", "A B D E F G")
            _table(sheet, section, 43, 44, 51, "Assembly performance", "D G", "A B D")
            for r in range(44, 52):
                section["calculated_cells"][f"H{r}"].update(type="text", label="Meets entered limit")
                section["cells"][f"G{r}"]["guidance"] = "Enter a verified limit for the applicable code and climate. This is not a certification."
            section["groups"][1]["columns"][-1]["label"] = "Meets entered limit"
        elif sid == "5_Fenestration":
            _table(sheet, section, 4, 5, 13, "Facade and glazing details", "C D J K L M O P R", "C D", fixed_rows=True)
            _summary(sheet, section, [("C14", "Gross exterior wall area", "m²"), ("D14", "Wall glazing area", "m²"),
                                     ("E14", "Overall window-to-wall ratio", "fraction (0–1)"),
                                     ("K14", "Area-weighted assembly U-value", "W/m²K"),
                                     ("L14", "Area-weighted SHGC", "fraction (0–1)"),
                                     ("E20", "Skylight to roof area ratio", "fraction (0–1)")])
            # Template's generic compliance constants are illustrative, not legal assertions.
            for coord, label in [("E17", "Window-to-wall code review"), ("E18", "Assembly U-value code review"), ("E19", "SHGC code review")]:
                _put(section, _field(coord, label, kind="text"), True)
        elif sid == "6_Zones_Spaces":
            _table(sheet, section, 4, 5, 65, "Spaces and zones", "D H I K L M N", "A B C D E",
                   options={"E": ["Y", "N"], "F": ["Perimeter", "Core"]})
            _summary(sheet, section, [(f"D{r}", sheet[f"B{r}"].value, "") for r in range(67,74)])
        elif sid == "7_HVAC":
            specs = [(5,"HVAC system overview","D E F I","A B D F",{}),
                     (15,"Chillers","E F I N O P","A B E F",{"M":["Y","N"]}),
                     (25,"VRF, split and package units","D E G H K M","A B D E K",{}),
                     (35,"Air handling units and FCUs","D E F H K L M","A B D F",{"G":["Y","N"]}),
                     (45,"Pumps","C D E H J","A B E",{"F":["Y","N"]}),
                     (55,"Cooling towers","C D F G H I J","A B C H",{"E":["Y","N"]}),
                     (65,"Ventilation and exhaust fans","C D E G","A B D E",{})]
            for h,title,numeric,required,options in specs:
                _table(sheet,section,h,h+1,h+7,title,numeric,required,options=options)
        elif sid == "8_Lighting":
            _table(sheet,section,4,5,55,"Lighting fixtures","D G H N O","A B D E G H",options={"L":["Y","N"],"M":["Y","N"]})
            _summary(sheet,section,[(f"E{r}",sheet[f"B{r}"].value,"") for r in range(57,63)])
            section["calculated_cells"]["E57"]["label"] = "Unique entered zone area (m²)"
            section["calculated_cells"]["E59"]["label"] = "LPD across entered zones (W/m²)"
        elif sid == "9_Electrical_Assets":
            specs = [(5,"Power supply and transformers","C E F G I J L","A B C",{}),
                     (15,"UPS systems","C D G I L M","A B C D",{}),
                     (25,"Diesel generator sets","B D F G H J N","A B D",{"L":["Y","N"]}),
                     (35,"Renewable energy and storage","C D E G J","A B C",{}),
                     (45,"Lifts and escalators","D E G H I","A B E G",{}),
                     (55,"Water pumping, STP, WTP and DHW","C D F","A B C D",{"E":["Y","N"]})]
            for h,title,numeric,required,options in specs:
                group = _table(sheet,section,h,h+1,h+7,title,numeric,required,options=options)
                if h == 25:
                    # The workbook assumes 0.8 PF. Ask for the actual rated PF instead.
                    group["columns"].append({"key":"O","label":"Rated power factor (0–1)","type":"number"})
                    for r in range(26,33):
                        _put(section,_field(f"O{r}","Rated power factor","fraction (0–1)","number",max=1,exclusive_min=0,group="table_25",row=r))
        elif sid == "10_Plug_Process":
            for h,title in [(5,"Equipment inventory"),(15,"Pantry, kitchen and special processes")]:
                _table(sheet,section,h,h+1,h+7,title,"C D F G"+(" I" if h==5 else ""),"A B C D F G")
        elif sid == "12_Document_Checklist":
            _table(sheet,section,4,5,24,"Document checklist",fixed_rows=True,options={"D":["Pending","Received","Partial","N/A"]})
            section["defaults"] = {f"D{r}":"Pending" for r in range(5,25)}
            for r in range(5,25):
                section["cells"][f"D{r}"]["required"] = True
        elif sid == "11_Energy_Bills":
            _table(sheet,section,4,5,16,"Monthly utility data","B C D E F G H I L M N",fixed_rows=True)
            for r in range(5,17):
                section["fixed_cells"][f"A{r}"] = f"Month {r-4}"
                section["cells"][f"B{r}"].update(min=1,max=366,integer=True)
                section["cells"][f"E{r}"].update(max=1,unit="fraction (0–1)")
                for col in "CDEF":
                    section["cells"][f"{col}{r}"].update(read_only=True,bill_derived=True,computed=True)
            _summary(sheet,section,[(f"F{r}",sheet[f"A{r}"].value,"") for r in range(19,24)])
            for c in range(2,15):
                coord=f"{get_column_letter(c)}17"
                _put(section,_field(coord,"Annual "+str(sheet.cell(4,c).value),kind="number"),True)
            section["bill_derived_columns"] = ["C","D","E","F"]
        sections.append(section)
    workbook.close()
    return {"version":SCHEMA_VERSION,"sections":sections}


def get_schema():
    """Return a caller-owned schema: mutating it cannot alter validation rules."""
    return deepcopy(_schema())


def _section(section_id):
    found = next((s for s in _schema()["sections"] if s["id"] == section_id), None)
    if not found:
        raise ValueError("Unknown building-data section")
    return found


def _present(value):
    return value is not None and value != ""


def _normalized(value, field):
    if value is None or value == "":
        return None
    label = field["label"]
    if isinstance(value, bool) or not isinstance(value,(str,int,float)):
        raise ValueError(f"{label}: enter a valid {field['type']} value")
    if field["type"] == "number":
        try:
            value = float(value)
        except (ValueError,TypeError):
            raise ValueError(f"{label}: enter a number") from None
        if not math.isfinite(value):
            raise ValueError(f"{label}: enter a finite number")
        if value < field.get("min",0) or value > field.get("max",1_000_000_000_000):
            raise ValueError(f"{label}: value must be between {field.get('min',0)} and {field.get('max',1_000_000_000_000)}")
        if "exclusive_min" in field and value <= field["exclusive_min"]:
            raise ValueError(f"{label}: value must be greater than {field['exclusive_min']}")
        if field.get("integer") and not value.is_integer():
            raise ValueError(f"{label}: enter a whole number")
        return int(value) if value.is_integer() else value
    if not isinstance(value,str):
        raise ValueError(f"{label}: enter text")
    value = value.strip()
    if not value:
        return None
    if len(value)>field.get("max_length",2000):
        raise ValueError(f"{label}: value is too long")
    if field["type"] == "date":
        try:
            if not re.fullmatch(r"\d{4}-\d{2}-\d{2}",value):
                raise ValueError("date format")
            date.fromisoformat(value)
        except ValueError:
            raise ValueError(f"{label}: use a valid YYYY-MM-DD date") from None
    if field.get("options") and value not in field["options"]:
        raise ValueError(f"{label}: choose an available option")
    return value


def _active_rows(section, group, cells):
    return [row for row in range(group["row_start"],group["row_end"]+1)
            if any(_present(cells.get(col["key"]+str(row)))
                   for col in group["columns"] if col["key"]+str(row) in section["cells"])]


def validate_section(section_id, cells, complete=False, not_applicable=False, notes=""):
    """Validate only trusted input coordinates and return normalized cell values.

    complete validates the populated rows and minimum data, not every optional
    field. The API separately checks uploaded/confirmed monthly bill evidence.
    """
    section = _section(section_id)
    if not isinstance(cells,dict) or len(cells)>5000:
        raise ValueError("Provide a bounded dictionary of form cells")
    if not isinstance(notes,str) or len(notes)>4000:
        raise ValueError("Section notes must be text up to 4,000 characters")
    normalized={}
    for coord,value in cells.items():
        if coord not in section["cells"]:
            raise ValueError(f"{coord}: this cell is not an editable input")
        if section["cells"][coord].get("bill_derived"):
            raise ValueError(f"{coord}: confirm these values on the original monthly bill")
        normalized[coord]=_normalized(value,section["cells"][coord])
    if not_applicable:
        if not section["allow_not_applicable"]:
            raise ValueError("This section cannot be marked not applicable")
        if len(notes.strip())<10:
            raise ValueError("Explain why this section does not apply (at least 10 characters)")
        if any(_present(v) for v in normalized.values()):
            raise ValueError("Remove entered data before marking the section not applicable")
        return normalized
    if section_id == "1_Project_Site":
        if _present(normalized.get("D39")) and _present(normalized.get("D42")) and normalized["D42"]>normalized["D39"]:
            raise ValueError("Conditioned area cannot exceed above-ground built-up area")
    if section_id == "5_Fenestration":
        for row in range(5,14):
            wall,glass=normalized.get(f"C{row}"),normalized.get(f"D{row}")
            if wall is not None and glass is not None and glass>wall:
                raise ValueError(f"Row {row}: glazed area cannot exceed gross wall/roof area")
    if not complete:
        return normalized
    if section_id in {"1_Project_Site","2_Operations","12_Document_Checklist"}:
        missing=[f["label"] for c,f in section["cells"].items() if f.get("required") and not _present(normalized.get(c))]
        if missing:
            raise ValueError("Complete required fields: "+", ".join(dict.fromkeys(missing)))
    elif section_id == "3_Schedules":
        active=[row for row in range(5,23) if any(_present(normalized.get(f"{get_column_letter(c)}{row}")) for c in range(3,27))]
        if not active:
            raise ValueError("Enter at least one complete 24-hour schedule, or explain why schedules do not apply")
        for row in active:
            if any(not _present(normalized.get(f"{get_column_letter(c)}{row}")) for c in range(3,27)):
                raise ValueError(f"Schedule row {row}: enter all 24 hours; use 0 for a verified inactive hour")
    elif section_id != "11_Energy_Bills":
        active_count=0
        for group in section["groups"]:
            if group["type"]!="table":
                continue
            for row in _active_rows(section,group,normalized):
                active_count+=1
                missing=[col["label"] for col in group["columns"]
                         if section["cells"].get(col["key"]+str(row),{}).get("required")
                         and not _present(normalized.get(col["key"]+str(row)))]
                if missing:
                    raise ValueError(f"{group['title']}, row {row-group['row_start']+1}: complete "+", ".join(missing))
        if not active_count:
            raise ValueError("Enter at least one complete data row, or explain why this section does not apply")
    return normalized


def _cells(sections, sid):
    value=(sections or {}).get(sid,{})
    return value.get("cells",{}) if isinstance(value,dict) and "cells" in value else value


def derive_metadata(sections):
    cells=_cells(sections,"1_Project_Site") or {}
    result={key:cells[coord] for key,coord in [("name","D6"),("city","D15"),("address","D8")]
            if _present(cells.get(coord))}
    area=cells.get("D42")
    if area is None or area==0:
        area=cells.get("D39")
    if isinstance(area,(int,float)) and not isinstance(area,bool) and math.isfinite(area) and area>0:
        result["area"]=area
    return result


derive_project_metadata=derive_metadata


def section_summary(sections):
    output=[]
    for s in _schema()["sections"]:
        data=(sections or {}).get(s["id"],{})
        cells=data.get("cells",{})
        complete=bool(data.get("complete"))
        try:
            if complete:
                validate_section(s["id"],cells,True,data.get("not_applicable",False),data.get("notes", ""))
        except ValueError:
            complete=False
        output.append({"id":s["id"],"title":s["title"],"complete":complete,
                       "not_applicable":bool(data.get("not_applicable")),
                       "filled_fields":sum(_present(v) for v in cells.values()),
                       "status":"not_applicable" if complete and data.get("not_applicable") else "complete" if complete else "in_progress" if any(_present(v) for v in cells.values()) else "not_started"})
    return output


def calculate_section(section_id, cells, all_sections=None):
    """Calculate trusted derived cells; None is an unavailable result, never zero."""
    section=_section(section_id)
    out={cell:None for cell in section["calculated_cells"]}
    values=dict(cells or {})
    def n(key):
        v=out.get(key) if key in out else values.get(key)
        return v if isinstance(v,(int,float)) and not isinstance(v,bool) and math.isfinite(v) else None
    def calc(key,keys,fn):
        args=[n(c) for c in keys]
        if all(v is not None for v in args):
            try:
                value=fn(*args)
                if isinstance(value,(int,float)) and math.isfinite(value):out[key]=round(value,8)
            except (ZeroDivisionError,OverflowError):pass
    def total(key,keys):calc(key,keys,lambda *v:sum(v))
    def ratio(key,a,b,factor=1):calc(key,[a,b],lambda x,y:x/y*factor)
    def used_rows(group):return _active_rows(section,group,values)
    def sum_rows(key,col,rows):
        if rows:total(key,[f"{col}{r}" for r in rows])
    def weighted(key,weight,value,rows):
        if rows and all(n(f"{weight}{r}") is not None and n(f"{value}{r}") is not None for r in rows):
            den=sum(n(f"{weight}{r}") for r in rows)
            if den:out[key]=round(sum(n(f"{weight}{r}")*n(f"{value}{r}") for r in rows)/den,8)
    if section_id=="1_Project_Site":
        total("D41",["D39","D40"]);calc("D43",["D39","D42"],lambda a,b:a-b);ratio("D44","D42","D39")
    elif section_id=="3_Schedules":
        for r in list(range(5,17))+list(range(20,23)):total(f"AA{r}",[f"{get_column_letter(c)}{r}" for c in range(3,27)])
    elif section_id=="4_Envelope_Opaque":
        for r in range(5,41):calc(f"J{r}",[f"F{r}",f"G{r}"],lambda a,b:a/1000/b)
        for r in range(44,52):
            assembly=values.get(f"A{r}")
            matching=[i for i in range(5,41) if assembly and values.get(f"A{i}")==assembly]
            sum_rows(f"C{r}","J",matching);total(f"E{r}",[f"C{r}",f"D{r}"]);calc(f"F{r}",[f"E{r}"],lambda x:1/x)
            if n(f"F{r}") is not None and n(f"G{r}") is not None:
                out[f"H{r}"]="Yes — entered limit only" if n(f"F{r}")<=n(f"G{r}") else "No — entered limit only"
    elif section_id=="5_Fenestration":
        for r in range(5,14):
            ratio(f"E{r}",f"D{r}",f"C{r}")
            calc(f"Q{r}",[f"L{r}",f"P{r}"],lambda a,b:a*b)
        total("C14",[f"C{r}" for r in range(5,13)]);total("D14",[f"D{r}" for r in range(5,13)]);ratio("E14","D14","C14")
        rows=[r for r in range(5,14) if n(f"D{r}") is not None and n(f"D{r}")>0]
        weighted("K14","D","K",rows);weighted("L14","D","L",rows)
        for coord in ("E17","E18","E19"):out[coord]="Requires applicable code verification"
        project=_cells(all_sections,"1_Project_Site") or {}
        if isinstance(project.get("D47"),(int,float)) and project["D47"]>0 and n("D13") is not None:
            out["E20"]=round(n("D13")/project["D47"],8)
    elif section_id=="6_Zones_Spaces":
        rows=used_rows(section["groups"][0])
        for r in rows:ratio(f"J{r}",f"D{r}",f"I{r}")
        sum_rows("D67","D",rows);sum_rows("D70","I",rows)
        if rows and all(values.get(f"E{r}") in {"Y","N"} and n(f"D{r}") is not None for r in rows):
            for coord,status in [("D68","Y"),("D69","N")]:out[coord]=sum(n(f"D{r}") for r in rows if values.get(f"E{r}")==status)
        weighted("D71","D","K",rows);weighted("D72","D","L",rows)
        area=(_cells(all_sections,"1_Project_Site") or {}).get("D42")
        if n("D68") is not None and isinstance(area,(int,float)):out["D73"]=n("D68")-area
    elif section_id=="7_HVAC":
        for r in range(6,13):ratio(f"G{r}",f"F{r}",f"D{r}",1000)
        for r in range(16,23):
            ratio(f"G{r}",f"F{r}",f"E{r}");calc(f"H{r}",[f"G{r}"],lambda x:3.517/x)
        for r in range(26,33):
            ratio(f"F{r}",f"D{r}",f"E{r}",3.517);calc(f"L{r}",[f"D{r}",f"K{r}"],lambda a,b:a*b)
        for r in range(46,53):ratio(f"I{r}",f"H{r}",f"E{r}")
    elif section_id=="8_Lighting":
        rows=used_rows(section["groups"][0])
        for r in rows:
            calc(f"I{r}",[f"G{r}",f"H{r}"],lambda a,b:a*b);ratio(f"J{r}",f"I{r}",f"D{r}")
        if rows and all(n(f"I{r}") is not None for r in rows):out["E58"]=sum(n(f"I{r}") for r in rows)/1000
        zones={}; valid=bool(rows)
        for r in rows:
            key=(values.get(f"A{r}"),values.get(f"B{r}")); area=n(f"D{r}")
            if not all(key) or area is None or (key in zones and zones[key]!=area):valid=False;break
            zones[key]=area
        if valid:
            out["E57"]=sum(zones.values())
            if out["E57"] and out["E58"] is not None:out["E59"]=round(out["E58"]*1000/out["E57"],8)
    elif section_id=="9_Electrical_Assets":
        for r in range(6,13):ratio(f"H{r}",f"G{r}",f"C{r}")
        for r in range(16,23):
            calc(f"E{r}",[f"C{r}",f"D{r}"],lambda a,b:a*b);ratio(f"H{r}",f"G{r}",f"E{r}")
            calc(f"J{r}",[f"G{r}",f"I{r}"],lambda a,b:a/b-a)
        for r in range(26,33):
            calc(f"E{r}",[f"D{r}",f"B{r}",f"O{r}"],lambda a,b,pf:a/(b*pf))
            ratio(f"I{r}",f"H{r}",f"G{r}");ratio(f"K{r}",f"J{r}",f"I{r}")
        for r in range(36,43):
            if "pv" in str(values.get(f"B{r}","")).lower() or "solar" in str(values.get(f"B{r}","")).lower():ratio(f"H{r}",f"G{r}",f"C{r}")
        for r in range(56,63):calc(f"G{r}",[f"C{r}",f"D{r}",f"F{r}"],lambda a,q,h:a*q*h)
    elif section_id=="10_Plug_Process":
        for r in list(range(6,13))+list(range(16,23)):
            calc(f"E{r}",[f"C{r}",f"D{r}"],lambda a,b:a*b/1000)
            calc(f"H{r}",[f"E{r}",f"F{r}",f"G{r}"],lambda a,b,c:a*b*c)
    elif section_id=="11_Energy_Bills":
        for r in range(5,17):
            total(f"J{r}",[f"C{r}",f"G{r}",f"I{r}"]);ratio(f"K{r}",f"F{r}",f"C{r}")
        for c in "BCFGHIJLN":total(c+"17",[f"{c}{r}" for r in range(5,17)])
        calc("D17",[f"D{r}" for r in range(5,17)],lambda *v:max(v))
        for c in "EM":calc(c+"17",[f"{c}{r}" for r in range(5,17)],lambda *v:sum(v)/len(v))
        ratio("K17","F17","C17");ratio("F21","G17","J17");ratio("F22","I17","J17")
        project=_cells(all_sections,"1_Project_Site") or {}; geometry=calculate_section("1_Project_Site",project)
        for coord,area in [("F19",geometry.get("D41")),("F20",project.get("D42"))]:
            if n("J17") is not None and isinstance(area,(int,float)) and area>0:out[coord]=round(n("J17")/area,8)
        # Use actual billing days rather than always assuming a non-leap year.
        calc("F23",["C17","B17","D17","E17"],lambda energy,days,demand,pf:(energy/(days*24))/(demand*pf))
    return out
