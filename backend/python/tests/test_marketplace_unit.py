"""Fast, database-free checks for marketplace business rules."""
import hashlib
import hmac
import os
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest
from fastapi import HTTPException


os.environ.setdefault("MONGO_URL", "mongodb://127.0.0.1:27017")
os.environ.setdefault("DB_NAME", "climatewallah_test")
os.environ.setdefault("JWT_SECRET", "unit-test-secret-that-is-not-used-in-production")
os.environ.setdefault("COOKIE_SECURE", "false")
os.environ.setdefault("EMAIL_ENABLED", "false")
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.services.pricing_service import area_in_sqft  # noqa: E402
from app.services import razorpay_service  # noqa: E402
from app.services.storage import safe_content_type  # noqa: E402
from marketplace import CertificationTypeInput, _strong, _subscription_state, _validate_template  # noqa: E402


def test_area_conversion_and_unit_selection():
    assert area_in_sqft({"target_area": 100, "target_unit": "sq.m"}) == 1076
    assert area_in_sqft({"target_area": 125000, "target_unit": "sq.ft"}) == 125000
    assert area_in_sqft({"built_up_area": -5, "built_up_unit": "sq.ft"}) == 0
    assert area_in_sqft({
        "target_area": "0",
        "target_unit": "sq.m",
        "built_up_area": 500,
        "built_up_unit": "sq.ft",
    }) == 500


def test_password_policy():
    assert _strong("Climate9Wallah") == "Climate9Wallah"
    with pytest.raises(ValueError):
        _strong("alllowercase")
    with pytest.raises(ValueError):
        _strong("NoNumberHere")


def test_subscription_states():
    assert _subscription_state({"requires_subscription": False})["grandfathered"] is True
    assert _subscription_state({"requires_subscription": True})["status"] == "not_started"

    active = _subscription_state({
        "requires_subscription": True,
        "subscription": {
            "status": "active",
            "ends_at": (datetime.now(timezone.utc) + timedelta(days=5)).isoformat(),
        },
    })
    assert active["active"] is True
    assert 5 <= active["days_remaining"] <= 6

    expired = _subscription_state({
        "requires_subscription": True,
        "subscription": {
            "status": "active",
            "ends_at": (datetime.now(timezone.utc) - timedelta(minutes=1)).isoformat(),
        },
    })
    assert expired["active"] is False
    assert expired["status"] == "expired"


def test_razorpay_checkout_signature(monkeypatch):
    monkeypatch.setenv("RAZORPAY_KEY_SECRET", "checkout-secret")
    expected = hmac.new(
        b"checkout-secret",
        b"order_123|pay_456",
        hashlib.sha256,
    ).hexdigest()
    assert razorpay_service.verify_checkout_signature("order_123", "pay_456", expected)
    assert not razorpay_service.verify_checkout_signature("order_123", "pay_456", "bad-signature")


def test_checklist_requires_unique_criterion_ids():
    valid = {
        "name": "IGBC Residential",
        "categories": [{
            "id": "water",
            "name": "Water Conservation",
            "criteria": [
                {"id": "wc-mr-1", "name": "Rainwater harvesting"},
                {"id": "wc-cr-1", "name": "Water metering"},
            ],
        }],
    }
    _validate_template(valid)

    duplicate = {
        "name": "Broken checklist",
        "categories": [{
            "id": "section",
            "name": "Section",
            "criteria": [
                {"id": "same", "name": "One"},
                {"id": "same", "name": "Two"},
            ],
        }],
    }
    with pytest.raises(HTTPException) as exc:
        _validate_template(duplicate)
    assert exc.value.status_code == 400


def test_certification_price_multiplier_must_be_positive():
    assert CertificationTypeInput(code="IGBC", name="IGBC", price_multiplier=1.25).price_multiplier == 1.25
    with pytest.raises(ValueError):
        CertificationTypeInput(code="BAD", name="Bad", price_multiplier=0)


def test_checklist_rejects_missing_category_id_and_negative_points():
    missing_id = {"name": "Template", "categories": [{"name": "Section", "criteria": []}]}
    with pytest.raises(HTTPException):
        _validate_template(missing_id)

    negative = {
        "name": "Template",
        "categories": [{
            "id": "section",
            "name": "Section",
            "max_points": {"owner": -1},
            "criteria": [],
        }],
    }
    with pytest.raises(HTTPException):
        _validate_template(negative)


