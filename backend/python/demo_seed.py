"""Opt-in, repeatable showcase data. Never imported by application startup.

Run ``python demo_seed.py seed`` for a read-only plan; add ``--apply`` to write.
Passwords are supplied by environment or hidden prompts, never stored in this
source tree. Cleanup is scoped to this batch and refuses foreign references.
"""
from __future__ import annotations

import argparse
import asyncio
import calendar
import copy
from datetime import date, datetime, timedelta, timezone
import getpass
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import uuid

from demo_guard import DEMO_BATCH_ID, DEMO_EMAILS
from app.energy.engine import analyze, months, normalize
from app.energy.optimization import equipment_scenario
from rating_template import view_template

NAMESPACE = uuid.UUID("c6397b24-4ae6-43c0-b752-8858e36941d6")
TAGS = {"is_demo": True, "demo_batch_id": DEMO_BATCH_ID}
COLLECTIONS = (
    "users", "energy_buildings", "energy_audits", "energy_bills", "energy_assets",
    "energy_actions", "energy_scenarios", "energy_requests", "energy_visits",
    "energy_messages", "energy_events", "energy_reviews", "certification_projects",
    "notifications",
)
CLEANUP_COLLECTIONS = (*COLLECTIONS, "profile_avatars", "energy_credentials", "reviewer_documents", "review_assignments", "energy_ai_reports", "energy_documents")
PROFILES = (
    {"name": "Aarav Mehta", "organization": "Aster Business Parks", "city": "Bengaluru", "state": "Karnataka", "designation": "Head of Facilities", "sites": (("Aster One", 18400, 92000), ("Aster Annex", 9600, 49500)), "auditor": "Ishita Rao", "reviewer": "Nandita Sen"},
    {"name": "Kavya Sharma", "organization": "Meridian Workplaces", "city": "Gurugram", "state": "Haryana", "designation": "Sustainability Manager", "sites": (("Meridian Central", 24800, 128000), ("Meridian South", 12200, 68200)), "auditor": "Vikram Desai", "reviewer": "Rohan Kapoor"},
    {"name": "Neel Iyer", "organization": "Verdant Spaces", "city": "Pune", "state": "Maharashtra", "designation": "Operations Director", "sites": (("Verdant Square", 14800, 71400), ("Verdant Studio", 7200, 34800)), "auditor": "Ananya Nair", "reviewer": "Meera Joshi"},
)


def ident(*parts) -> str:
    return str(uuid.uuid5(NAMESPACE, ":".join(map(str, parts))))


def stamp(year: int, month: int = 1, day: int = 8, hour: int = 9) -> str:
    return datetime(year, month, day, hour, tzinfo=timezone.utc).isoformat()


def record(record_type: str, *parts, **fields) -> dict:
    record_id = ident(record_type, *parts)
    return {"id": record_id, **TAGS, **fields}


