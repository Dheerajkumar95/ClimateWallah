"""Authenticated workspace checks; requires an explicitly isolated MongoDB."""
import asyncio
import io
import os
import secrets
import uuid

import pytest


@pytest.mark.skipif(os.environ.get("RUN_ENERGY_API_SMOKE") != "1", reason="Requires isolated MongoDB")
def test_private_workspace_flow():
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

            await login("client")
            assert (await client.get("/api/payments/methods")).json() == {"mode": "test", "razorpay_enabled": False}
            assert (await client.get("/api/admin/portal/payment-settings")).status_code == 403
            assert (await client.post("/api/payments/qr-submit", json={})).status_code == 404
            profile = await client.get("/api/workspace/profile")
            assert "payout_profile" not in profile.json() and "password_hash" not in profile.json()
            csrf = client.headers.pop("X-CSRF-Token")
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
            await login("other")
            assert (await client.get("/api/workspace/profile/avatar")).status_code == 404
            assert (await client.get(f"/api/workspace/dashboard?year=2022&building_id={bid}")).status_code == 404
            assert (await client.post(f"/api/workspace/notifications/{notice_id}/read")).status_code == 404
            assert (await client.post("/api/workspace/notifications/read-all")).json()["updated"] == 0
            await login("auditor")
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

    asyncio.run(check())