def test_checklist_rejects_invalid_numbers_and_empty_sections():
    with pytest.raises(HTTPException):
        _validate_template({"name": "Empty", "categories": []})

    invalid = {
        "name": "Template",
        "categories": [{
            "id": "water",
            "name": "Water",
            "max_points": {"owner": "not-a-number"},
            "criteria": [{"id": "wc-1", "name": "Metering"}],
        }],
    }
    with pytest.raises(HTTPException):
        _validate_template(invalid)


def test_upload_content_type_is_derived_from_extension():
    assert safe_content_type("evidence/photo.png", "text/html") == "image/png"
    assert safe_content_type("report.pdf", "text/html") == "application/pdf"
    assert safe_content_type("unknown.bin", "text/html") == "application/octet-stream"


def test_session_csrf_recovery_and_enforcement():
    import asyncio
    from fastapi import Request, Response
    from portal import session_csrf
    from auth import verify_csrf

    async def exercise():
        response = Response()
        request = Request({"type": "http", "method": "GET", "headers": []})
        token = (await session_csrf(request, response, {"id": "test"}))["csrf_token"]
        assert "no-store" in response.headers["cache-control"]
        assert "csrf_token=" + token in response.headers["set-cookie"]
        cookie = (b"cookie", ("csrf_token=" + token).encode())
        for value in [b"", b"wrong", token.encode()]:
            write = Request({"type": "http", "method": "POST",
                             "headers": [cookie, (b"x-csrf-token", value)]})
            if value == token.encode():
                await verify_csrf(write)
            else:
                with pytest.raises(HTTPException) as rejected:
                    await verify_csrf(write)
                assert rejected.value.status_code == 403
    asyncio.run(exercise())


def test_delegation_boundaries():
    from app.services.access import enforce, root
    from fastapi import Request
    account = {"delegated":True, "login_id":"admin","permissions":{"energy":"view","billing":"manage"}}
    assert not root(account)
    def check(path, method):
        enforce(Request({"type":"http","path":path,"method":method,"headers":[],"query_string":b""}), account)
    check("/api/energy/audits","GET")
    check("/api/admin/portal/payment-settings","PUT")
    for path, method in [("/api/energy/audits","POST"), ("/api/access/admins","GET"),
                         ("/api/admin/portal/assign","POST"),("/api/admin/settings","PUT")]:
        with pytest.raises(HTTPException) as exc:
            check(path,method)
        assert exc.value.status_code == 403


def test_collaboration_scope_and_lock():
    from app.api.collaboration import access, edit_allowed
    project = {"status":"draft","client_id":"owner","members":[{"id":"a","level":"editor","accepted":False}]}
    user = {"role":"client","id":"a"}
    assert access(project,user) is None
    project["members"][0]["accepted"] = True
    assert edit_allowed(project,access(project,user))
    assert not edit_allowed(project,"viewer")
    project.update(status="under_review",reviewer_id="r")
    assert access(project,{"role":"reviewer","id":"stranger"}) is None
    assert not edit_allowed(project,"reviewer")
    project.update(assisted=True)
    assert edit_allowed(project,"reviewer")
    project.update(status="forwarded")
    assert not any(edit_allowed(project,level) for level in ["editor","owner","reviewer"])
    project["members"]=[]
    assert access(project,user) is None


def test_plan_modes(monkeypatch):
    import asyncio
    import marketplace
    from unittest.mock import AsyncMock
    from app.services.plans import paid
    assert paid({}) and not paid({"paid_mode":False})
    reviewer={"role":"reviewer","reviewer_status":"approved","requires_subscription":True}
    monkeypatch.setattr(marketplace,"billing_settings",AsyncMock(return_value={"paid_mode":False}))
    assert asyncio.run(marketplace.reviewer_is_eligible(reviewer))[0]
    assert not asyncio.run(marketplace.reviewer_is_eligible({**reviewer,"reviewer_status":"pending"}))[0]
    monkeypatch.setattr(marketplace,"billing_settings",AsyncMock(return_value={"paid_mode":True}))
    assert not asyncio.run(marketplace.reviewer_is_eligible(reviewer))[0]


