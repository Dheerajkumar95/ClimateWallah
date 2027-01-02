"""Exercise all nine showcase logins and prove tenant boundaries through HTTP."""
import asyncio
from datetime import date
import os
import secrets

import pytest


@pytest.mark.skipif(os.environ.get("RUN_ENERGY_API_SMOKE") != "1", reason="Requires isolated MongoDB")
def test_nine_demo_accounts_have_distinct_scoped_work():
    assert os.environ.get("DB_NAME", "").startswith("cw_ci_"), "Refusing to test a non-CI database"

    async def exercise():
        import httpx
        from server import app
        from database import db, create_indexes
        from demo_seed import apply_seed, build_dataset, ident

        await create_indexes()
        dataset = build_dataset(date(2026, 11, 29))
        passwords = {role: secrets.token_urlsafe(24) for role in ("client", "auditor", "reviewer")}
        await apply_seed(db, dataset, passwords, reset_passwords=True)
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test.local") as client:
            for role in ("client", "auditor", "reviewer"):
                for index in range(1, 4):
                    client.cookies.clear()
                    client.headers.pop("X-CSRF-Token", None)
                    result = await client.post("/api/auth/login", json={"identifier": f"{role}{index}@gmail.com", "password": passwords[role]})
                    assert result.status_code == 200, result.text
                    principal = result.json()
                    assert principal["id"] == ident("user", role, index) and principal["role"] == role
                    assert principal["is_demo"] is True
                    client.headers["X-CSRF-Token"] = client.cookies["csrf_token"]
                    dashboard = await client.get("/api/workspace/dashboard?year=2026")
                    assert dashboard.status_code == 200, dashboard.text
                    overview = dashboard.json()
                    assert overview["role"] == role
                    own_audits = {ident("audit", index, site, 2026) for site in (1, 2)}
                    other_index = index % 3 + 1
                    other_audit = ident("audit", other_index, 1, 2026)
                    other_project = ident("project", other_index, 1, 2026)
                    if role in {"client", "auditor"}:
                        assert {a["id"] for a in overview["audits"]} == own_audits
                        assert (await client.get(f"/api/energy/audits/{other_audit}")).status_code == 404
                        assert overview["stats"]["total_kwh"] > 0
                    else:
                        assert overview["audits"] == []
                        assert {p["id"] for p in overview["projects"]} == {ident("project", index, 1, 2026)}
                    project_base = "/api/client" if role == "client" else "/api/reviewer"
                    if role != "auditor":
                        assert (await client.get(f"{project_base}/projects/{other_project}")).status_code == 404
                    notices = (await client.get("/api/workspace/notifications")).json()
                    assert len(notices["items"]) == 3 and notices["unread_count"] == 2
                    other_notice = ident("notification", role, other_index, 0)
                    assert (await client.post(f"/api/workspace/notifications/{other_notice}/read")).status_code == 404
                    assert (await client.get("/api/admin/auth/me")).status_code == 401

    asyncio.run(exercise())
