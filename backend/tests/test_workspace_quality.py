"""CI-only regression checks with synthetic data and an isolated database."""
import asyncio
import os
from statistics import median
from time import perf_counter
from uuid import uuid4

import pytest
from fastapi import FastAPI, HTTPException
from fastapi.testclient import TestClient
from pydantic import BaseModel


class Form(BaseModel):
    points: int


def test_error_contract():
    from app.services.api_errors import install
    app = FastAPI()
    install(app)

    @app.post("/data")
    def data(body: Form):
        if body.points == 1:
            raise HTTPException(409, "Refresh first")
        raise RuntimeError("private diagnostic")

    with TestClient(app, raise_server_exceptions=False) as client:
        bad = client.post("/data", json={"points":"sensitive input"})
        assert bad.status_code == 422 and "sensitive input" not in bad.text
        assert bad.json()["detail"][0]["loc"] == ["body", "points"]
        conflict = client.post("/data", json={"points":1})
        assert conflict.status_code == 409 and conflict.json()["detail"] == "Refresh first"
        error = client.post("/data", json={"points":2})
        assert error.status_code == 500 and "private diagnostic" not in error.text
        assert error.headers["x-request-id"] == error.json()["request_id"]
        assert error.headers["cache-control"] == "no-store"


def test_decision_limits():
    from app.api.reviews import Decision, decide
    row = {"mandatory":False}
    claim = {"claimed_points":3}
    for action, points, reason in [("partial",3,"Reason"),("partial",0,"Reason"),("reject",0," "),("request",0,"")]:
        with pytest.raises(HTTPException) as error:
            decide(row,claim,Decision(action=action,feedback=reason,points=points,version="1"))
        assert error.value.status_code == 422
    assert decide(row,claim,Decision(action="partial",feedback="One missing",points=2,version="1"))["recommended_points"] == 2


@pytest.mark.skipif(os.getenv("RUN_CERT_FLOW") != "1",reason="Requires isolated MongoDB")
def test_workspace_queries_and_access(monkeypatch):
    from motor.motor_asyncio import AsyncIOMotorClient
    from app.api import collaboration, team
    from database import workspace_indexes
    assert os.environ["DB_NAME"]=="cw_ci_energy" and os.environ["MONGO_URL"]=="mongodb://127.0.0.1:27017"

    async def check():
        client=AsyncIOMotorClient(os.environ["MONGO_URL"])
        db=client["cw_ci_"+uuid4().hex]
        monkeypatch.setattr(collaboration,"db",db)
        monkeypatch.setattr(team,"db",db)
        try:
            await workspace_indexes(db)
            await workspace_indexes(db)
            await db.team_members.insert_many([
                {"id":str(i),"owner":str(i%100),"uid":"u"+str(i),"updated":i,
                 "email":str(i)+"@example.com","status":"active","expires":"2030"}
                for i in range(5000)])
            for label,query,sort in [
                ("directory",{"owner":"1","status":{"$ne":"removed"}},{"updated":-1}),
                ("grant",{"owner":"1","uid":"u1","status":"active"},{}),
                ("inbox",{"email":"1@example.com","status":"active","expires":{"$gt":"2026"}},{})]:
                cmd={"find":"team_members","filter":query,"limit":1000}
                if sort:
                    cmd["sort"]=sort
                plan=await db.command("explain",cmd,verbosity="executionStats")
                stats=plan["executionStats"]
                assert "COLLSCAN" not in str(plan["queryPlanner"]["winningPlan"])
                assert stats["nReturned"] and stats["totalDocsExamined"]<=stats["nReturned"]+1
                elapsed=[]
                for _ in range(15):
                    start=perf_counter()
                    await db.command(cmd)
                    elapsed.append((perf_counter()-start)*1000)
                print(f"WORKSPACE {label} docs={stats['totalDocsExamined']} returned={stats['nReturned']} median_ms={median(elapsed):.2f}")
            user={"role":"client","id":"u1","email":"1@example.com","email_verified":True,"name":"Editor"}
            member={"id":"u1","team_id":"1","level":"editor","accepted":True}
            await db.certification_projects.insert_one({"id":"p","name":"Project","status":"draft",
                "client_id":"1","members":[member],"evidence":{"large":["omitted"]}})
            assert len(await collaboration.shared(user))==1
            doc,role=await collaboration.room("p",user,access_only=True)
            assert role=="editor" and "evidence" not in doc
            from unittest.mock import AsyncMock
            from app.services.project_access import Grant
            owner={"id":"1","name":"Owner","role":"client"}
            monkeypatch.setattr(team,"invitation",AsyncMock(return_value="sent"))
            await db.team_members.update_one({"id":"1"},{"$set":{"name":"Editor","level":"editor"}})
            await db.certification_projects.update_one({"id":"p"},{"$set":{"members":[],"template_snapshot":{
                "categories":[{"order":0,"name":"Water","slug":"water","criteria":[{"id":"wc"}]}]}}})
            model=await collaboration.project_access("p",owner)
            request=collaboration.AccessChange(version=model["version"],assignments=[
                Grant(uid="u1",level="manager",manage_team=True)])
            assert (await collaboration.assign_access("p",request,owner))["saved"]==1
            with pytest.raises(HTTPException):
                await collaboration.room("p",user)
            await collaboration.accept("p",user)
            assert not (await collaboration.project_access("p",user))["owner"]
            with pytest.raises(HTTPException):
                await collaboration.assign_access("p",request,owner)
            item=await collaboration.send("p","Review report","Action","",None,owner)
            page=await collaboration.feed("p",user=user,kind="Message")
            assert not page["rows"] and page["unread"]==["Action"]
            await collaboration.receipt("p",collaboration.Receipt(ids=[item["id"]],seen=True),user)
            assert not (await collaboration.feed("p",user=user,kind="Action"))["unread"]
            assert (await collaboration.resolve("p",item["id"],True,user))["done"]
            with pytest.raises(HTTPException):
                await collaboration.resolve("p",item["id"],True,user)
            assert (await collaboration.feed("p",user=owner,kind="Action"))["rows"][0]["done"]
            model=await collaboration.project_access("p",owner)
            request=collaboration.AccessChange(version=model["version"],assignments=[Grant(uid="u1",level="viewer")])
            await collaboration.assign_access("p",request,owner)
            with pytest.raises(HTTPException):
                await collaboration.resolve("p",item["id"],False,user)
            with pytest.raises(HTTPException):
                await collaboration.project_access("p",user)
            await db.team_members.update_one({"id":"1"},{"$set":{"status":"blocked"}})
            assert not await collaboration.shared(user)
            with pytest.raises(HTTPException):
                await collaboration.room("p",user)
            with pytest.raises(HTTPException):
                await team.manage("2","block",user=user)
            assert not collaboration.edit_allowed({"status":"draft"},"viewer")
            assert not collaboration.edit_allowed({"status":"forwarded"},"editor")
        finally:
            await client.drop_database(db.name)
            client.close()
    asyncio.run(check())