def build_dataset(as_of: date | None = None) -> dict[str, list[dict]]:
    """Build synthetic data with the same relationships and shapes as real records."""
    as_of = as_of or date.today()
    data = {name: [] for name in COLLECTIONS}
    for index, company in enumerate(PROFILES, 1):
        for role, person in (("client", company["name"]), ("auditor", company["auditor"]), ("reviewer", company["reviewer"])):
            user = record("user", role, index, role=role, name=person, email=f"{role}{index}@gmail.com",
                public_id=f"{'CLI' if role == 'client' else 'AUD' if role == 'auditor' else 'REV'}-DEMO-{index:03d}",
                active=True, email_verified=True, outbound_email_disabled=True, registration_source="demo_seed",
                organization=company["organization"] if role == "client" else "ClimateWallah Demonstration Team",
                designation=company["designation"] if role == "client" else "Energy Auditor" if role == "auditor" else "Building Assessment Reviewer",
                city=company["city"], phone="", address=f"{company['city']}, {company['state']}, India",
                bio=("Coordinates building performance, evidence collection and year-by-year improvements." if role == "client" else
                     "Reviews utility data, equipment registers and practical energy-saving measures." if role == "auditor" else
                     "Checks building assessment evidence and coordinates clear, actionable review feedback."),
                created_at=stamp(2022), updated_at=stamp(2026, 11, 20))
            if role == "auditor":
                user.update(auditor_status="approved", qualification="Demonstration energy engineering profile", credential=f"DEMO-AUD-{index:03d}", specialization="Commercial buildings and electricity analytics", approved_at=stamp(2022))
            if role == "reviewer":
                user.update(reviewer_status="approved", requires_subscription=False, qualification="Demonstration building assessment profile", specialization="Commercial building evidence review")
            data["users"].append(user)
        client_id, auditor_id, reviewer_id = (ident("user", role, index) for role in ("client", "auditor", "reviewer"))
        for site_no, (site_name, area, base_kwh) in enumerate(company["sites"], 1):
            building = record("building", index, site_no, client_id=client_id, name=site_name, area=area,
                city=company["city"], address=f"Demonstration business district, {company['city']}", kind="Commercial", created_at=stamp(2022))
            data["energy_buildings"].append(building)
            for year in range(2022, 2027):
                audit = record("audit", index, site_no, year, building_id=building["id"], client_id=client_id,
                    auditor_id=auditor_id, name=site_name, city=company["city"], address=building["address"], area=area,
                    start=f"{year}-01", expected=months(f"{year}-01"), reporting_year=year, status="assigned",
                    created_at=stamp(year), updated_at=stamp(year, 11, 20))
                audit_id = audit["id"]
                current_limit = min(10, max(0, as_of.month - 1)) if year == as_of.year else 12 if year < as_of.year else 0
                upload_limit = max(0, current_limit - ((index + site_no) % 3 if year == 2026 else 0))
                audit_bills = []
                for month_no in range(1, upload_limit + 1):
                    # One genuine gap in the historical demo shows the backfill workflow.
                    if (index, site_no, year, month_no) == (2, 2, 2022, 8):
                        continue
                    month = f"{year}-{month_no:02d}"
                    seasonal = (0.88, 0.9, 1.03, 1.14, 1.2, 1.16, 1.11, 1.08, 1.02, 0.96, 0.91, 0.9)[month_no - 1]
                    efficiency = 1 - (year - 2022) * (0.028 + index * 0.004)
                    kwh = round(base_kwh * seasonal * efficiency + site_no * 370 + index * month_no * 63)
                    contract = (320 + index * 80) if site_no == 1 else (180 + index * 45)
                    demand = round(contract * (0.59 + seasonal * 0.15), 2)
                    rate = 7.15 + index * 0.4
                    energy = round(kwh * rate, 2)
                    demand_charge = round(max(contract * 0.75, demand) * 305, 2)
                    duty = round(energy * 0.06, 2)
                    bill_data = normalize({"provider": f"Demonstration Utility {index}", "issuer": "Synthetic data for product demonstration",
                        "customer_name": company["organization"], "tariff": "Illustrative commercial supply", "account": f"DEMO-{index}-{site_no}-METER",
                        "meter": f"MTR-DEMO-{index}{site_no}", "month": month, "bill_number": f"DEMO-{index}{site_no}-{year}{month_no:02d}",
                        "bill_date": f"{month}-28", "due_date": f"{year + (month_no == 12)}-{month_no % 12 + 1:02d}-15",
                        "period_start": f"{month}-01", "period_end": f"{month}-{calendar.monthrange(year, month_no)[1]}",
                        "contract_demand": contract, "recorded_demand": demand, "billed_demand": max(round(contract * 0.75, 2), demand),
                        "demand_unit": "kVA", "kwh": kwh, "kvah": round(kwh / 0.96), "pf": 0.96 if (month_no + index) % 7 else 0.89,
                        "energy_charge": energy, "demand_charge": demand_charge, "electricity_duty": duty, "payable": round(energy + demand_charge + duty, 2),
                        "supply_voltage": "11 kV", "contract_kva": contract, "tod": [{"label": "Peak", "units": round(kwh * .28), "adjustment": 1.2}, {"label": "Normal", "units": round(kwh * .52), "adjustment": 0}, {"label": "Night", "units": kwh - round(kwh * .28) - round(kwh * .52), "adjustment": -.65}]})
                    confirmed = not (year == 2026 and month_no == upload_limit and index != 1)
                    bill = record("bill", index, site_no, year, month_no, audit_id=audit_id, month=month, data=bill_data,
                        confirmed=confirmed, extraction_status="Synthetic sample · confirmed demonstration data" if confirmed else "Synthetic sample · review required",
                        created_at=stamp(year, month_no, 28), confirmed_by=auditor_id if confirmed else None,
                        confirmed_at=stamp(year, month_no, 28) if confirmed else None)
                    # File bytes are generated only for an applied seed; IDs remain stable.
                    bill["file_id"] = hashlib.sha256((bill["id"] + ":pdf").encode()).hexdigest()[:24]
                    bill["sha256"] = hashlib.sha256(sample_bill_pdf(bill, building, company)).hexdigest()
                    audit_bills.append(bill)
                data["energy_bills"].extend(audit_bills)
                result = analyze(audit_bills, audit["expected"], area)
                if result["complete"]:
                    completed_at = stamp(year + 1, 1, 16)
                    audit["completed_at"] = completed_at
                    data["energy_reviews"].append(record("review", audit_id, audit_id=audit_id, building=site_name,
                        auditor_id=auditor_id, auditor_name=company["auditor"], credential=f"DEMO-AUD-{index:03d}", created_at=completed_at,
                        scope="Synthetic demonstration: twelve monthly electricity records and a sample equipment register.",
                        limitations="Demonstration only. No site inspection was performed. This is not a statutory audit or official certification.",
                        observations="Illustrative operating data indicates opportunities to review HVAC scheduling, lighting controls and peak demand. Validate measurements and tariffs before making any investment decision.",
                        analysis=result, bills=[{"month": b["month"], "sha256": b["sha256"], "data": b["data"]} for b in audit_bills]))
                data["energy_audits"].append(audit)
                for asset_no, (equipment, capacity, quantity, annual_kwh) in enumerate((("Variable refrigerant flow AC", "12 HP", 6 + index, 14600), ("LED lighting", "32 W", 80 + site_no * 20, 142), ("Water circulation pump", "7.5 kW", 3 + site_no, 13500)), 1):
                    data["energy_assets"].append(record("asset", audit_id, asset_no, audit_id=audit_id, tag=f"{('HVAC','LIGHT','PUMP')[asset_no-1]}-{asset_no:02d}",
                        equipment=equipment, capacity=capacity, quantity=quantity, annual_kwh=annual_kwh, brand="Demonstration asset", model="Illustrative equipment", stars=None,
                        source="Synthetic equipment register, not an official BEE label", rating_status="user_supplied_not_officially_verified", confirmed_by=client_id, created_at=stamp(year, 2)))
                if year >= 2025:
                    for action_no, title in enumerate(("Align HVAC schedules with occupancy", "Review peak demand and interval metering", "Extend lighting controls to low-occupancy zones"), 1):
                        data["energy_actions"].append(record("action", audit_id, action_no, audit_id=audit_id, title=title,
                            priority=("high", "medium", "low")[action_no-1], owner=company["name"], deadline=f"{year}-12-{10 + action_no:02d}",
                            status="completed" if year < 2026 else ("in_progress", "under_review", "proposed")[(action_no + index) % 3],
                            annual_saving_inr=(35000 + index * 14000) * action_no, investment_inr=(60000 + site_no * 12000) * action_no,
                            created_at=stamp(year, 9, 5), created_by=auditor_id))
                    inputs = {"quantity": 80 + site_no * 20, "old_annual_kwh": 245, "new_annual_kwh": 142, "marginal_rate": rate if audit_bills else 8.0, "investment": 125000 + index * 18000}
                    data["energy_scenarios"].append(record("scenario", audit_id, audit_id=audit_id, kind="equipment", title="Lighting controls · illustrative scenario", inputs=inputs,
                        result=equipment_scenario(**inputs), actor_id=auditor_id, created_at=stamp(year, 9, 6)))
                if year == 2026:
                    remaining = result["missing_months"]
                    if remaining:
                        data["energy_requests"].append(record("request", audit_id, audit_id=audit_id, months=remaining[:3], reason="Please add the available electricity bills and confirm the pending extracted values before the review.", created_at=stamp(year, 11, 21)))
                    slot = datetime.combine(as_of + timedelta(days=index + site_no + 1), datetime.min.time(), tzinfo=timezone.utc).replace(hour=5, minute=30).isoformat()
                    data["energy_visits"].append(record("visit", audit_id, audit_id=audit_id, purpose="Metering walk-through and HVAC operating schedule review", slots=[slot], selected=slot if site_no == 1 else None, status="confirmed" if site_no == 1 else "proposed", created_at=stamp(2026, 11, 22)))
                    for m_no, (role, text) in enumerate((("auditor", "The uploaded bills are reviewed. Please confirm the remaining month and attach the HVAC operating schedule."), ("client", "The facilities team is compiling the schedule. The current meter register is ready for the site walk-through.")), 1):
                        data["energy_messages"].append(record("message", audit_id, m_no, audit_id=audit_id, role=role, text=text, created_at=stamp(year, 11, 23, 8 + m_no)))
                data["energy_events"].append(record("event", audit_id, audit_id=audit_id, actor_id=auditor_id, event="Demonstration audit assigned", created_at=stamp(year, 1, 12)))
            for year in ((2024, 2025, 2026) if site_no == 1 else (2026,)):
                project = build_project(index, site_no, year, company, building, client_id, reviewer_id)
                data["certification_projects"].append(project)
        for role in ("client", "auditor", "reviewer"):
            uid = ident("user", role, index)
            audit_id = ident("audit", index, 1, 2026)
            project_id = ident("project", index, 1, 2026)
            base = "/portal" if role == "client" else "/auditor" if role == "auditor" else "/reviewer"
            notices = (("Evidence request updated", "The remaining electricity months are ready for your attention.", f"{base}/energy?audit={audit_id}"),
                       ("Site visit scheduled", f"Your {company['sites'][0][0]} site visit has a proposed time.", f"{base}/energy?audit={audit_id}"),
                       ("Annual workspace ready", "Review your buildings, annual records and the current action plan.", f"{base}/dashboard" if role == "client" else "/auditor"))
            if role == "reviewer":
                notices = (("New building assessment assigned", f"{company['sites'][0][0]} is ready for evidence review.", f"/reviewer/projects/{project_id}"),
                           ("Assessment evidence updated", "The client has added operating details for the current review.", f"/reviewer/projects/{project_id}"),
                           ("Review workspace ready", "Your assigned projects and annual review activity are available.", "/reviewer/dashboard"))
            for n, (title, message, href) in enumerate(notices):
                data["notifications"].append(record("notification", role, index, n, user_id=uid, key=f"demo-{role}-{index}-{n}", title=title, message=message, href=href,
                    level="info" if n else "success", read=n == 2, created_at=stamp(2026, 11, 26 - n)))
    return data


