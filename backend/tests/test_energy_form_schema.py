"""Workbook contract and engineering data-integrity checks for the audit wizard."""
from pathlib import Path

import pytest
from openpyxl import load_workbook

from app.energy.form_schema import (
    SECTION_IDS, calculate_section, derive_metadata, get_schema,
    section_summary, validate_section,
)


def schema_section(sid):
    return next(s for s in get_schema()["sections"] if s["id"] == sid)


def test_all_template_inputs_and_formulas_are_represented():
    workbook=load_workbook(Path(__file__).resolve().parents[1]/"app/energy/template.xlsx")
    schema=get_schema()
    assert tuple(s["id"] for s in schema["sections"]) == SECTION_IDS
    assert schema["sections"][-1]["is_bill_step"]
    total=0
    for section in schema["sections"]:
        sheet=workbook[section["id"]]
        inputs={c.coordinate for row in sheet for c in row if c.data_type != "f"
                and c.fill.fgColor.type == "rgb" and c.fill.fgColor.rgb in {"FFFFF2CC","FFF2F2F2"}}
        formulas={c.coordinate for row in sheet for c in row if c.data_type == "f"}
        assert inputs <= set(section["cells"]), section["id"]
        assert formulas <= set(section["calculated_cells"]), section["id"]
        assert not set(section["cells"]) & set(section["calculated_cells"])
        assert not set(section["cells"]) & set(section["fixed_cells"])
        total+=len(inputs)
        for group in section["groups"]:
            if group["type"]=="table" and not group["fixed_rows"]:
                assert group["initial_rows"]==1
            if group["type"]=="fields":
                for field in group["fields"]:
                    if field["cell"] in section["calculated_cells"]:
                        assert field["computed"] is True
        if section["id"] != "12_Document_Checklist":
            assert section["defaults"] == {}
        else:
            assert set(section["defaults"].values()) == {"Pending"}
    assert total==3948
    workbook.close()


def test_schema_copy_cannot_weaken_validator():
    schema=get_schema()
    schema["sections"][0]["cells"]["D39"]["min"]=-100
    with pytest.raises(ValueError):validate_section("1_Project_Site",{"D39":-3})


@pytest.mark.parametrize("cells",[
    {"D41":400}, {"D999":1}, {"__proto__":"polluted"},
    {"D39":float("nan")}, {"D39":float("inf")}, {"D39":True},
    {"D39":-1}, {"D39":"=1+2"}, {"D39":[1]},
    {"D15":{"$ne":None}}, {"D16":91}, {"D17":181},
    {"D9":"Unrecognized building category"},
])
def test_invalid_or_non_input_cells_are_rejected(cells):
    with pytest.raises(ValueError):validate_section("1_Project_Site",cells)


def test_partial_draft_and_explicit_zero_survive():
    result=validate_section("1_Project_Site",{"D6":"  Aster Tower  ","D42":"0","D40":""})
    assert result=={"D6":"Aster Tower","D42":0,"D40":None}
    with pytest.raises(ValueError,match="required"):
        validate_section("1_Project_Site",result,complete=True)


def test_project_completion_and_area_reconciliation():
    cells={"D6":"Aster Tower","D7":"Aster Ltd","D8":"Business Park Road", "D9":"Office",
           "D15":"Bengaluru","D39":1000,"D42":800}
    assert validate_section("1_Project_Site",cells,complete=True)==cells
    with pytest.raises(ValueError,match="Conditioned"):
        validate_section("1_Project_Site",{**cells,"D42":1200})
    result=derive_metadata({"1_Project_Site":{"cells":cells}})
    assert result=={"name":"Aster Tower","city":"Bengaluru","address":"Business Park Road","area":800}
    assert derive_metadata({"1_Project_Site":{"cells":{**cells,"D42":0}}})["area"]==1000


def test_not_applicable_requires_reason_and_is_not_an_empty_completion():
    with pytest.raises(ValueError,match="row"):
        validate_section("7_HVAC",{},complete=True)
    with pytest.raises(ValueError,match="Explain"):
        validate_section("7_HVAC",{},complete=True,not_applicable=True)
    assert validate_section("7_HVAC",{},True,True,"Naturally ventilated, without mechanical cooling.")=={}
    with pytest.raises(ValueError,match="cannot"):
        validate_section("1_Project_Site",{},True,True,"No building applicable")
    with pytest.raises(ValueError,match="Remove entered"):
        validate_section("7_HVAC",{"A6":"SYS-1"},True,True,"Not applicable to this building")


def test_table_completion_requires_data_not_only_a_label_or_remark():
    with pytest.raises(ValueError,match="complete"):
        validate_section("8_Lighting",{"A5":"L1","B5":"Office","O5":300},complete=True)
    row={"A5":"L1","B5":"Office","D5":100,"E5":"LED","G5":10,"H5":30}
    assert validate_section("8_Lighting",row,complete=True)==row
    with pytest.raises(ValueError,match="whole"):
        validate_section("8_Lighting",{**row,"H5":1.5})


def test_schedule_fraction_temperature_and_missing_hour_rules():
    with pytest.raises(ValueError,match="between"):
        validate_section("3_Schedules",{"C5":24})
    assert validate_section("3_Schedules",{"C17":24})=={"C17":24}
    with pytest.raises(ValueError,match="24 hours"):
        validate_section("3_Schedules",{"C5":0},complete=True)
    row={f"{chr(c)}5":0.5 for c in range(ord("C"),ord("Z")+1)}
    assert validate_section("3_Schedules",row,complete=True)==row
    assert calculate_section("3_Schedules",row)["AA5"]==12
    assert calculate_section("3_Schedules",{"C5":0})["AA5"] is None


