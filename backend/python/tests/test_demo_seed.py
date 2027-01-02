"""Demo data integrity and optional real MongoDB lifecycle verification."""
import asyncio
from datetime import date
import hashlib
import os
import secrets
from pathlib import Path
import sys
import uuid

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from demo_guard import DEMO_EMAILS, DEMO_BATCH_ID, block_demo_external, demo_tags, is_demo_email
from demo_seed import (
    TAGS, PROFILES, DemoCollision, apply_seed, build_dataset, cleanup,
    collision_query, ident, preflight, sample_bill_pdf,
)
from app.energy.engine import analyze
from rating_template import score_project


@pytest.fixture(scope="module")
def dataset():
    return build_dataset(date(2026, 11, 29))


def test_profiles_and_tenant_relationships_are_distinct(dataset):
    users = {user["id"]: user for user in dataset["users"]}
    assert {u["email"] for u in users.values()} == DEMO_EMAILS
    assert len(users) == 9
    assert not any(u["role"] == "admin" or "password" in u or "password_hash" in u for u in users.values())
    for collection in dataset.values():
        assert len({row["id"] for row in collection}) == len(collection)
        assert all(row["is_demo"] is True and row["demo_batch_id"] == DEMO_BATCH_ID for row in collection)
    for index in range(1, 4):
        client_id = ident("user", "client", index)
        own_audits = [a for a in dataset["energy_audits"] if a["client_id"] == client_id]
        assert len(own_audits) == 10
        assert {a["reporting_year"] for a in own_audits} == set(range(2022, 2027))
        assert {a["auditor_id"] for a in own_audits} == {ident("user", "auditor", index)}
        own_projects = [p for p in dataset["certification_projects"] if p["client_id"] == client_id]
        assert len(own_projects) == 4
        assert {p["reviewer_id"] for p in own_projects if p["reviewer_id"]} == {ident("user", "reviewer", index)}
        assert all(p["review_payment"]["status"] == "demo_waived" for p in own_projects)
        assert all(p["status"] != "certified" and not p.get("official_record") for p in own_projects)
        assert all(not score_project(p)["under_configuration"] for p in own_projects)


def test_reports_match_confirmed_months_and_missing_data_stays_missing(dataset):
    audits = {a["id"]: a for a in dataset["energy_audits"]}
    incomplete = 0
    for audit in audits.values():
        bills = [b for b in dataset["energy_bills"] if b["audit_id"] == audit["id"]]
        analysis = analyze(bills, audit["expected"], audit["area"])
        reports = [r for r in dataset["energy_reviews"] if r["audit_id"] == audit["id"]]
        if not analysis["complete"]:
            incomplete += 1
            assert not reports
            assert analysis["missing_months"]
            assert analysis["epi_screening"] is None
        for report in reports:
            assert analysis["complete"]
            assert report["analysis"] == analysis
            assert "Synthetic" in report["scope"]
            assert len(report["bills"]) == 12
    assert incomplete == 7
    yearly_values = []
    for index in range(1, 4):
        ids = {a["id"] for a in audits.values() if a["client_id"] == ident("user", "client", index) and a["reporting_year"] == 2026}
        yearly_values.append(sum(b["data"]["kwh"] for b in dataset["energy_bills"] if b["audit_id"] in ids and b["confirmed"]))
    assert len(set(yearly_values)) == 3


def test_original_documents_are_reproducible_labeled_samples(dataset):
    bill = dataset["energy_bills"][0]
    audit = next(a for a in dataset["energy_audits"] if a["id"] == bill["audit_id"])
    building = next(b for b in dataset["energy_buildings"] if b["id"] == audit["building_id"])
    raw = sample_bill_pdf(bill, building, PROFILES[0])
    assert raw.startswith(b"%PDF-")
    assert hashlib.sha256(raw).hexdigest() == bill["sha256"]
    assert raw == sample_bill_pdf(bill, building, PROFILES[0])


def test_demo_external_boundary_and_metadata_inheritance():
    assert is_demo_email("Presentation account <Client1@Gmail.com>")
    assert not is_demo_email("client1@gmail.com.evil.example")
    assert demo_tags({"is_demo": True, "demo_batch_id": DEMO_BATCH_ID}) == TAGS
    assert demo_tags({"email": "live@example.test"}) == {}
    from fastapi import HTTPException
    with pytest.raises(HTTPException) as error:
        block_demo_external({"email": "reviewer2@gmail.com"}, "Payments")
    assert error.value.status_code == 403
    block_demo_external({"email": "live@example.test"}, "Payments")


def test_sync_mail_cannot_reach_demo_inboxes(monkeypatch):
    import email_service
    def unexpected(*args, **kwargs):
        pytest.fail("Demo email attempted SMTP access")
    monkeypatch.setattr(email_service.smtplib, "SMTP", unexpected)
    monkeypatch.setattr(email_service.smtplib, "SMTP_SSL", unexpected)
    email_service.send_email_sync("auditor3@gmail.com", "Demo", "Preview", "<p>Preview</p>")
    envelope = email_service.branded_email("<html><body class='mail'><h1>Hello</h1></body></html>")
    assert envelope.count("<body") == 1
    assert "<h1>Hello</h1>" in envelope