def build_project(index, site_no, year, company, building, client_id, reviewer_id):
    template = copy.deepcopy(view_template("Commercial", "owner"))
    statuses = ("under_review", "changes_requested", "forwarded")
    status = statuses[index - 1] if year == 2026 and site_no == 1 else "draft" if site_no == 2 else "forwarded"
    responses, recommendations = {}, {}
    for category in template["categories"]:
        for criterion in category["criteria"]:
            maximum = criterion["max_points"]
            points = round(maximum * (0.58 + index * .06), 1)
            note = "Illustrative response for a product demonstration; replace with measured data and verified evidence for a live assessment."
            responses[criterion["id"]] = {"met": status != "draft", "claimed_points": points if status != "draft" else 0, "comment": note}
            if status != "draft":
                recommendations[criterion["id"]] = {"met": True, "recommended_points": max(0, points - .2), "comment": "Sample review: verify the supporting measurement or document before a final decision."}
    created = stamp(year, 3 if site_no == 1 else 10, 12)
    return record("project", index, site_no, year, client_id=client_id, reviewer_id=reviewer_id if status != "draft" else None,
        building_id=building["id"], reporting_year=year, name=f"{building['name']} · Building Assessment {year}", project_type="Commercial", certification_type="IGBC", occupancy_type="owner",
        building_info={"space_title": building["name"], "occupancy_category": "Office", "construction_type": "Existing Building", "built_up_area": building["area"], "built_up_unit": "sq.m", "target_area": building["area"], "target_unit": "sq.m", "num_buildings": 1, "num_floors": 6 + index, "permanent_occupancy": 400 + index * 150},
        location={"city": company["city"], "state": company["state"], "country": "India", "address": building["address"]}, privacy="private", settings={}, team=[], media=[], evidence={},
        rating_system_id=template["id"], template_snapshot=template, under_configuration=False, status=status, responses=responses, reviewer_recommendations=recommendations,
        completed_categories=[c["id"] for c in template["categories"]] if status != "draft" else [], current_category_index=5 if status != "draft" else 0, version=1 if status != "draft" else 0,
        snapshots=[], review_payment={"status": "demo_waived", "provider": "demonstration", "amount_paise": 0},
        reviewer_comment="Demonstration assessment. Please add the ventilation schedule and supporting meter data." if status == "changes_requested" else "Synthetic evidence review; awaiting a live assessment before any final decision.",
        created_at=created, updated_at=stamp(year, 11, 22), submitted_at=stamp(year, 4, 12) if status != "draft" else None,
        forwarded_at=stamp(year, 11, 18) if status == "forwarded" else None,
        timeline=[{"event": "Demonstration project created", "from": None, "to": "draft", "actor": company["name"], "at": created}, {"event": "Demonstration review stage", "from": "draft", "to": status, "actor": company["reviewer"], "at": stamp(year, 11, 22)}])