def test_delegated_permission_matrix():
    from types import SimpleNamespace
    from app.services.access import enforce

    def authorize(path, method, permissions, blocked=()):
        req = SimpleNamespace(method=method, url=SimpleNamespace(path=path))
        enforce(req, {"delegated":True, "permissions":permissions, "blocked_actions":blocked})

    authorize("/api/collaboration/p/activity", "GET", {"certification":"view"})
    authorize("/api/energy/audits", "GET", {"energy":"view"})
    for path, method, rights, blocked in [
        ("/api/collaboration/p/messages", "POST", {"certification":"view"}, []),
        ("/api/uploads/evidence/p/document", "GET", {"energy":"manage"}, []),
        ("/api/admin/portal/payment-settings", "PUT", {"billing":"manage"}, ["gateway"]),
        ("/api/energy/audits/p/assign", "POST", {"energy":"manage"}, ["assign_audits"]),
        ("/api/admin/portal/projects/p/finalize", "POST", {"certification":"manage"}, ["finalize"]),
        ("/api/access/admins", "POST", {"people":"manage"}, []),
    ]:
        with pytest.raises(HTTPException) as denied:
            authorize(path, method, rights, blocked)
        assert denied.value.status_code == 403


def test_scoped_grants():
    from app.services.project_access import Grant, permitted_keys, rights
    p={"template_snapshot":{"categories":[{"slug":s,"criteria":[{"id":s}]} for s in ("water","energy")]}}
    member={"id":"u","accepted":True,**Grant(uid="u",level="editor",sections={"water":"edit","energy":"view"}).policy(p)}
    p["members"]=[member]
    assert permitted_keys(p,member,"editor","edit")=={"water"}
    assert permitted_keys(p,member,"editor","documents")=={"water","energy"}
    assert "download" not in rights({"level":"viewer"})
    assert "submit" not in rights({"level":"manager"})
    assert "submit" in rights(Grant(uid="u",level="manager",submit=True).policy(p))
    for opts in [dict(level="editor",submit=True),dict(level="custom",permissions=["manage_team"]),
                 dict(level="custom",permissions=["claim"]),dict(level="manager",manage_team=True,sections=member["sections"])]:
        with pytest.raises(HTTPException):
            Grant(uid="u",**opts).policy(p)


def test_meeting_time_and_roles(monkeypatch):
    from unittest.mock import AsyncMock
    from types import SimpleNamespace
    from app.api import collaboration as c
    user={"id":"u","role":"client"}
    messages=SimpleNamespace(find_one=AsyncMock(return_value={"kind":"Meeting","due":"2099-01-01T10:00:00+05:30"}),
                             update_one=AsyncMock())
    monkeypatch.setattr(c,"db",SimpleNamespace(room_messages=messages))
    for role,code in [("viewer",403),("owner",409)]:
        monkeypatch.setattr(c,"room",AsyncMock(return_value=({"status":"draft"},role)))
        with pytest.raises(HTTPException) as exc:
            asyncio.run(c.resolve("p","m",True,user))
        assert exc.value.status_code==code
    messages.update_one.assert_not_called()


def test_preview_only_returns_rendered_pages():
    import fitz
    from base64 import b64decode
    from app.api.files import render_page
    with fitz.open() as doc:
        doc.new_page()
        doc.new_page()
        raw=doc.tobytes()
    page=render_page(raw,"sheet.pdf",2)
    assert page["pages"]==2 and b64decode(page["image"]).startswith(b"\x89PNG")
    with pytest.raises(HTTPException):
        render_page(raw,"sheet.pdf",3)
