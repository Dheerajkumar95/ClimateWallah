"""Financial-period, safe-profile and private workspace regression checks."""
import asyncio
import importlib.util
import io
import sys
import types
from pathlib import Path
from unittest.mock import AsyncMock, patch

import pytest
from fastapi import HTTPException
from PIL import Image, PngImagePlugin
from pydantic import ValidationError

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))


@pytest.fixture
def workspace():
    fake_db = types.SimpleNamespace()
    fake_auth = types.SimpleNamespace(require_role=lambda *roles: lambda: None, require_role_write=lambda *roles: lambda: None)
    spec = importlib.util.spec_from_file_location("workspace_unit_isolated", ROOT / "workspace.py")
    module = importlib.util.module_from_spec(spec)
    with patch.dict(sys.modules, {"database": types.SimpleNamespace(db=fake_db), "portal_auth": fake_auth}):
        spec.loader.exec_module(module)
    return module


def test_financial_year_follows_consumption_month(workspace):
    months = workspace.period_months(2025, "financial")
    assert months[0] == "2025-04" and months[-1] == "2026-03"
    assert workspace.year_for_month("2026-03", "financial") == 2025
    assert workspace.year_for_month("2026-04", "financial") == 2026
    assert workspace.project_year({"created_at": "2026-03-19T12:00:00+00:00"}, "financial") == 2025
    assert workspace.project_year({"reporting_year": 2024, "created_at": "2026-11-29"}, "calendar") == 2024


def test_profile_cannot_return_or_update_identity_and_secrets(workspace):
    profile = workspace.profile_view({
        "id": "u", "role": "client", "name": "Client", "email": "client@example.com",
        "password_hash": "secret", "payout_profile": {"encrypted": "secret"}, "reset_token": "secret",
        "company": "Existing company", "avatar_version": "safe-version",
    })
    assert profile["organization"] == "Existing company"
    assert profile["avatar_url"] == "/api/workspace/profile/avatar?version=safe-version"
    assert not {"password_hash", "payout_profile", "reset_token"}.intersection(profile)
    for field in ("email", "role", "password_hash", "auditor_status", "public_id", "avatar_url"):
        with pytest.raises(ValidationError):
            workspace.ProfileUpdate(**{field: "admin"})
    assert workspace.ProfileUpdate(name="  Asha Mehta  ").name == "Asha Mehta"
    assert workspace.ProfileUpdate().model_dump(exclude_unset=True) == {}
    with pytest.raises(ValidationError):
        workspace.ProfileUpdate(name="   ")


def test_avatar_reencoded_without_metadata(workspace):
    source = Image.new("RGB", (600, 300), "#047857")
    metadata = PngImagePlugin.PngInfo()
    metadata.add_text("Location", "Private GPS position")
    raw = io.BytesIO()
    source.save(raw, format="PNG", pnginfo=metadata)
    converted = Image.open(io.BytesIO(workspace.normalize_avatar(raw.getvalue())))
    assert converted.format == "PNG" and converted.size == (256, 128)
    assert "Location" not in converted.info
    with pytest.raises(ValueError):
        workspace.normalize_avatar(b'<svg xmlns="http://www.w3.org/2000/svg"><script /></svg>')


@pytest.mark.parametrize("href", ["https://evil.example", "//evil.example", "/portal\\evil", "/admin/settings", "javascript:alert(1)"])
def test_notification_links_stay_within_role(workspace, href):
    assert workspace.safe_href(href, "client") is None


def test_notification_ownership_filter_and_missing_returns_404(workspace):
    update = AsyncMock(return_value=types.SimpleNamespace(matched_count=0))
    workspace.db.notifications = types.SimpleNamespace(update_one=update)
    with pytest.raises(HTTPException) as error:
        asyncio.run(workspace.read_notification("other-notice", {"id": "client-1", "role": "client"}))
    assert error.value.status_code == 404
    assert update.call_args.args[0] == {"id": "other-notice", "user_id": "client-1"}


def test_empty_unconfirmed_and_mismatched_bills_stay_unknown(workspace):
    audits = [{"id": "a", "name": "Building", "expected": ["2022-01", "2022-02", "2022-03"], "client_id": "c"}]
    bills = [
        {"audit_id": "a", "month": "2022-01", "confirmed": False, "data": {"month": "2022-01", "kwh": 100}},
        {"audit_id": "a", "month": "2022-02", "confirmed": True, "data": {"month": "2026-02", "kwh": 900}},
    ]
    rows, monthly, _ = workspace.rollup_energy(audits, bills, ["2022-01", "2022-02", "2022-03"], "client")
    assert rows[0]["confirmed_bills"] == 0
    assert rows[0]["uploaded_bills"] == 2 and rows[0]["missing_months"] == ["2022-03"]
    assert all(m["kwh"] is None for m in monthly)


