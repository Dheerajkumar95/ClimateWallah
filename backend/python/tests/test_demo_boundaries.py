"""External integrations stay unavailable to demo accounts; live flows remain intact."""
import asyncio
import io
import os
from pathlib import Path
import sys
import types
from unittest.mock import AsyncMock

import pytest
from fastapi import HTTPException, UploadFile
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
os.environ.setdefault("MONGO_URL", "mongodb://127.0.0.1:27017")
os.environ.setdefault("DB_NAME", "cw_ci_demo_boundary_unit")
os.environ.setdefault("JWT_SECRET", "isolated-demo-boundary-unit-test-secret")
os.environ.setdefault("EMAIL_ENABLED", "false")

from demo_guard import DEMO_BATCH_ID, demo_review_waiver, require_same_demo_scope

TAGS = {"is_demo": True, "demo_batch_id": DEMO_BATCH_ID}
DEMO_USER = {"id": "client-demo", "role": "client", "email": "client1@gmail.com", **TAGS}


@pytest.mark.parametrize("account_patch,project_patch", [
    ({"is_demo": False}, {}),
    ({"demo_batch_id": "other-batch"}, {}),
    ({"role": "reviewer"}, {}),
    ({}, {"is_demo": False}),
    ({}, {"demo_batch_id": "other-batch"}),
    ({}, {"client_id": "another-client"}),
    ({}, {"review_payment": {"status": "demo_waived", "provider": "razorpay", "amount_paise": 0}}),
    ({}, {"review_payment": {"status": "demo_waived", "provider": "demonstration", "amount_paise": 1}}),
])
def test_review_waiver_requires_explicit_matching_demo_ownership(account_patch, project_patch):
    project = {"client_id": "client-demo", **TAGS, "review_payment": {"status": "demo_waived", "provider": "demonstration", "amount_paise": 0}}
    assert demo_review_waiver(DEMO_USER, project)
    assert not demo_review_waiver({**DEMO_USER, **account_patch}, {**project, **project_patch})


def test_demo_credentials_cannot_be_assigned_live_work():
    require_same_demo_scope({"id": "live-project"}, {"id": "live-reviewer", "email": "real@example.com"})
    require_same_demo_scope(TAGS, {**TAGS, "email": "reviewer1@gmail.com"})
    for record, assignee in (({}, TAGS), (TAGS, {}), (TAGS, {**TAGS, "demo_batch_id": "other"})):
        with pytest.raises(HTTPException) as error:
            require_same_demo_scope(record, assignee)
        assert error.value.status_code == 409


@pytest.mark.parametrize("demo_source", ["account", "audit"])
def test_demo_bill_extraction_never_calls_provider(monkeypatch, demo_source):
    from app.energy import routes
    audit = {"id": "audit", "expected": ["2026-01"], **(TAGS if demo_source == "audit" else {})}
    user = DEMO_USER if demo_source == "account" else {"id": "real", "role": "client"}
    from app.energy import team_access
    monkeypatch.setattr(team_access, "scoped", AsyncMock(return_value=audit))
    monkeypatch.setattr(routes, "db", types.SimpleNamespace(energy_bills=types.SimpleNamespace(find_one=AsyncMock(return_value=None))))
    extractor = AsyncMock()
    monkeypatch.setattr(routes, "extract_pdf", extractor)
    with pytest.raises(HTTPException) as error:
        asyncio.run(routes.upload("audit", month="2026-01", consent=True, file=UploadFile(filename="bill.pdf", file=io.BytesIO(b"%PDF-1.4 sample")), u=user))
    assert error.value.status_code == 403
    extractor.assert_not_awaited()


@pytest.mark.parametrize("demo_source", ["account", "audit"])
def test_demo_label_scan_never_calls_provider(monkeypatch, demo_source):
    from app.energy import advanced, ai_config
    monkeypatch.setattr(advanced, "access", AsyncMock(return_value={"id": "a", **(TAGS if demo_source == "audit" else {})}))
    provider = AsyncMock()
    monkeypatch.setattr(ai_config, "generate_json", provider)
    user = DEMO_USER if demo_source == "account" else {"id": "real", "role": "client"}
    with pytest.raises(HTTPException) as error:
        asyncio.run(advanced.scan_asset("a", file=UploadFile(filename="label.png", file=io.BytesIO(b"not-read")), consent=True, u=user))
    assert error.value.status_code == 403
    provider.assert_not_awaited()


def test_live_label_scan_still_uses_configured_provider(monkeypatch):
    from app.energy import advanced, ai_config
    monkeypatch.setattr(advanced, "access", AsyncMock(return_value={"id": "live-audit"}))
    provider = AsyncMock(return_value={"equipment": "Air conditioner", "stars": 4})
    monkeypatch.setattr(ai_config, "generate_json", provider)
    raw = io.BytesIO()
    Image.new("RGB", (10, 10), "white").save(raw, "PNG")
    response = asyncio.run(advanced.scan_asset("live-audit", file=UploadFile(filename="label.png", file=io.BytesIO(raw.getvalue())), consent=True, u={"id": "real", "role": "client"}))
    assert response["data"]["stars"] == 4 and response["status"] == "unconfirmed_draft"
    provider.assert_awaited_once()


