"""Authenticated workspace checks; requires an explicitly isolated MongoDB."""
import asyncio
import io
import os
import secrets
import uuid

import pytest


@pytest.mark.skipif(os.environ.get("RUN_ENERGY_API_SMOKE") != "1", reason="Requires isolated MongoDB")
def test_private_workspace_flow(monkeypatch):
    assert os.environ.get("DB_NAME", "").startswith("cw_ci_"), "Refusing to test a non-CI database"

    async def check():
        import httpx
        from PIL import Image
        from server import app
        from auth import hash_password
        from database import db, create_indexes

        await create_indexes()
        batch = uuid.uuid4().hex
        user_ids = {role: uuid.uuid4().hex for role in ("client", "other", "auditor", "reviewer")}
        password = secrets.token_urlsafe(24)
        for label, user_id in user_ids.items():
            role = "client" if label == "other" else label
            await db.users.insert_one({"id": user_id, "role": role, "name": "Test " + label, "email": f"{label}-{batch}@example.com", "public_id": f"{role.upper()}-{batch}-{label}", "password_hash": hash_password(password), "active": True, "auditor_status": "approved", "payout_profile": {"encrypted": "never-expose"}})
        aid, other_aid, bid, notice_id = (uuid.uuid4().hex for _ in range(4))
        await db.energy_buildings.insert_one({"id": bid, "client_id": user_ids["client"], "name": "Workspace test building", "city": "Pune"})
        await db.energy_audits.insert_many([
            {"id": aid, "client_id": user_ids["client"], "auditor_id": user_ids["auditor"], "building_id": bid, "name": "Historical test", "start": "2022-01", "expected": ["2022-01", "2022-02"], "status": "assigned", "created_at": "2026-11-29T00:00:00+00:00"},
            {"id": other_aid, "client_id": user_ids["other"], "name": "Other tenant", "start": "2022-01", "expected": ["2022-01"], "status": "draft"},
        ])
        await db.energy_bills.insert_one({"id": uuid.uuid4().hex, "audit_id": aid, "month": "2022-01", "confirmed": True, "sha256": batch, "data": {"month": "2022-01", "kwh": 1200, "payable": 9500}})
        await db.notifications.insert_one({"id": notice_id, "key": batch, "user_id": user_ids["client"], "title": "Test notification", "read": False, "created_at": "2026-11-29T00:00:00+00:00"})
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test.local") as client:
            assert (await client.get("/api/workspace/profile")).status_code == 401

            async def login(label):
                client.cookies.clear()
                client.headers.pop("X-CSRF-Token", None)
                result = await client.post("/api/auth/login", json={"identifier": f"{label}-{batch}@example.com", "password": password})
                assert result.status_code == 200, result.text
                client.headers["X-CSRF-Token"] = client.cookies["csrf_token"]

            assert (await client.get("/api/admin/overview")).status_code == 401
            pref_url = "/api/workspace/dashboard/preferences"
            prefs = {"order":["certification","energy"], "hidden":["verified"], "density":"compact"}
            assert (await client.put(pref_url,json=prefs)).status_code == 401
            await login("client")
            assert (await client.get("/api/payments/methods")).json() == {"mode": "test", "razorpay_enabled": False}
            assert (await client.get("/api/admin/portal/payment-settings")).status_code == 403
            assert (await client.post("/api/payments/qr-submit", json={})).status_code == 404
            profile = await client.get("/api/workspace/profile")
            assert "payout_profile" not in profile.json() and "password_hash" not in profile.json()
            assert (await client.get("/api/admin/overview")).status_code == 401
            assert (await client.put(pref_url,json={**prefs,"id":user_ids["other"]})).status_code == 422
            assert (await client.put(pref_url,json={"hidden":["leads"]})).status_code == 422
            assert (await client.put(pref_url,json=prefs)).json() == prefs
            csrf = client.headers.pop("X-CSRF-Token")
            assert (await client.put(pref_url,json={})).status_code == 403
            assert (await client.put("/api/workspace/profile", json={"name": "No CSRF"})).status_code == 403
            client.headers["X-CSRF-Token"] = csrf
            assert (await client.put("/api/workspace/profile", json={"role": "admin"})).status_code == 422
            result = await client.put("/api/workspace/profile", json={"name": "Updated client", "organization": "Green buildings", "city": "Pune"})
            assert result.status_code == 200 and result.json()["name"] == "Updated client"
            photo = io.BytesIO()
            Image.new("RGB", (600, 300), "#047857").save(photo, "PNG")
            result = await client.post("/api/workspace/profile/avatar", files={"file": ("avatar.png", photo.getvalue(), "image/png")})
            assert result.status_code == 200 and result.json()["avatar_url"]
            result = await client.get("/api/workspace/profile/avatar")
            assert result.status_code == 200 and result.headers["cache-control"] == "private, no-store"
            assert Image.open(io.BytesIO(result.content)).size == (256, 128)
            overview = (await client.get("/api/workspace/dashboard?year=2022")).json()
            assert [a["id"] for a in overview["audits"]] == [aid]
            assert overview["stats"]["total_kwh"] == 1200
            assert overview["stats"]["missing_bills"] == 1
            assert overview["monthly"][1]["kwh"] is None
            assert (await client.get("/api/workspace/notifications")).json()["unread_count"] == 1
            assert overview["preferences"] == prefs
            await login("other")
            assert (await client.get("/api/workspace/dashboard?year=2022")).json()["preferences"]["hidden"] == []
            assert (await client.get("/api/workspace/profile/avatar")).status_code == 404
            assert (await client.get(f"/api/workspace/dashboard?year=2022&building_id={bid}")).status_code == 404
            assert (await client.post(f"/api/workspace/notifications/{notice_id}/read")).status_code == 404
            assert (await client.post("/api/workspace/notifications/read-all")).json()["updated"] == 0
            await login("auditor")
            assert (await client.put(pref_url,json=prefs)).status_code == 422
            assert (await client.put(pref_url,json={"hidden":["visits"]})).status_code == 200
            order = await client.post("/api/professional/auditor-order", json={"method": "razorpay"})
            assert order.status_code == 409 and "Complimentary" in order.text, order.text
            assert (await client.post("/api/professional/auditor-order", json={"method": "qr"})).status_code == 422
            assert [a["id"] for a in (await client.get("/api/workspace/dashboard?year=2022")).json()["audits"]] == [aid]
            await login("reviewer")
            order = await client.post("/api/reviewer/plan-order", json={"method": "razorpay"})
            assert order.status_code == 409 and "Complimentary" in order.text, order.text
            assert (await client.post("/api/reviewer/plan-order", json={"method": "qr"})).status_code == 422
            assert (await client.get("/api/workspace/dashboard?year=2022")).json()["audits"] == []
            await login("client")
            assert (await client.post("/api/workspace/notifications/read-all")).json()["updated"] == 1
            assert (await client.get("/api/workspace/notifications")).json()["unread_count"] == 0
            assert (await client.delete("/api/workspace/profile/avatar")).json()["avatar_url"] is None


            from datetime import datetime, timezone, timedelta
            for role in ("client", "reviewer", "auditor"):
                await login(role)
                sid = client.cookies["cw_refresh"].split(".")[0]
                assert (await client.post("/api/auth/refresh", headers={"X-CSRF-Token":"wrong"})).status_code == 403
                old = datetime.now(timezone.utc)-timedelta(days=6)
                await db.auth_sessions.update_one({"_id":sid},{"$set":{"expires":old+timedelta(days=7)}})
                client.cookies.delete("access_token")
                assert (await client.get("/api/auth/me")).status_code == 401
                passive = await client.post("/api/auth/refresh")
                assert passive.status_code == 200
                assert passive.json()["expires_at"] == int((old+timedelta(days=7)).timestamp())
                before = client.cookies["cw_refresh"]
                active = await client.post("/api/auth/refresh?active=true")
                assert active.status_code == 200 and before != client.cookies["cw_refresh"]
                assert 604790 <= active.json()["expires_at"] - int(datetime.now(timezone.utc).timestamp()) <= 604800
                me = await client.get("/api/auth/me")
                assert me.json()["role"] == role and "password_hash" not in me.json()
                saved = client.cookies["access_token"]
                assert (await client.post("/api/auth/logout")).status_code == 200
                assert "cw_refresh" not in client.cookies
                assert (await client.get("/api/auth/me",headers={"Authorization":"Bearer "+saved})).status_code == 401
            await login("client")
            sid = client.cookies["cw_refresh"].split(".")[0]
            await db.auth_sessions.update_one({"_id":sid},{"$set":{"expires":datetime.now(timezone.utc)-timedelta(seconds=1)}})
            assert (await client.post("/api/auth/refresh?active=true")).status_code == 401
            assert (await client.get("/api/auth/me")).status_code == 401
            await login("client")
            await db.users.update_one({"id":user_ids["client"]},{"$set":{"password_hash":hash_password(password+"x")}})
            assert (await client.post("/api/auth/refresh")).status_code == 401
            assert (await client.get("/api/auth/me")).status_code == 401

            # Exercise both live paths against disposable MongoDB with no external charges.
            from unittest.mock import AsyncMock
            import marketplace
            from app.services.plans import reserve, release_failed
            from fastapi import HTTPException
            previous = await db.marketplace_settings.find_one({"id":"billing"})
            policy = dict(paid_mode=True, reviewer_plan_days=30, auditor_plan_days=60,
                          reviewer_monthly_plan_paise=10000, auditor_monthly_plan_paise=20000,
                          reviewer_monthly_limit=1, auditor_monthly_limit=1, gst_rate=18)
            try:
                await db.marketplace_settings.update_one({"id":"billing"},{"$set":policy},upsert=True)
                monkeypatch.setattr(marketplace,"payment_settings",AsyncMock(return_value={
                    "credentials":{"key_id":"rzp_live_fixture","key_secret":"fixture"},
                    "razorpay_enabled":True, "revision":1}))
                monkeypatch.setattr(marketplace,"verify_checkout_signature",lambda *args:True)
                monkeypatch.setattr(marketplace,"confirm_capture",AsyncMock())
                gateway = AsyncMock(side_effect=lambda *a: {"id":"order_"+uuid.uuid4().hex})
                monkeypatch.setattr(marketplace,"create_order",gateway)
                for role, endpoint, amount, days in [
                    ("auditor","professional/auditor-order",23600,60),
                    ("reviewer","reviewer/plan-order",11800,30)
                ]:
                    uid = user_ids[role]
                    await db.users.update_one({"id":uid},{"$set":{role+"_status":"approved","requires_subscription":True}})
                    await login(role)
                    plan = (await client.get("/api/professional/plan")).json()
                    assert not plan["active"] and plan["quote"]["total_paise"]==amount
                    path = "/api/"+endpoint
                    terms = dict(expected_paise=amount,expected_days=days,expected_limit=1)
                    assert (await client.post(path,json={**terms,"expected_days":1})).status_code==409
                    for renewal in range(2):
                        order = await client.post(path,json=terms)
                        assert order.status_code==200, order.text
                        ref = order.json()["order_id"]
                        assert (await client.post(path,json=terms)).json()["order_id"] == ref
                        signature = dict(razorpay_order_id=ref,razorpay_payment_id="pay_"+uuid.uuid4().hex,razorpay_signature="mock")
                        for _ in range(2):
                            response = await client.post("/api/reviewer/payments/verify",json=signature)
                            assert response.status_code == 200, response.text
                        assert (await client.post(path,json=terms)).status_code==409
                        terms["previous_order"]=ref
                        active = (await client.get("/api/professional/plan")).json()
                        assert active["active"] and active["days_remaining"]==days*(renewal+1)
                    actor = {"role":role, "id":uid}
                    key = await reserve(actor, "one", policy)
                    await reserve(actor,"one",policy)
                    with pytest.raises(HTTPException):
                        await reserve(actor,"two",policy)
                    assert not (await client.get("/api/professional/plan")).json()["can_receive"]
                    await release_failed(key, "one", actor, db.energy_audits)
                    assert (await client.get("/api/professional/plan")).json()["can_receive"]
                assert gateway.await_count==4
            finally:
                if previous:
                    await db.marketplace_settings.replace_one({"id":"billing"},previous)
                else:
                    await db.marketplace_settings.delete_one({"id":"billing"})

        from unittest.mock import AsyncMock
        import marketplace as market
        from app.services import earnings as ledger
        from fastapi import HTTPException
        admin = {"id": batch, "name": "Finance"}
        settings = {"paid_mode": True, "reviewer_project_earning_paise": 12500}
        monkeypatch.setattr(market, "billing_settings", AsyncMock(return_value=settings))
        monkeypatch.setattr(market, "payment_settings", AsyncMock(return_value={"mode":"live"}))
        monkeypatch.delenv("RAZORPAYX_ACCOUNT_NUMBER", raising=False)
        owner = user_ids["reviewer"]
        project = {"id": uuid.uuid4().hex, "reviewer_id": owner, "assignment_version": 2,
                   "status": "certified", "forwarded_by": owner, "name": "Final assignment"}
        await db.certification_projects.insert_one(project.copy())
        await ledger.accrue(project, {"paid_mode": False})
        await ledger.accrue({**project, "is_demo":True}, settings)
        key = {"project_id":project["id"]}
        assert not await db.reviewer_earnings.find_one(key)
        await ledger.accrue(project, settings)
        await ledger.accrue(project, settings)
        assert await db.reviewer_earnings.count_documents(key) == 1
        row = await db.reviewer_earnings.find_one(key)
        assert row["status"] == "pending"
        person = await db.users.find_one({"id":owner})
        with pytest.raises(HTTPException):
            await ledger.validate_final([{**row, "assignment_version":1}], person)
        approval = market.EarningApproval(base_paise=12000, reason="Agreed final amount")
        settings["paid_mode"] = False
        with pytest.raises(HTTPException):
            await market.approve_earning(row["id"], approval, admin)
        settings["paid_mode"] = True
        await market.approve_earning(row["id"], approval, admin)
        with pytest.raises(HTTPException):
            await market.approve_earning(row["id"], approval, admin)
        request = market.PayoutInput(reviewer_id=owner, earning_ids=[row["id"]])
        payout = await market.admin_create_payout(request, admin)
        assert payout["amount_paise"] == 12000
        with pytest.raises(HTTPException):
            await market.admin_create_payout(request, admin)
        await market.mark_payout_paid(payout["id"], market.ManualPaidInput(utr=batch), admin)
        assert (await db.reviewer_earnings.find_one(key))["status"] == "paid"
        with pytest.raises(HTTPException):
            await market.mark_payout_paid(payout["id"], market.ManualPaidInput(utr="other"), admin)
        event = {"id":"pout_"+batch,"amount":10000,"currency":"INR","reference_id":batch,"status":"processed"}
        remote = {"id":batch, "amount_paise":10000, "provider":"razorpayx", "status":"needs_reconciliation", "reviewer_id":user_ids["auditor"]}
        await db.payouts.insert_one(remote.copy())
        assert await ledger.settle(remote,event)
        assert not await ledger.settle(remote,{**event,"status":"failed"})
        assert (await db.payouts.find_one({"id":batch}))["status"] == "processed"

        # An auditor needs an issued report on this exact assignment.
        audit_id = uuid.uuid4().hex
        audit = {"id":audit_id, "name":"Issued audit", "auditor_id":user_ids["auditor"],
                 "status":"completed", "latest_review_id":batch, "assignment_version":1}
        await db.energy_audits.insert_one(audit.copy())
        await ledger.accrue(audit, {**settings, "auditor_project_earning_paise":10000}, energy=True)
        claim = await db.reviewer_earnings.find_one({"project_id":audit_id})
        auditor = await db.users.find_one({"id":user_ids["auditor"]})
        with pytest.raises(HTTPException):
            await ledger.validate_final([claim], auditor)
        await db.energy_reviews.insert_one({"audit_id":audit_id, "id":batch, "status":"issued", "auditor_id":auditor["id"]})
        await ledger.validate_final([claim], auditor)
        await db.reviewer_earnings.update_one({"id":claim["id"]},{"$set":{"status":"processing","payout_id":batch}})
        assert not await ledger.settle(remote, event)
        assert (await db.reviewer_earnings.find_one({"id":claim["id"]}))["status"] == "paid"
        assert await ledger.settle(remote, {**event,"status":"reversed"})
        assert (await db.reviewer_earnings.find_one({"id":claim["id"]}))["status"] == "approved"

        from app.services import finance
        from datetime import date
        payment = "pay_" + batch
        base = {"kind":"client_review_fee","owner_id":user_ids["client"],"currency":"INR",
                "provider":"razorpay","amount_paise":5000,"quote":{"product":"energy","service":"expert"},
                "created_at":"2025-01-31T18:30:00+00:00","internal_token":"never-export"}
        orders = [{**base, "id":batch+str(i), "status":"created"} for i in range(13)]
        orders[0].update(status="paid", transaction_id=payment)
        orders[1].update(status="failed")
        orders[11].update(is_demo=True)
        orders[12].update(created_at="2025-02-01T18:30:00+00:00")
        await db.payment_orders.insert_many(orders)
        event = {"id":"rfnd_"+batch,"payment_id":payment,"status":"processed","currency":"INR","amount":1500}
        await finance.processed_refund(event)
        await finance.processed_refund(event)
        with pytest.raises(HTTPException):
            await finance.processed_refund({**event,"id":"second","amount":4000})
        f = finance.filters(start=date(2025,2,1), end=date(2025,2,1), role="client", service="energy",q=batch)
        first = await finance.report(f,1)
        assert first["total"] == 11 and len(first["rows"]) == 10
        assert len((await finance.report(f,2))["rows"]) == 1
        assert sum(r["gross"] for r in first["groups"]) == 5000
        assert sum(r["refund"] for r in first["groups"]) == 1500
        assert (await finance.report({**f,"state":"refunded","q":payment},1))["total"] == 1
        assert (await finance.report({**f,"state":"failed","q":""},1))["total"] == 1
        assert (await finance.report({**f,"q":".*"},1))["total"] == 0
        csv = "".join([line async for line in finance.export_rows(f)])
        assert len(csv.splitlines()) == 12 and "never-export" not in csv and "35.00" in csv
        assert await finance.balances()

        from app.services.admin_overview import overview
        from datetime import datetime, timezone
        reference = datetime(2037,1,1,12,tzinfo=timezone.utc)
        stamp = "2036-12-31T18:30:00+00:00"
        await db.energy_audits.insert_many([{"id":uuid.uuid4().hex,"created_at":stamp,"status":"submitted",
                                            "is_demo":demo,"name":"Preview"} for demo in [True,False]])
        await db.payment_orders.insert_one({"id":uuid.uuid4().hex,"status":"paid","paid_at":stamp,
            "amount_paise":15000,"refunded_paise":500,"currency":"INR"})
        view = await overview(db, {"delegated":True,"permissions":{"energy":"view"}}, "7", reference)
        assert view["series"]["pending"][-1]==1 and view["series"]["total"][-1]==1
        assert "revenue" not in view["series"] and "client" not in view["series"]
        assert all(x["module"]=="energy" for x in view["queue"]+view["recent"])
        view = await overview(db, {"delegated":True,"permissions":{"billing":"manage"}}, "12m", reference)
        assert view["series"]["revenue"][-1]==14500 and view["cards"]==["revenue"]
        assert not view["queue"] and not view["recent"]
        async with httpx.AsyncClient(transport=transport, base_url="http://test.local") as client:
            login_id = "op"+batch
            await db.admins.insert_one({"id":batch,"name":"Operations","email":login_id+"@example.com",
                "login_id":login_id,"password_hash":hash_password(password),"delegated":True,"permissions":{"energy":"view"}})
            assert (await client.post("/api/admin/auth/login",json={"identifier":login_id,"password":password})).status_code==200
            assert (await client.put("/api/admin/overview/cards",json={"cards":["total"]})).status_code==403
            client.headers["X-CSRF-Token"]=client.cookies["csrf_token"]
            assert (await client.put("/api/admin/overview/cards",json={"cards":["revenue"]})).status_code==422
            assert (await client.put("/api/admin/overview/cards",json={"cards":["total"]})).status_code==200
            assert (await client.get("/api/admin/overview")).json()["cards"]==["total"]

    asyncio.run(check())