def test_portfolio_batches_people(monkeypatch):
    import asyncio
    import portal
    from types import SimpleNamespace
    from unittest.mock import Mock

    async def people():
        yield {"id":"owner","name":"Client","organization":"Test"}
        yield {"id":"reviewer","name":"Reviewer","organization":"Private"}

    find=Mock(return_value=people())
    monkeypatch.setattr(portal,"db",SimpleNamespace(users=SimpleNamespace(find=find)))
    monkeypatch.setattr(portal,"_project_summary",lambda p:{"id":p["id"]})
    docs=[{"id":str(n),"client_id":"owner","reviewer_id":"reviewer"} for n in range(1000)]
    rows=asyncio.run(portal._project_rows(docs,True))
    assert len(rows)==1000 and find.call_count==1
    assert rows[0]["client"]["organization"]=="Test"
    assert rows[-1]["reviewer"]=={"name":"Reviewer"}


def test_sensitive_actions_can_be_withheld_independently():
    from app.services.access import enforce, ACTIONS, action_for
    from fastapi import Request
    paths=["/api/admin/portal/assign","/api/admin/portal/projects/id/finalize",
           "/api/collaboration/project/award/upload","/api/admin/portal/checklists/IGBC/Commercial/publish",
           "/api/admin/portal/payouts/id","/api/admin/portal/payment-settings",
           "/api/admin/portal/reviewers/id/password","/api/energy/audits/id/assign"]
    assert {action_for(path) for path in paths}==set(ACTIONS)
    for path in paths:
        request=Request({"type":"http","path":path,"method":"POST","headers":[],"query_string":b""})
        account={"delegated":True,"permissions":{ACTIONS[action_for(path)]:"manage"}}
        enforce(request,account)
        account["blocked_actions"]=[action_for(path)]
        with pytest.raises(HTTPException) as denied:
            enforce(request,account)
        assert denied.value.status_code==403


@pytest.mark.parametrize("kind", ["client_review_fee", "reviewer_monthly_plan", "auditor_monthly_plan"])
def test_free_mode_blocks_all_orders(monkeypatch, kind):
    import asyncio
    import marketplace as api
    from unittest.mock import AsyncMock
    monkeypatch.setattr(api, "_assert_live_payment", AsyncMock())
    monkeypatch.setattr(api, "billing_settings", AsyncMock(return_value={"paid_mode": False}))
    create = AsyncMock()
    monkeypatch.setattr(api, "create_order", create)
    with pytest.raises(HTTPException) as error:
        asyncio.run(api._make_payment_order(kind, "owner", {"total_paise": 100}))
    assert error.value.status_code == 409
    create.assert_not_awaited()


def test_manual_routes_and_pricing_bypass_removed():
    import asyncio
    import marketplace as api
    with pytest.raises(ValueError):
        api.PaymentOrderInput(method="qr")
    with pytest.raises(ValueError):
        api.PaymentGatewaySettingsInput(mode="test", revision=0, qr_enabled=True)
    assert not any("/qr-" in route.path for route in api.marketplace.routes)
    with pytest.raises(HTTPException) as error:
        asyncio.run(api.put_billing_settings({"paid_mode": True}, {}))
    assert error.value.status_code == 400


def test_live_activation_and_stale_settings(monkeypatch):
    import asyncio
    from unittest.mock import AsyncMock
    from types import SimpleNamespace
    from app.services import payment_settings as service
    from app.services.pricing_service import billing_settings
    from app.services import pricing_service

    row = {"paid_mode": False}
    async def read(query, projection=None):
        if query["id"] != "billing":
            return None
        return {k: v for k, v in row.items() if projection.get(k) != 0}
    async def write(query, update):
        assert query["gateway.revision"] == {"$exists": False}
        row.update(update["$set"])
        return SimpleNamespace(matched_count=1)
    fake = SimpleNamespace(marketplace_settings=SimpleNamespace(find_one=read, update_one=write))
    monkeypatch.setattr(service, "db", fake)
    monkeypatch.setattr(pricing_service, "db", fake)
    probe = AsyncMock(return_value=True)
    monkeypatch.setattr(service, "test_connection", probe)
    payload = dict(mode="live", revision=0, key_id="rzp_test_fake", key_secret="private-example",
                   payment_webhook_secret="hook-example", updated_at="now")
    for confirm in (False, True):
        with pytest.raises(HTTPException):
            asyncio.run(service.save_payment_settings(dict(payload, confirm_live=confirm)))
    probe.assert_not_awaited()
    payload.update(key_id="rzp_live_example", confirm_live=True)
    probe.side_effect = RuntimeError("provider failure")
    with pytest.raises(HTTPException):
        asyncio.run(service.save_payment_settings(payload))
    assert not row["paid_mode"]
    probe.side_effect = None
    result = asyncio.run(service.save_payment_settings(payload))
    assert result["razorpay_enabled"] and result["revision"] == 1
    assert asyncio.run(billing_settings()) == {"paid_mode": True}
    assert "private-example" not in str(result) + str(row)
    with pytest.raises(HTTPException) as stale:
        asyncio.run(service.save_payment_settings(payload))
    assert stale.value.status_code == 409