@pytest.mark.parametrize("demo_source", ["account", "project"])
def test_demo_payment_orders_never_reach_gateway(monkeypatch, demo_source):
    import marketplace
    owner = DEMO_USER if demo_source == "account" else {"id": "live", "email": "real@example.com"}
    project = {"id": "project", **(TAGS if demo_source == "project" else {})}
    monkeypatch.setattr(marketplace, "db", types.SimpleNamespace(users=types.SimpleNamespace(find_one=AsyncMock(return_value=owner)), certification_projects=types.SimpleNamespace(find_one=AsyncMock(return_value=project))))
    gateway = AsyncMock()
    settings = AsyncMock()
    monkeypatch.setattr(marketplace, "create_order", gateway)
    monkeypatch.setattr(marketplace, "payment_settings", settings)
    with pytest.raises(HTTPException) as error:
        asyncio.run(marketplace._make_payment_order("client_review_fee", owner["id"], {"total_paise": 59000}, "project"))
    assert error.value.status_code == 403
    gateway.assert_not_awaited()
    settings.assert_not_awaited()


def test_live_payment_keeps_existing_order_flow(monkeypatch):
    import marketplace
    monkeypatch.setattr(marketplace, "billing_settings", AsyncMock(return_value={"paid_mode": True}))
    insert = AsyncMock()
    monkeypatch.setattr(marketplace, "db", types.SimpleNamespace(
        users=types.SimpleNamespace(find_one=AsyncMock(return_value={"id": "live", "email": "real@example.com"})),
        certification_projects=types.SimpleNamespace(find_one=AsyncMock(return_value={"id": "project", "client_id": "live"})),
        payment_orders=types.SimpleNamespace(find_one=AsyncMock(return_value=None), insert_one=insert),
    ))
    credentials = {"key_id": "test-key", "key_secret": "test-secret"}
    monkeypatch.setattr(marketplace, "payment_settings", AsyncMock(return_value={"razorpay_enabled": True, "credentials": credentials}))
    monkeypatch.setattr(marketplace, "razorpay_configured", lambda value: value == credentials)
    monkeypatch.setattr(marketplace, "public_key", lambda value: value["key_id"])
    gateway = AsyncMock(return_value={"id": "order-live-test"})
    monkeypatch.setattr(marketplace, "create_order", gateway)
    result = asyncio.run(marketplace._make_payment_order("client_review_fee", "live", {"total_paise": 59000}, "project"))
    assert result["provider"] == "razorpay" and result["order_id"] == "order-live-test" and result["amount"] == 59000
    gateway.assert_awaited_once()
    assert gateway.call_args.args[0] == 59000
    assert insert.call_args.args[0]["owner_id"] == "live" and insert.call_args.args[0]["status"] == "created"


@pytest.mark.parametrize("paid,demo,expected", [(False, False, 402), (True, False, 200), (False, True, 200)])
def test_live_submission_requires_payment_and_only_seeded_demo_gets_waiver(monkeypatch, paid, demo, expected):
    import portal
    monkeypatch.setattr(portal, "billing_settings", AsyncMock(return_value={"paid_mode": True}))
    user = DEMO_USER if demo else {"id": "live", "role": "client", "email": "real@example.com"}
    project = {"id": "p", "client_id": user["id"], "status": "draft", "version": 0, "responses": {},
               **(TAGS if demo else {}), "review_payment": {"status": "paid" if paid else "demo_waived", "provider": "demonstration" if demo else "razorpay", "amount_paise": 0 if demo else 59000}}
    monkeypatch.setattr(portal, "_get_owned_project", AsyncMock(return_value=project))
    monkeypatch.setattr(portal, "score_project", lambda value: {"mandatory_ok": True})
    update = AsyncMock()
    monkeypatch.setattr(portal, "db", types.SimpleNamespace(certification_projects=types.SimpleNamespace(update_one=update)))
    monkeypatch.setattr(portal, "_add_timeline", AsyncMock())
    if expected == 402:
        with pytest.raises(HTTPException) as error:
            asyncio.run(portal.submit_client_project("p", user))
        assert error.value.status_code == expected
        update.assert_not_awaited()
    else:
        assert asyncio.run(portal.submit_client_project("p", user))["submitted"]
        update.assert_awaited_once()


def test_demo_finalization_cannot_create_certificates_or_earnings(monkeypatch):
    import portal
    mutation = AsyncMock()
    monkeypatch.setattr(portal, "db", types.SimpleNamespace(certification_projects=types.SimpleNamespace(find_one=AsyncMock(return_value={"id": "p", **TAGS}), update_one=mutation)))
    with pytest.raises(HTTPException) as error:
        asyncio.run(portal.admin_finalize_project("p", portal.FinalizeInput(decision="rejected"), {"id": "admin", "role": "admin"}))
    assert error.value.status_code == 403
    mutation.assert_not_awaited()
