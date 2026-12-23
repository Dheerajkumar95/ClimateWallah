from workspace import rollup_energy, supply_volts


def test_voltage_requires_unambiguous_units():
    assert supply_volts(" 230 V ") == 230
    assert supply_volts("0.415 kV") == 415
    assert supply_volts("11KV") == 11000
    for value in (None, 11, "11", "230/415 V", "HT", "nan V", "0 V", "12 kVA"):
        assert supply_volts(value) is None


def test_confirmed_voltage_range_and_missing_month():
    months = ["2026-04", "2026-05"]
    audits = [{"id": str(i), "client_id": "u", "expected": months} for i in range(4)]
    bills = [
        {"audit_id": str(i), "confirmed": i != 3, "month": months[0], "sha256": digest,
         "data": {"month": months[0], "supply_voltage": volts, "kwh": 0}}
        for i, (digest, volts) in enumerate([("a","230 V"), ("b","11 kV"), ("a","230 V"), ("c","33 kV")])
    ]
    _, (april, may), _ = rollup_energy(audits, bills, months, "client")
    assert (april["voltage_min"], april["voltage_max"], april["voltage_records"]) == (230, 11000, 2)
    assert april["kwh"] == 0 and may["kwh"] is None
    assert "voltage_min" not in may