def sample_bill_pdf(bill, building, company) -> bytes:
    from reportlab.pdfgen import canvas
    from reportlab.lib.colors import HexColor
    output = io.BytesIO()
    pdf = canvas.Canvas(output, pagesize=(595, 842), invariant=1)
    pdf.setTitle("ClimateWallah synthetic electricity bill")
    pdf.setFillColor(HexColor("#142c2a")); pdf.rect(0, 725, 595, 117, fill=1, stroke=0)
    pdf.setFillColor(HexColor("#ffffff")); pdf.setFont("Helvetica-Bold", 23); pdf.drawString(42, 788, "ClimateWallah")
    pdf.setFont("Helvetica", 11); pdf.drawString(42, 761, "SYNTHETIC ELECTRICITY BILL | PRODUCT DEMONSTRATION")
    pdf.setFillColor(HexColor("#172033")); pdf.setFont("Helvetica-Bold", 17); pdf.drawString(42, 683, building["name"])
    pdf.setFont("Helvetica", 11); pdf.drawString(42, 660, company["organization"] + " | " + company["city"])
    rows = (("Consumption month", bill["month"]), ("Demo account", bill["data"]["account"]), ("Bill reference", bill["data"]["bill_number"]),
            ("Consumption", f"{bill['data']['kwh']:,.0f} kWh"), ("Recorded demand", f"{bill['data']['recorded_demand']:,.2f} kVA"),
            ("Power factor", str(bill["data"]["pf"])), ("Energy charges", f"INR {bill['data']['energy_charge']:,.2f}"),
            ("Demand charges", f"INR {bill['data']['demand_charge']:,.2f}"), ("Illustrative bill amount", f"INR {bill['data']['payable']:,.2f}"))
    for index, (label, value) in enumerate(rows):
        y = 612 - index * 37
        pdf.setStrokeColor(HexColor("#dce6e5")); pdf.line(42, y-12, 553, y-12)
        pdf.setFont("Helvetica", 11); pdf.drawString(42, y, label)
        pdf.setFont("Helvetica-Bold", 11); pdf.drawRightString(553, y, value)
    pdf.setFillColor(HexColor("#475569")); pdf.setFont("Helvetica", 10)
    for index, line in enumerate(("This document is fictional and is not issued by an electricity supplier.", "No payment is due. Rates and measurements are illustrative only.", "Do not use it for reimbursement, compliance, financing or an investment decision.")):
        pdf.drawString(42, 190 - 18 * index, line)
    pdf.showPage(); pdf.save()
    return output.getvalue()