@pytest.mark.parametrize("change", [{}, {"amount": 99}, {"currency": "USD"}, {"status": "authorized"},
                                    {"order_id": "other"}, {"id": "pay_wrong"}])
def test_capture_validation(monkeypatch, change):
    import asyncio
    from unittest.mock import AsyncMock
    order = dict(razorpay_order_id="order_1", amount_paise=100, currency="INR")
    response = dict(id="pay_123", order_id="order_1", amount=100, currency="INR", status="captured")
    monkeypatch.setattr(razorpay_service, "_request", AsyncMock(return_value={**response, **change}))
    check = razorpay_service.confirm_capture(order, "pay_123", {})
    if change:
        with pytest.raises(HTTPException):
            asyncio.run(check)
    else:
        asyncio.run(check)


@pytest.mark.parametrize("energy,expert,total", [(True, True, 35400), (True, False, 11800),
                                                (False, True, 29500), (False, False, 14750)])
def test_service_prices(monkeypatch, energy, expert, total):
    import asyncio
    from types import SimpleNamespace
    from unittest.mock import AsyncMock
    from app.services import pricing_service as pricing
    certs = SimpleNamespace(find_one=AsyncMock(return_value={"price_multiplier": 1.25}))
    monkeypatch.setattr(pricing, "db", SimpleNamespace(certification_types=certs))
    settings = dict(paid_mode=True, gst_rate=18, energy_standard_paise=10000, energy_expert_paise=30000,
                    area_tiers=[dict(max_sqft=1000, base_paise=10000, expert_paise=20000)])
    project = {"building_info": {"target_area": 1000, "target_unit": "sq.ft"}}
    def price():
        return asyncio.run(pricing.service_quote(project, energy=energy, expert=expert, settings=settings))
    quote = price()
    assert quote["total_paise"] == total
    assert quote["subtotal_paise"] + quote["gst_paise"] == total
    project["review_payment"] = {"status": "paid", "quote": quote}
    assert price()["total_paise"] == 0
    assert pricing.covered(project)
    assert pricing.covered(project, True) == expert
    project.clear()
    settings["paid_mode"] = False
    assert price()["total_paise"] == 0


def test_delegates_cannot_change_client_prices():
    import asyncio
    import marketplace
    for key in ("area_tiers", "energy_standard_paise", "energy_expert_paise", "gst_rate"):
        with pytest.raises(HTTPException) as err:
            asyncio.run(marketplace.put_billing_settings({key: 100}, {"delegated": True}))
        assert err.value.status_code == 403


@pytest.mark.parametrize("value", [-100, 1, True, 100.5, "100"])
def test_invalid_energy_rates(value):
    import asyncio
    import marketplace
    with pytest.raises(HTTPException) as err:
        asyncio.run(marketplace.put_billing_settings({"energy_expert_paise": value}, {}))
    assert err.value.status_code == 400


