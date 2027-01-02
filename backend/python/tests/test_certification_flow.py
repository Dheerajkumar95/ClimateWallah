"""Exercise the review state machine on the CI-only MongoDB service."""
import asyncio
import os
from unittest.mock import AsyncMock
from uuid import uuid4

import pytest
from fastapi import HTTPException


@pytest.mark.skipif(os.getenv("RUN_CERT_FLOW") != "1", reason="Requires isolated MongoDB")
def test_credit_review_flow(monkeypatch):
    assert os.getenv("DB_NAME") == "cw_ci_energy"
    assert os.getenv("MONGO_URL") == "mongodb://127.0.0.1:27017"
    import portal as api
    from app.services.certification_service import shape_template
    from app.services.gnb_v4 import commercial_pack

    monkeypatch.setattr(api, "billing_settings", AsyncMock(return_value={"paid_mode":True}))
    monkeypatch.setattr(api, "_portal_notify", AsyncMock())
    monkeypatch.setattr(api, "_portal_email", AsyncMock())

    async def exercise():
        from motor.motor_asyncio import AsyncIOMotorClient
        mongo = AsyncIOMotorClient(os.environ["MONGO_URL"], io_loop=asyncio.get_running_loop())
        monkeypatch.setattr(api, "db", mongo[os.environ["DB_NAME"]])
        project_id = uuid4().hex
        client = {"name": "Owner", "id": uuid4().hex, "role": "client"}
        reviewer = {"name": "Reviewer", "id": uuid4().hex, "role": "reviewer"}
        template = shape_template(commercial_pack(), "tenant")
        assert [c["max_points"] for c in template["categories"]] == [15, 20, 29, 13, 12, 11]
        prerequisites = {r["id"]: {"met": True} for c in template["categories"]
                         for r in c["criteria"] if r["mandatory"]}
        credit = "gnb4-ssp-credit-1"
        slug = template["categories"][0]["slug"]
        projects = api.db.certification_projects
        await projects.insert_one({
            "id": project_id, "name": "CI", "client_id": client["id"], "reviewer_id": reviewer["id"],
            "project_type": "Commercial", "occupancy_type": "tenant", "template_snapshot": template,
            "responses": {**prerequisites, credit: {"claimed_points": 2}},
            "status": "assigned", "review_payment": {"status": "paid"}, "version": 1,
        })
        try:
            from app.api import collaboration as room
            monkeypatch.setattr(room,"db",api.db)
            from app.api import portfolio_v1
            import json
            monkeypatch.setattr(portfolio_v1,"db",api.db)
            mine=json.loads((await portfolio_v1.portfolio("",client)).body)
            assert mine["items"][0]["id"]==project_id and "client_id" not in mine["items"][0]
            assert not json.loads((await portfolio_v1.portfolio("",{"id":"other","role":"client"})).body)["items"]
            from app.energy import exchange
            monkeypatch.setattr(exchange,"db",api.db)
            monkeypatch.setattr(exchange,"access",AsyncMock(return_value={"expected":["2025-01","2025-02"]}))
            for month,confirmed in [("2025-01",True),("2025-02",False)]:
                await api.db.energy_bills.insert_one({"id":uuid4().hex,"sha256":uuid4().hex,"audit_id":project_id,
                    "month":month,"confirmed":confirmed,"data":{"kwh":123,"account":"private"}})
            usage=json.loads((await exchange.consumption(project_id,client)).body)
            assert usage["months"]==[{"month":"2025-01","kwh":123},{"month":"2025-02","kwh":None}]
            assert "private" not in str(usage)
            exchange.access.assert_awaited_once_with(project_id,client,{"expected":1,"_id":0})
            summaries = await api.list_client_projects(client)
            assert len(summaries)==1 and summaries[0]["claimed_total"]==2 and summaries[0]["total_max"]==100
            report = await room.readiness_report(project_id, client)
            assert report["points"] == 2 and not report["gaps"]
            assert sum(item["gain"] for item in report["options"]) == 98
            task = await room.send(project_id,"Check site","Inspection","",None,reviewer)
            assert (await room.resolve(project_id,task["id"],True,client))["done"]
            assert not (await room.agenda(project_id,user=client))["items"]
            assert (await room.agenda(project_id,closed=True,user=client))["items"][0]["id"]==task["id"]
            summary=await room.details(project_id,client,"summary")
            assert summary["role"]=="owner" and not summary["responses"] and not summary["sections"]
            msg = await room.send(project_id,"Check plan","Message","",None,reviewer)
            with pytest.raises(HTTPException) as denied:
                await room.messages(project_id,user={"id":"other","role":"client"})
            assert denied.value.status_code == 404
            await room.receipt(project_id,room.Receipt(ids=[msg["id"]],seen=True),client)
            feed = await room.messages(project_id,user=reviewer)
            sent = next(m for m in feed if m["id"]==msg["id"])
            assert sent["seen"] == sent["delivered"] == [client["id"]]
            page=await room.feed(project_id,user=client)
            assert len(page["rows"])==2 and not page["more"]
            assert await room.feed(project_id,revision=page["revision"],user=client)=={"unchanged":True}
            with pytest.raises(HTTPException) as forbidden:
                await room.feed(project_id,revision=page["revision"],user={"id":"other","role":"client"})
            assert forbidden.value.status_code==404
            stamp="2020-01-01T00:00:00+00:00"
            await api.db.room_messages.insert_many([{"project":project_id,"id":uuid4().hex,"created_at":stamp,"kind":"Message"} for _ in range(43)])
            last=await room.feed(project_id,user=client)
            first=last["rows"][0]
            earlier=await room.feed(project_id,before=first["created_at"],cursor=first["id"],user=client)
            assert last["more"] and not earlier["more"]
            assert len({m["id"] for m in earlier["rows"]+last["rows"]})==45
            recs = api.RecommendationsInput(recommendations={
                **prerequisites, credit: {"recommended_points": 1, "feedback": "Provide plan"}})
            await api.reviewer_save_recommendations(project_id, recs, reviewer)
            section = await api.get_assessment_section(project_id, slug, client)
            assert all(row["decision"] is None for row in section["section"]["criteria"])
            await api.reviewer_request_changes(project_id, api.CommentInput(comment="Update plan"), reviewer)
            section = await api.get_assessment_section(project_id, slug, client)
            item = next(r for r in section["section"]["criteria"] if r["id"] == credit)
            assert item["decision"]["status"] == "Partially accepted"
            patch = api.ResponsesInput(responses={credit: {"claimed_points": 1, "notes": "Revised"}})
            await api.save_assessment_section(project_id, slug, patch, client)
            await api.submit_client_project(project_id, client)
            from app.api import reviews
            monkeypatch.setattr(reviews,"db",api.db)
            async def version():
                return (await projects.find_one({"id":project_id}))["updated_at"]

            with pytest.raises(HTTPException):
                await api.reviewer_forward(project_id, api.CommentInput(), reviewer)
            request=reviews.Decision(version=await version(),action="request",feedback="Confirm revisions")
            await reviews.publish_decision(project_id,credit,request,reviewer)
            with pytest.raises(HTTPException):
                await reviews.publish_decision(project_id,credit,request,reviewer)
            correction=reviews.Correction(version=await version(),reply="Updated",response={"claimed_points":1,"notes":"Updated"})
            with pytest.raises(HTTPException):
                await reviews.correct(project_id,credit,correction,reviewer)
            await reviews.correct(project_id,credit,correction,client)
            for key in [*prerequisites,credit]:
                await reviews.publish_decision(project_id,key,reviews.Decision(version=await version(),action="approve"),reviewer)
            first_page=await reviews.activity(project_id,0,client)
            assert len(first_page["items"])==10 and first_page["more"]
            await api.reviewer_forward(project_id, api.CommentInput(), reviewer)
            api._portal_email.assert_not_awaited()
            with pytest.raises(HTTPException) as locked:
                await api.reviewer_save_recommendations(project_id, recs, reviewer)
            assert locked.value.status_code == 409
            with pytest.raises(HTTPException) as closed:
                await api.save_assessment_section(project_id, slug, patch, client)
            assert closed.value.status_code == 409
            with pytest.raises(HTTPException) as unassign:
                await api.admin_unassign_reviewer(project_id, {"id": "admin", "role": "admin"})
            assert unassign.value.status_code == 409
            doc = await projects.find_one({"id": project_id})
            assert doc["status"] == "forwarded"
            assert doc["shared_review"][credit]["status"] == "Accepted"
            assert [h["kind"] for h in doc["score_history"] if h["criterion"] == credit] == [
                "Review", "Revision", "Changes requested", "Correction submitted", "Approved", "Review"]
            with pytest.raises(HTTPException) as locked_room:
                await room.resolve(project_id,task["id"],False,client)
            assert locked_room.value.status_code == 403
            from io import BytesIO
            import email_service
            from fastapi import UploadFile
            admin={"id":"admin","role":"admin","name":"Verifier"}
            await projects.update_one({"id":project_id},{"$set":{"status":"certified","certification_type":"IGBC"}})
            await api.db.users.insert_one({**client,"active":True,"email_verified":True,
                                            "email":client["id"]+"@example.com"})
            pdf=b"%PDF-1.7\n%%EOF"
            mail=AsyncMock(return_value=True)
            monkeypatch.setattr(email_service,"send_email",mail)
            monkeypatch.setattr(room.storage,"save_bytes",AsyncMock())
            monkeypatch.setattr(room.storage,"open_by_key",AsyncMock(return_value=(pdf,{})))
            from app.energy import ai_config
            from pydantic import ValidationError
            ai=AsyncMock(return_value={"summary":"Check drawing","observations":["Plan"],"gaps":["Missing date"]})
            monkeypatch.setattr(ai_config,"generate_json",ai)
            with pytest.raises(ValidationError):
                room.ScreeningConsent(consent=False)
            consent=room.ScreeningConsent(consent=True)
            await projects.update_one({"id":project_id},{"$set":{"evidence":{credit:[{"id":"plan","filename":"site.pdf"}]}}})
            with pytest.raises(HTTPException) as denied_ai:
                await room.screen_document(project_id,"plan",consent,reviewer)
            assert denied_ai.value.status_code==403
            ai.assert_not_awaited()
            report=await room.screen_document(project_id,"plan",consent,client)
            assert report["gaps"]==["Missing date"] and ai.call_args.kwargs["raw"]==pdf
            ai.assert_awaited_once()
            assert (await projects.find_one({"id":project_id}))["status"]=="certified"
            filing=room.FilingUpdate(status="Filed",reference="EXT-TEST",expected_revision=0,occurred="2026-01-01")
            with pytest.raises(HTTPException) as wrong_role:
                await room.record_filing(project_id,filing,client)
            assert wrong_role.value.status_code==403
            await room.record_filing(project_id,filing,admin)
            with pytest.raises(HTTPException) as stale:
                await room.record_filing(project_id,filing,admin)
            assert stale.value.status_code==409
            for n,status in enumerate(["Clarification requested","Response filed","Under review"],1):
                change=filing.model_copy(update={"expected_revision":n,"status":status,"note":"Plan confirmed"})
                await room.record_filing(project_id,change,admin)
            assert (await room.award_status(project_id,client))["filing"]["revision"]==4
            locked=await projects.find_one({"id":project_id})
            assert locked["responses"]==doc["responses"] and locked["status"]=="certified"
            award=await room.upload_award(project_id,"CI-reference","Silver",
                                          UploadFile(file=BytesIO(pdf),filename="certificate.pdf"),admin)
            assert not (await room.award_status(project_id,client))["award"]
            with pytest.raises(HTTPException) as hidden:
                await room.award_pdf(project_id,client)
            assert hidden.value.status_code==404
            confirmation=room.Confirmation(number="CI-reference",verified_against_authority=True)
            result=await room.publish(project_id,award["id"],confirmation,admin)
            assert result["delivery"]=="sent"
            assert (await room.award_pdf(project_id,client)).body==pdf
            with pytest.raises(HTTPException) as duplicate:
                await room.publish(project_id,award["id"],confirmation,admin)
            assert duplicate.value.status_code==409
            assert (await room.award_status(project_id,client))["filing"]["status"]=="Verified"
            with pytest.raises(HTTPException):
                await room.record_filing(project_id,filing,admin)
            # A separate assignment can be changed only with active owner permission.
            pid = uuid4().hex
            water = "gnb4-wc-credit-6"
            await projects.insert_one({
                "id": pid, "name": "Assisted", "client_id": client["id"], "reviewer_id": reviewer["id"],
                "template_snapshot": template, "occupancy_type": "tenant", "status": "assigned",
                "current_category_index": 5, "responses": {}, "updated_at": stamp,
                "reviewer_recommendations": {water: {"recommended_points": 1}},
            })
            async def revise(actor=reviewer, version=stamp, points=3, confirmed=True):
                return await room.reviewer_claim(pid, water, json.dumps({"claimed_points": points}),
                    "Client provided water balance", confirmed, version, "", None, actor)
            try:
                with pytest.raises(HTTPException) as blocked:
                    await revise()
                assert blocked.value.status_code == 403
                await room.assistance(pid, True, client)
                version = (await projects.find_one({"id":pid}))["updated_at"]
                for options, code in [({"actor":dict(reviewer,id="other")},404),
                                      ({"confirmed":False},422), ({"points":5},422)]:
                    with pytest.raises(HTTPException) as invalid:
                        await revise(version=version, **options)
                    assert invalid.value.status_code == code
                assert (await revise(version=version))["posted"]
                with pytest.raises(HTTPException) as stale_edit:
                    await revise(version=version, points=4)
                assert stale_edit.value.status_code == 409
                changed = await projects.find_one({"id":pid})
                assert changed["responses"][water]["claimed_points"] == 3
                assert water not in changed["reviewer_recommendations"]
                assert changed["score_history"][-1]["actor_id"] == reviewer["id"]
                assert await api.db.room_messages.find_one({"project":pid,"sender":reviewer["id"]})
                await projects.update_one({"id":pid},{"$set":{"status":"forwarded"}})
                with pytest.raises(HTTPException) as locked_claim:
                    await revise(version=changed["updated_at"], points=4)
                assert locked_claim.value.status_code == 403
            finally:
                await projects.delete_one({"id":pid})
                await api.db.room_messages.delete_many({"project":pid})
            mail.assert_awaited_once()
            assert mail.call_args.kwargs["attachments"][0]["content"]==pdf
        finally:
            await api.db.users.delete_one({"id":client["id"]})
            await api.db.room_messages.delete_many({"project":project_id})
            await api.db.notifications.delete_many({"user_id":client["id"]})
            await api.db.energy_bills.delete_many({"audit_id":project_id})
            await projects.delete_one({"id": project_id})
            mongo.close()
    asyncio.run(exercise())