class DemoCollision(RuntimeError):
    pass


def is_owned(document: dict | None) -> bool:
    return bool(document and document.get("is_demo") is True and document.get("demo_batch_id") == DEMO_BATCH_ID)


def collision_query(collection: str, doc: dict) -> dict:
    clauses = [{"id": doc["id"]}, {"_id": doc["id"]}]
    if collection == "users":
        clauses += [{"email": {"$regex": "^" + re.escape(doc["email"]) + "$", "$options": "i"}}, {"public_id": doc["public_id"]}]
    if collection == "energy_bills":
        clauses += [{"audit_id": doc["audit_id"], "month": doc["month"]}, {"audit_id": doc["audit_id"], "sha256": doc["sha256"]}]
    if collection == "energy_assets":
        clauses += [{"audit_id": doc["audit_id"], "tag": doc["tag"]}]
    if collection == "notifications":
        clauses += [{"user_id": doc["user_id"], "key": doc["key"]}]
    return {"$or": clauses}


async def preflight(database, dataset):
    for doc in dataset["users"]:
        if await database.admins.find_one({"$or": [{"email": {"$regex": "^" + re.escape(doc["email"]) + "$", "$options": "i"}}, {"id": doc["id"]}, {"login_id": doc["email"]}, {"login_id": doc["public_id"]}]}):
            raise DemoCollision(f"An administrator already uses the identity {doc['email']}; nothing was changed.")
    for collection, docs in dataset.items():
        for doc in docs:
            matches = await database[collection].find(collision_query(collection, doc)).to_list(20)
            for old in matches:
                if not is_owned(old) or old.get("id") != doc["id"]:
                    raise DemoCollision(f"Existing non-demo or conflicting record in {collection}: {doc['id']}; nothing was changed.")
    from bson import ObjectId
    for bill in dataset["energy_bills"]:
        old = await database["energy_files.files"].find_one({"_id": ObjectId(bill["file_id"])})
        if old and not is_owned(old.get("metadata")):
            raise DemoCollision("A sample file ID conflicts with an existing file; nothing was changed.")