def test_independent_professional_terms_and_legacy_fallback():
    from app.services.pricing_service import professional_quote
    from app.services.plans import requires_plan
    policy = dict(paid_mode=True, reviewer_monthly_plan_paise=29900, reviewer_plan_days=30, gst_rate=18)
    assert professional_quote(policy, "auditor")["total_paise"] == 35282
    policy.update(auditor_plan_days=90, auditor_monthly_plan_paise=50000, auditor_monthly_limit=8)
    audit = professional_quote(policy, "auditor")
    assert (audit["plan_days"], audit["total_paise"], audit["limit"]) == (90, 59000, 8)
    review = professional_quote(policy, "reviewer")
    assert (review["plan_days"], review["total_paise"], review["limit"]) == (30, 35282, 0)
    assert requires_plan({"role": "auditor"}, policy)
    assert not requires_plan({"role":"auditor", "is_demo":True}, policy)
    assert not requires_plan({"role":"auditor"}, {**policy, "auditor_monthly_plan_paise":0})
    assert not requires_plan({"role":"reviewer","requires_subscription":False}, policy)


@pytest.mark.parametrize("field,value", [("monthly_plan_paise", -1), ("monthly_plan_paise", 1),
                                         ("monthly_limit", True), ("monthly_limit", -1),
                                         ("plan_days", 367), ("plan_days", 0), ("plan_days", 1.5)])
def test_super_admin_plan_validation(field, value):
    import asyncio
    import marketplace
    from app.services.pricing_service import validate_plan_changes
    for role in ("reviewer", "auditor"):
        change = {role+"_"+field: value}
        with pytest.raises(ValueError):
            validate_plan_changes(change)
        with pytest.raises(HTTPException) as denied:
            asyncio.run(marketplace.put_billing_settings(change, {"delegated":True}))
        assert denied.value.status_code == 403


@pytest.mark.parametrize("days", [7, 3, 1, 0, 4])
def test_professional_expiry_thresholds(monkeypatch, days):
    import asyncio
    import marketplace
    from types import SimpleNamespace
    from unittest.mock import AsyncMock
    now = datetime(2026, 12, 1, tzinfo=timezone.utc)
    monkeypatch.setattr(marketplace, "_now", lambda: now)
    async def accounts():
        for role in ("auditor","reviewer"):
            yield {"id": role, "role":role, "requires_subscription":True,
                   "subscription":{"status":"active","ends_at":(now+timedelta(days=days)).isoformat()}}
    monkeypatch.setattr(marketplace,"db", SimpleNamespace(users=SimpleNamespace(find=lambda *a: accounts())))
    policy = AsyncMock(return_value={"paid_mode":True})
    monkeypatch.setattr(marketplace, "billing_settings", policy)
    notify = AsyncMock(return_value=True)
    admins = AsyncMock()
    monkeypatch.setattr(marketplace, "_notify", notify)
    monkeypatch.setattr(marketplace, "_notify_admins", admins)
    asyncio.run(marketplace.process_subscription_notifications())
    assert notify.await_count == admins.await_count == (0 if days == 4 else 2)
    if days != 4:
        assert ("expired" if days == 0 else "expiry") in notify.await_args.args[1]
    policy.return_value = {"paid_mode": False}
    notify.reset_mock()
    asyncio.run(marketplace.process_subscription_notifications())
    notify.assert_not_awaited()


def test_earning_rounding_and_approval_permissions():
    from app.services.earnings import amounts
    from marketplace import can_payout, EarningApproval
    assert amounts(25, 18)["gross_paise"] == 30
    assert amounts(12500, 0)["gst_paise"] == 0
    admin = {"delegated": True, "permissions": {"billing": "manage"}}
    assert can_payout(admin)
    assert not can_payout({**admin, "blocked_actions": ["payouts"]})
    assert not can_payout({"delegated": True})
    for value in (True, 0, -1, 1.5, 100000001):
        with pytest.raises(ValueError):
            EarningApproval(base_paise=value)


def test_financial_report_boundaries():
    from datetime import date
    from app.services import finance
    from app.services.access import module_for
    assert module_for("/api/admin/portal/billing-report/export") == "billing"
    view = {"delegated": True, "permissions": {"billing": "view"}}
    assert not finance.permission(view)
    with pytest.raises(HTTPException):
        finance.permission(view, export=True)
    with pytest.raises(HTTPException):
        finance.permission({"delegated": True})
    assert finance.permission({"delegated": True, "permissions":{"billing":"manage"}}, export=True)
    assert finance.midnight(date(2026, 1, 1)) == "2025-12-31T18:30:00+00:00"
    assert finance.safe("  =1+2").startswith("'")
    with pytest.raises(HTTPException):
        finance.filters(start=date(2026, 2, 1), end=date(2026, 1, 1), q="")