def test_percentage_units_are_explicit_not_interchanged():
    section=schema_section("5_Fenestration")
    assert section["cells"]["M5"]["unit"]=="fraction (0–1)"
    with pytest.raises(ValueError):validate_section("5_Fenestration",{"M5":70})
    assert validate_section("5_Fenestration",{"M5":.7})["M5"]==.7
    assert validate_section("2_Operations",{"D18":70})["D18"]==70


def test_real_dates_and_subzero_temperature_inputs():
    assert validate_section("1_Project_Site",{"D13":"2024-02-29"})["D13"]=="2024-02-29"
    for invalid in ("2025-02-29","20260229","29/11/2026"):
        with pytest.raises(ValueError):validate_section("1_Project_Site",{"D13":invalid})
    assert validate_section("3_Schedules",{"C17":-18})["C17"]==-18
    assert validate_section("2_Operations",{"D23":-18})["D23"]==-18


def test_document_checklist_does_not_inherit_received_samples():
    defaults=schema_section("12_Document_Checklist")["defaults"]
    assert len(defaults)==20 and defaults["D5"]=="Pending"
    assert validate_section("12_Document_Checklist",defaults,complete=True)==defaults
    with pytest.raises(ValueError):validate_section("12_Document_Checklist",{},complete=True)


def test_missing_inputs_do_not_turn_into_zero_or_template_constants():
    for sid in SECTION_IDS:
        result=calculate_section(sid,{})
        assert all(v is None or v=="Requires applicable code verification" for v in result.values())
    assert calculate_section("1_Project_Site",{"D39":1000})["D41"] is None
    assert calculate_section("1_Project_Site",{"D39":1000,"D40":0})["D41"]==1000


def test_geometry_and_facade_results():
    project={"D39":1200,"D40":200,"D42":900,"D47":500}
    result=calculate_section("1_Project_Site",project)
    assert result["D41"]==1400 and result["D43"]==300 and result["D44"]==.75
    facade={"C5":200,"D5":40,"L5":.4,"P5":.8,"D13":20}
    result=calculate_section("5_Fenestration",facade,{"1_Project_Site":{"cells":project}})
    assert result["E5"]==.2 and result["Q5"]==.32 and result["E20"]==.04
    assert result["C14"] is None
    assert calculate_section("5_Fenestration",{"L5":.4})["Q5"] is None


def test_construction_layer_and_assembly_use_actual_entered_resistances():
    data={"A5":"W1","F5":200,"G5":.16,"A6":"W1","F6":12,"G6":.48,
          "A44":"W1","D44":.17,"G44":.8}
    result=calculate_section("4_Envelope_Opaque",data)
    assert result["J5"]==1.25 and result["C44"]==1.275
    assert result["E44"]==1.445 and result["F44"]==pytest.approx(1/1.445)
    assert result["H44"]=="Yes — entered limit only"
    assert calculate_section("4_Envelope_Opaque",{"A44":"W1","D44":.17})["F44"] is None


def test_lighting_repeated_fixture_types_do_not_double_count_zone_area():
    data={"A5":"L1","B5":"Office East","D5":100,"G5":20,"H5":20,
          "A6":"L1","B6":"Office East","D6":100,"G6":10,"H6":10}
    result=calculate_section("8_Lighting",data)
    assert result["E57"]==100 and result["E58"]==.5 and result["E59"]==5
    assert calculate_section("8_Lighting",{**data,"D6":120})["E57"] is None
    assert calculate_section("8_Lighting",{**data,"B6":""})["E59"] is None


def test_equipment_calculations_include_quantity_and_unknown_pf():
    data={"C56":7.5,"D56":2,"F56":6,"D26":480,"B26":1000}
    result=calculate_section("9_Electrical_Assets",data)
    assert result["G56"]==90 and result["E26"] is None
    assert calculate_section("9_Electrical_Assets",{**data,"O26":.8})["E26"]==.6
    plug=calculate_section("10_Plug_Process",{"C6":65,"D6":140,"F6":.7,"G6":9})
    assert plug["E6"]==9.1 and plug["H6"]==57.33


def test_renewable_yield_not_calculated_for_storage_capacity():
    base={"C36":150,"G36":210000}
    assert calculate_section("9_Electrical_Assets",{**base,"B36":"BESS"})["H36"] is None
    assert calculate_section("9_Electrical_Assets",{**base,"B36":"Rooftop PV"})["H36"]==1400


def test_energy_total_requires_known_solar_and_generator_inputs():
    assert calculate_section("11_Energy_Bills",{"C5":1000,"F5":8000})["J5"] is None
    out=calculate_section("11_Energy_Bills",{"C5":1000,"F5":8000,"G5":0,"I5":0})
    assert out["J5"]==1000 and out["K5"]==8 and out["J17"] is None


def test_confirmed_bill_values_cannot_be_overridden_in_supplemental_form():
    section=schema_section("11_Energy_Bills")
    for col in "CDEF":
        assert section["cells"][col+"5"]["bill_derived"] is True
        with pytest.raises(ValueError,match="monthly bill"):
            validate_section("11_Energy_Bills",{col+"5":100})
    assert validate_section("11_Energy_Bills",{"B5":31,"G5":0,"I5":0})=={"B5":31,"G5":0,"I5":0}


def test_summary_revalidates_false_completion_flags():
    summary=section_summary({"1_Project_Site":{"cells":{"D6":"Only a name"},"complete":True}})
    assert summary[0]["complete"] is False and summary[0]["status"]=="in_progress"
    summary=section_summary({"7_HVAC":{"cells":{},"complete":True,"not_applicable":True,
                                       "notes":"No mechanical HVAC equipment installed."}})
    assert next(s for s in summary if s["id"]=="7_HVAC")["status"]=="not_applicable"