async def apply_seed(database, dataset, passwords: dict[str, str], reset_passwords: bool = False) -> dict:
    await preflight(database, dataset)
    import bcrypt
    from bson import ObjectId
    from motor.motor_asyncio import AsyncIOMotorGridFSBucket
    bucket = AsyncIOMotorGridFSBucket(database, bucket_name="energy_files")
    inserted = {name: 0 for name in COLLECTIONS}
    hashes = {role: bcrypt.hashpw(password.encode(), bcrypt.gensalt()).decode() for role, password in passwords.items()}
    buildings = {b["id"]: b for b in dataset["energy_buildings"]}
    audits = {a["id"]: a for a in dataset["energy_audits"]}
    client_company = {ident("user", "client", i): p for i, p in enumerate(PROFILES, 1)}
    for collection, docs in dataset.items():
        for source in docs:
            doc = copy.deepcopy(source)
            old = await database[collection].find_one({"id": doc["id"]})
            if old:
                if not is_owned(old):
                    raise DemoCollision(f"Concurrent record collision in {collection}; stop and rerun the read-only plan.")
                if collection == "users" and reset_passwords:
                    await database.users.update_one({"id": doc["id"], **TAGS}, {"$set": {"password_hash": hashes[doc["role"]]}})
                continue
            if collection == "users":
                doc["password_hash"] = hashes[doc["role"]]
            if collection == "energy_bills":
                fid = ObjectId(doc["file_id"])
                if not await database["energy_files.files"].find_one({"_id": fid}):
                    audit = audits[doc["audit_id"]]
                    raw = sample_bill_pdf(doc, buildings[audit["building_id"]], client_company[audit["client_id"]])
                    await bucket.upload_from_stream_with_id(fid, f"sample-{doc['month']}.pdf", raw, metadata={**TAGS, "audit_id": doc["audit_id"], "bill_id": doc["id"], "content_type": "application/pdf"})
            # Deterministic _id also makes retry after interruption safe.
            doc["_id"] = doc["id"]
            result = await database[collection].update_one({"_id": doc["id"], **TAGS}, {"$setOnInsert": doc}, upsert=True)
            inserted[collection] += int(result.upserted_id is not None)
    return inserted


async def cleanup_plan(database) -> dict:
    """Never infer ownership from an email, role, prefix or collection name."""
    counts = {name: await database[name].count_documents(TAGS) for name in CLEANUP_COLLECTIONS}
    from app.core.config import GRIDFS_BUCKET
    for bucket_name in sorted({"energy_files", GRIDFS_BUCKET}):
        counts[f"{bucket_name}.files"] = await database[f"{bucket_name}.files"].count_documents({"metadata.is_demo": True, "metadata.demo_batch_id": DEMO_BATCH_ID})
    return counts