@pytest.mark.skipif(os.getenv("RUN_DEMO_SEED_SMOKE") != "1", reason="Explicit isolated MongoDB smoke test")
def test_real_mongodb_seed_collision_idempotence_and_scoped_cleanup(dataset):
    async def exercise():
        import bcrypt
        from motor.motor_asyncio import AsyncIOMotorClient
        client = AsyncIOMotorClient(os.getenv("MONGO_URL", "mongodb://127.0.0.1:27017"), serverSelectionTimeoutMS=5000)
        db_name = "cw_demo_seed_test_" + uuid.uuid4().hex
        database = client[db_name]
        created = False
        try:
            await database.users.create_index("email", unique=True)
            created = True
            await database.users.create_index("public_id", unique=True, sparse=True)
            real_admin = {"id": "real-admin-preserved", "email": "owner@example.test", "name": "Existing administrator"}
            await database.admins.insert_one(real_admin.copy())
            await database.energy_ai_settings.insert_one({"_id": "global", "encrypted_key": "preserved-placeholder"})
            # A real identity collision aborts before any sample writes.
            await database.users.insert_one({"id": "real-client-preserved", "email": "CLIENT1@gmail.com", "role": "client"})
            with pytest.raises(DemoCollision):
                await preflight(database, dataset)
            assert await database.energy_audits.count_documents({}) == 0
            await database.users.delete_one({"id": "real-client-preserved"})
            passwords = {role: secrets.token_urlsafe(24) for role in ("client", "auditor", "reviewer")}
            inserted = await apply_seed(database, dataset, passwords)
            assert inserted["users"] == 9 and inserted["energy_bills"] == 341
            user_id = dataset["users"][0]["id"]
            before = await database.users.find_one({"id": user_id})
            assert bcrypt.checkpw(passwords["client"].encode(), before["password_hash"].encode())
            await database.users.update_one({"id": user_id}, {"$set": {"name": "Edited presentation profile"}})
            repeated = await apply_seed(database, dataset, {r: secrets.token_urlsafe(24) for r in passwords})
            assert sum(repeated.values()) == 0
            after = await database.users.find_one({"id": user_id})
            assert after["name"] == "Edited presentation profile" and after["password_hash"] == before["password_hash"]
            plan = await cleanup(database, apply=False)
            assert plan["users"] == 9 and await database.users.count_documents(TAGS) == 9
            # Untagged children must not be deleted or orphaned by cleanup.
            await database.energy_actions.insert_one({"id": "unmarked-followup", "audit_id": dataset["energy_audits"][0]["id"]})
            with pytest.raises(DemoCollision):
                await cleanup(database, apply=True)
            assert await database.users.count_documents(TAGS) == 9
            await database.energy_actions.update_one({"id": "unmarked-followup"}, {"$set": TAGS})
            await database.profile_avatars.insert_one({"user_id": user_id, "role": "client", "data": b"test-png", **TAGS})
            # Guided-audit reports and evidence inherit the same cleanup scope.
            audit_id = dataset["energy_audits"][0]["id"]
            await database.energy_ai_reports.insert_one({"id": "demo-ai-report", "audit_id": audit_id, **TAGS})
            await database.energy_documents.insert_one({"id": "demo-document", "audit_id": audit_id, **TAGS})
            from motor.motor_asyncio import AsyncIOMotorGridFSBucket
            from app.core.config import GRIDFS_BUCKET
            general_bucket = AsyncIOMotorGridFSBucket(database, bucket_name=GRIDFS_BUCKET)
            await general_bucket.upload_from_stream("demo-evidence.pdf", b"synthetic evidence", metadata={"project_id": dataset["certification_projects"][0]["id"], **TAGS})
            real_file_id = await general_bucket.upload_from_stream("live-content.pdf", b"real placeholder", metadata={"uploaded_by": real_admin["id"]})
            await cleanup(database, apply=True)
            assert await database.users.count_documents(TAGS) == 0
            assert await database.profile_avatars.count_documents(TAGS) == 0
            assert await database.energy_ai_reports.count_documents(TAGS) == 0
            assert await database.energy_documents.count_documents(TAGS) == 0
            assert await database["energy_files.files"].count_documents({}) == 0
            assert await database["energy_files.chunks"].count_documents({}) == 0
            assert await database[f"{GRIDFS_BUCKET}.files"].count_documents({}) == 1
            assert await database[f"{GRIDFS_BUCKET}.files"].find_one({"_id": real_file_id})
            assert await database.admins.find_one({"id": real_admin["id"]})
            assert (await database.energy_ai_settings.find_one({"_id": "global"}))["encrypted_key"] == "preserved-placeholder"
        finally:
            try:
                if created:
                    await client.drop_database(db_name)  # The random, test-created database only.
            finally:
                client.close()
    asyncio.run(exercise())