@pytest.mark.skipif(os.getenv("RUN_CERT_FLOW") != "1", reason="Requires isolated MongoDB")
def test_renewal_retries(monkeypatch):
    from datetime import datetime,timedelta,timezone
    from motor.motor_asyncio import AsyncIOMotorClient
    import marketplace
    assert os.getenv("DB_NAME")=="cw_ci_energy" and os.environ["MONGO_URL"]=="mongodb://127.0.0.1:27017"

    async def run():
        mongo=AsyncIOMotorClient(os.environ["MONGO_URL"],io_loop=asyncio.get_running_loop())
        database=mongo[os.environ["DB_NAME"]]
        monkeypatch.setattr(marketplace,"db",database)
        now=datetime.now(timezone.utc)
        uid=uuid4().hex
        await database.users.insert_one({"id":uid,"role":"auditor","email":uid+"@example.com"})
        try:
            order={"id":uuid4().hex,"owner_id":uid,"kind":"auditor_monthly_plan","quote":{"plan_days":30}}
            async def renew(o):
                return await marketplace._extend_professional_plan(o,o["id"],now.isoformat())
            await asyncio.gather(renew(order),renew(order))
            first=await database.users.find_one({"id":uid})
            assert datetime.fromisoformat(first["subscription"]["ends_at"])==now+timedelta(days=30)
            await asyncio.gather(renew({**order,"id":uuid4().hex}),renew({**order,"id":uuid4().hex}))
            result=await renew(order)
            assert datetime.fromisoformat(result["ends_at"])==now+timedelta(days=90)
            with pytest.raises(HTTPException):
                await renew({**order,"kind":"reviewer_monthly_plan"})
        finally:
            await database.users.delete_one({"id":uid})
            mongo.close()
    asyncio.run(run())