async def cleanup(database, apply: bool = False) -> dict:
    plan = await cleanup_plan(database)
    if not apply:
        return plan
    # An admin may have linked a real record to a demonstration person/building.
    # Refuse deletion rather than damaging that real record or leaving it dangling.
    refs = [("users", "id", ("client_id", "auditor_id", "reviewer_id", "user_id", "owner_id", "created_by", "actor_id")),
            ("energy_buildings", "id", ("building_id",)), ("energy_audits", "id", ("audit_id",)),
            ("certification_projects", "id", ("project_id",))]
    inspect = (*CLEANUP_COLLECTIONS, "payment_orders", "reviewer_earnings", "payouts")
    from app.core.config import GRIDFS_BUCKET
    bucket_names = sorted({"energy_files", GRIDFS_BUCKET})
    file_scope = {"metadata.is_demo": True, "metadata.demo_batch_id": DEMO_BATCH_ID}
    for source, key, fields in refs:
        ids = [d[key] for d in await database[source].find(TAGS, {key: 1}).to_list(None)]
        if not ids:
            continue
        for name in inspect:
            query = {"$and": [{"$or": [{field: {"$in": ids}} for field in fields]}, {"$nor": [TAGS]}]}
            if await database[name].find_one(query):
                raise DemoCollision(f"Cleanup paused: {name} contains an untagged record linked to this demo. Review and tag that demo record explicitly before retrying.")
        for bucket_name in bucket_names:
            query = {"$and": [{"$or": [{f"metadata.{field}": {"$in": ids}} for field in fields]}, {"$nor": [file_scope]}]}
            if await database[f"{bucket_name}.files"].find_one(query):
                raise DemoCollision(f"Cleanup paused: {bucket_name} contains an untagged file linked to this demo. Review its ownership before retrying.")
    from motor.motor_asyncio import AsyncIOMotorGridFSBucket
    for bucket_name in bucket_names:
        bucket = AsyncIOMotorGridFSBucket(database, bucket_name=bucket_name)
        files = await database[f"{bucket_name}.files"].find(file_scope, {"_id": 1}).to_list(None)
        for file in files:
            await bucket.delete(file["_id"])
    for name in reversed(CLEANUP_COLLECTIONS):
        await database[name].delete_many(TAGS)
    return plan


def read_passwords() -> dict[str, str]:
    passwords = {}
    for role in ("client", "auditor", "reviewer"):
        key = f"CW_DEMO_{role.upper()}_PASSWORD"
        value = os.getenv(key) or getpass.getpass(f"Password for the three demo {role} accounts: ")
        if not 8 <= len(value.encode()) <= 72:
            raise ValueError(f"{key} must contain 8–72 bytes.")
        passwords[role] = value
    return passwords


async def run(args):
    from dotenv import load_dotenv
    from motor.motor_asyncio import AsyncIOMotorClient
    load_dotenv(Path(__file__).with_name(".env"))
    if not os.getenv("MONGO_URL") or not os.getenv("DB_NAME"):
        raise ValueError("Set MONGO_URL and DB_NAME (or use backend/python/.env) before running this command.")
    if args.apply and os.getenv("CW_DEMO_SEED_ENABLED", "").lower() != "true":
        raise ValueError("Set CW_DEMO_SEED_ENABLED=true for an intentional demo write or cleanup.")
    client = AsyncIOMotorClient(os.environ["MONGO_URL"], serverSelectionTimeoutMS=5000)
    try:
        database = client[os.environ["DB_NAME"]]
        await database.command("ping")
        if args.action == "cleanup":
            counts = await cleanup(database, args.apply)
        else:
            dataset = build_dataset(args.as_of)
            await preflight(database, dataset)
            counts = await apply_seed(database, dataset, read_passwords(), args.reset_passwords) if args.apply else {name: len(docs) for name, docs in dataset.items()}
        print(json.dumps({"database": database.name, "demo_batch_id": DEMO_BATCH_ID, "action": args.action, "applied": args.apply, "counts": counts}, indent=2))
        if args.action == "seed" and args.apply:
            print("Demo identities are ready. Existing demo records were preserved. No email or external API was called.")
            for email in sorted(DEMO_EMAILS):
                print(email)
    finally:
        client.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("seed", "cleanup"))
    parser.add_argument("--apply", action="store_true", help="Write after preflight; omitted means read-only plan")
    parser.add_argument("--as-of", type=date.fromisoformat, default=date.today(), help="ISO snapshot date for visit scheduling")
    parser.add_argument("--reset-passwords", action="store_true", help="Explicitly reset only this batch's existing demonstration passwords")
    args = parser.parse_args()
    if args.reset_passwords and (not args.apply or args.action != "seed"):
        parser.error("--reset-passwords requires seed --apply")
    try:
        asyncio.run(run(args))
    except (DemoCollision, ValueError) as exc:
        print(str(exc), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