def test_known_zero_is_valid_and_duplicate_evidence_counted_once(workspace):
    audits = [{"id": aid, "expected": ["2025-01", "2025-02"], "client_id": "c"} for aid in ("a", "b")]
    bills = [{"audit_id": aid, "month": "2025-01", "sha256": "same-physical-bill", "confirmed": True, "data": {"month": "2025-01", "kwh": 0, "payable": 500}} for aid in ("a", "b")]
    rows, monthly, quality = workspace.rollup_energy(audits, bills, ["2025-01", "2025-02"], "client")
    assert monthly[0]["kwh"] == 0 and monthly[0]["payable"] == 500
    assert monthly[0]["confirmed"] == 2 and monthly[1]["kwh"] is None
    assert quality["duplicate_bills_excluded"] == 1
    assert all(row["href"].startswith("/portal/energy?audit=") for row in rows)


def test_mixed_account_audit_excluded_from_portfolio_totals(workspace):
    audit = {"id": "a", "expected": ["2025-01", "2025-02"], "client_id": "c"}
    bills = [{"audit_id": "a", "month": month, "confirmed": True, "data": {"month": month, "account": account, "kwh": 100, "payable": 500}} for month, account in (("2025-01", "A"), ("2025-02", "B"))]
    _, monthly, quality = workspace.rollup_energy([audit], bills, ["2025-01", "2025-02"], "client")
    assert all(month["kwh"] is None for month in monthly)
    assert quality["mixed_account_audits_excluded"] == 1


def test_voltage_requires_unambiguous_units(workspace):
    assert workspace.supply_volts(" 230 V ") == 230
    assert workspace.supply_volts("0.415 kV") == 415
    assert workspace.supply_volts("11KV") == 11000
    for value in (None, 11, "11", "230/415 V", "HT", "nan V", "0 V", "12 kVA"):
        assert workspace.supply_volts(value) is None


def test_confirmed_voltage_range_and_missing_month(workspace):
    months = ["2026-04", "2026-05"]
    audits = [{"id": str(i), "client_id": "u", "expected": months} for i in range(4)]
    bills = [
        {"audit_id": str(i), "confirmed": i != 3, "month": months[0], "sha256": digest,
         "data": {"month": months[0], "supply_voltage": volts, "kwh": 0}}
        for i, (digest, volts) in enumerate([("a","230 V"), ("b","11 kV"), ("a","230 V"), ("c","33 kV")])
    ]
    _, (april, may), _ = workspace.rollup_energy(audits, bills, months, "client")
    assert (april["voltage_min"], april["voltage_max"], april["voltage_records"]) == (230, 11000, 2)
    assert april["kwh"] == 0 and may["kwh"] is None
    assert "voltage_min" not in may


def test_dashboard_card_preferences(workspace):
    model = workspace.DashboardPreferences
    for role, keys in workspace.DASHBOARD_CARDS.items():
        assert model(order=list(keys), hidden=[keys[0]]).for_role(role)["hidden"] == [keys[0]]
        with pytest.raises(HTTPException):
            model(order=[keys[0],keys[0]]).for_role(role)
    with pytest.raises(HTTPException):
        model(hidden=["leads"]).for_role("client")
    with pytest.raises(ValidationError):
        model.model_validate({"role":"admin"})
    with pytest.raises(ValidationError):
        model(density="invalid")
    assert workspace.dashboard_preferences({"dashboard_preferences":{"hidden":["reports"]}}, "client") == model().model_dump()


def test_operations_periods_and_scope():
    from datetime import date
    from app.services.admin_overview import allowed, periods
    user = {"delegated":True,"permissions":{"energy":"view","people":"manage"}}
    assert allowed(user,"energy") and allowed(user,"people")
    assert not allowed(user,"billing") and not allowed(user,"certification")
    days = periods(date(2026,1,1),"12m")
    assert len(days)==24 and days[0]==date(2024,2,1) and days[-1]==date(2026,1,1)
    assert len(periods(date(2024,3,1),"7"))==14