def test_verification_and_invitation_email(monkeypatch):
    import email_service
    from app.api import team
    mail = AsyncMock(return_value=True)
    monkeypatch.setattr(email_service, "send_email", mail)
    monkeypatch.setattr(team, "send_email", mail)
    monkeypatch.setenv("FRONTEND_URL", "https://example.com/")
    asyncio.run(email_service.send_otp_email("member@example.com", "A <B>", "012345"))
    subject, plain, html = mail.call_args.args[1:]
    assert "012345" not in subject and "012345" in plain and "012345" in html
    assert "A &lt;B&gt;" in html and "5 minutes" in html
    assert "ClimateWallah" in email_service.branded_email(html)
    assert asyncio.run(team.invitation({"name":"A&B"}, "member@example.com", team.deadline())) == "sent"
    assert "A&amp;B" in mail.call_args.args[3] and "https://example.com/portal/join" in mail.call_args.args[3]


@pytest.mark.skipif(os.getenv("RUN_CERT_FLOW") != "1", reason="Requires isolated MongoDB")
def test_directory_and_project_access(monkeypatch):
    from motor.motor_asyncio import AsyncIOMotorClient
    from app.api import team, collaboration
    assert os.getenv("DB_NAME")=="cw_ci_energy" and os.environ["MONGO_URL"]=="mongodb://127.0.0.1:27017"

    async def exercise():
        mongo=AsyncIOMotorClient(os.environ["MONGO_URL"],io_loop=asyncio.get_running_loop())
        database=mongo[os.environ["DB_NAME"]]
        for module in (team,collaboration):
            monkeypatch.setattr(module,"db",database)
        monkeypatch.setattr(team,"invitation",AsyncMock(return_value="sent"))
        def person(name):
            uid=uuid4().hex
            return dict(name=name,email=uid+"@example.com",id=uid,role="client",active=True,email_verified=True)
        owner,member=person("Owner"),person("Member")
        pid=uuid4().hex
        try:
            await database.users.insert_one(dict(member))
            await database.certification_projects.insert_one(dict(id=pid,name="Test",status="draft",client_id=owner["id"]))
            await team.create(team.Person(name="Member",designation="Architect",email=member["email"],level="viewer"),owner)
            mid=(await team.directory(member))["incoming"][0]["id"]
            await database.team_members.update_one({"id":mid},{"$set":{"expires":"2020-01-01T00:00:00+00:00"}})
            with pytest.raises(HTTPException):
                await team.manage(mid,"accept",user=member)
            await team.manage(mid,"resend",user=owner)
            fresh=(await team.directory(member))["incoming"][0]["id"]
            assert fresh!=mid
            await team.manage(fresh,"accept",user=member)
            await collaboration.invite(pid,collaboration.Invite(level="editor",email=member["email"]),owner)
            with pytest.raises(HTTPException):
                await collaboration.room(pid,member)
            await collaboration.accept(pid,member)
            assert (await collaboration.room(pid,member))[1]=="editor"
            await collaboration.permission(pid,member["id"],"viewer",owner)
            assert (await collaboration.room(pid,member))[1]=="viewer"
            await team.manage(fresh,"block",user=owner)
            with pytest.raises(HTTPException):
                await collaboration.room(pid,member)
            await team.manage(fresh,"unblock",user=owner)
            assert (await collaboration.room(pid,member))[1]=="viewer"
            await team.manage(fresh,"remove",user=owner)
            with pytest.raises(HTTPException):
                await collaboration.room(pid,member)
        finally:
            await database.users.delete_one({"id":member["id"]})
            await database.team_members.delete_many({"owner":owner["id"]})
            await database.notifications.delete_many({"user_id":{"$in":[owner["id"],member["id"]]}})
            await database.certification_projects.delete_one({"id":pid})
            mongo.close()
    asyncio.run(exercise())
