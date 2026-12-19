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
            report = await room.readiness_report(project_id, client)
            assert report["points"] == 2 and not report["gaps"]
            assert sum(item["gain"] for item in report["options"]) == 98
            task = await room.send(project_id,"Check site","Inspection","",None,reviewer)
            assert (await room.resolve(project_id,task["id"],True,client))["done"]
            msg = await room.send(project_id,"Check plan","Message","",None,reviewer)
            with pytest.raises(HTTPException) as denied:
                await room.messages(project_id,user={"id":"other","role":"client"})
            assert denied.value.status_code == 404
            await room.receipt(project_id,room.Receipt(ids=[msg["id"]],seen=True),client)
            feed = await room.messages(project_id,user=reviewer)
            sent = next(m for m in feed if m["id"]==msg["id"])
            assert sent["seen"] == sent["delivered"] == [client["id"]]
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
            await api.reviewer_forward(project_id, api.CommentInput(), reviewer)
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
                "Review", "Revision", "Review"]
        finally:
            await api.db.room_messages.delete_many({"project":project_id})
            await api.db.notifications.delete_many({"user_id":client["id"]})
            await projects.delete_one({"id": project_id})
            mongo.close()
    asyncio.run(exercise())
