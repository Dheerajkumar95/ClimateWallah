"""Private account, notification and year-based workspace views.

The dashboard is a projection of existing workflow records, not a second data
store. Billing periods are selected by consumption month; project cohorts use
their explicit reporting year, falling back to creation year for older records.
"""
import asyncio
import io
import math
import re
import uuid
import warnings
from collections import defaultdict
from datetime import datetime, timezone
from typing import Literal
from urllib.parse import quote, urlsplit

from fastapi import APIRouter, Depends, File, HTTPException, Query, Response, UploadFile
from PIL import Image, ImageOps, UnidentifiedImageError
from pydantic import BaseModel, ConfigDict, Field, field_validator

from database import db
from portal_auth import require_role, require_role_write
from app.energy.engine import months as energy_months


router = APIRouter(prefix="/api/workspace", tags=["Workspace"])
read = require_role("admin", "client", "auditor", "reviewer")
write = require_role_write("admin", "client", "auditor", "reviewer")
MAX_AVATAR_BYTES = 2 * 1024 * 1024
PROFILE_FIELDS = ("name", "phone", "organization", "designation", "city", "address", "bio")
AUDIT_PROJECTION = {key: 1 for key in (
    "id", "name", "city", "area", "start", "expected", "building_id", "status",
    "client_id", "auditor_id", "created_at", "updated_at", "is_demo",
)}
AUDIT_PROJECTION["_id"] = 0
PROJECT_PROJECTION = {key: 1 for key in (
    "id", "name", "project_type", "certification_type", "status", "created_at",
    "updated_at", "submitted_at", "reporting_year", "building_id", "client_id", "reviewer_id", "is_demo",
)}
PROJECT_PROJECTION["_id"] = 0


def now_iso():
    return datetime.now(timezone.utc).isoformat()


def stamp(value):
    return value.isoformat() if isinstance(value, datetime) else value


def profile_view(user):
    """Explicit allowlist: encrypted payout data and secrets never leave here."""
    result = {key: user.get(key) or "" for key in PROFILE_FIELDS}
    result["organization"] = user.get("organization") or user.get("company") or ""
    result.update({key: user.get(key) for key in ("id", "role", "email", "public_id")})
    result.update(
        created_at=stamp(user.get("created_at")),
        is_demo=user.get("is_demo") is True,
        email_verified=user.get("email_verified") is True,
        account_status=user.get("auditor_status") or user.get("reviewer_status") or "active",
        avatar_url=("/api/workspace/profile/avatar?version=" + quote(str(user["avatar_version"]), safe=""))
        if user.get("avatar_version") else None,
    )
    return result


class ProfileUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: str | None = Field(default=None, min_length=2, max_length=150)
    phone: str | None = Field(default=None, max_length=30)
    organization: str | None = Field(default=None, max_length=180)
    designation: str | None = Field(default=None, max_length=120)
    city: str | None = Field(default=None, max_length=100)
    address: str | None = Field(default=None, max_length=500)
    bio: str | None = Field(default=None, max_length=1000)

    @field_validator("*", mode="before")
    @classmethod
    def trim_text(cls, value):
        if value is None:
            raise ValueError("Use an empty string to clear an optional field")
        if not isinstance(value, str):
            raise ValueError("Expected text")
        value = value.strip()
        if "\x00" in value:
            raise ValueError("Invalid text")
        return value

    @field_validator("phone")
    @classmethod
    def phone_text(cls, value):
        if value and not re.fullmatch(r"[+0-9() .-]{6,30}", value):
            raise ValueError("Enter a valid phone number")
        return value


def account_collection(user):
    return db.admins if user["role"] == "admin" else db.users


@router.get("/profile")
async def get_profile(user=Depends(read)):
    return profile_view(user)


@router.put("/profile")
async def update_profile(data: ProfileUpdate, user=Depends(write)):
    values = data.model_dump(exclude_unset=True)
    if values:
        values["profile_updated_at"] = now_iso()
        result = await account_collection(user).update_one({"id": user["id"]}, {"$set": values})
        if not result.matched_count:
            raise HTTPException(404, "Account not found")
    return profile_view({**user, **values})


def normalize_avatar(raw):
    """Decode untrusted files and re-encode a fresh raster without metadata."""
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            with Image.open(io.BytesIO(raw)) as original:
                if original.format not in {"JPEG", "PNG", "WEBP"}:
                    raise ValueError("Upload a JPEG, PNG or WebP image")
                if original.width * original.height > 16_000_000 or getattr(original, "n_frames", 1) != 1:
                    raise ValueError("Use a still image no larger than 16 megapixels")
                original.load()
                oriented = ImageOps.exif_transpose(original)
                oriented.thumbnail((256, 256), Image.Resampling.LANCZOS)
                converted = oriented.convert("RGBA")
                clean = Image.new("RGBA", converted.size)
                clean.paste(converted)
                output = io.BytesIO()
                clean.save(output, format="PNG", optimize=True)
                return output.getvalue()
    except (UnidentifiedImageError, OSError, SyntaxError, Image.DecompressionBombError, Image.DecompressionBombWarning) as exc:
        raise ValueError("The file is not a supported image") from exc


@router.post("/profile/avatar")
async def upload_avatar(file: UploadFile = File(...), user=Depends(write)):
    raw = await file.read(MAX_AVATAR_BYTES + 1)
    if len(raw) > MAX_AVATAR_BYTES:
        raise HTTPException(413, "Profile photo must be 2 MB or smaller")
    try:
        png = await asyncio.to_thread(normalize_avatar, raw)
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc
    version = uuid.uuid4().hex
    demo_tags = {"is_demo": True, "demo_batch_id": user["demo_batch_id"]} if user.get("is_demo") and user.get("demo_batch_id") else {}
    await db.profile_avatars.update_one(
        {"user_id": user["id"], "role": user["role"]},
        {"$set": {"data": png, "version": version, "updated_at": now_iso(), **demo_tags}}, upsert=True,
    )
    await account_collection(user).update_one({"id": user["id"]}, {"$set": {"avatar_version": version}})
    return profile_view({**user, "avatar_version": version})


@router.get("/profile/avatar")
async def get_avatar(user=Depends(read)):
    photo = await db.profile_avatars.find_one({"user_id": user["id"], "role": user["role"]}, {"data": 1})
    if not photo:
        raise HTTPException(404, "No profile photo")
    return Response(bytes(photo["data"]), media_type="image/png", headers={
        "Cache-Control": "private, no-store", "X-Content-Type-Options": "nosniff",
        "Content-Disposition": 'inline; filename="profile-photo.png"',
    })


@router.delete("/profile/avatar")
async def delete_avatar(user=Depends(write)):
    await db.profile_avatars.delete_many({"user_id": user["id"], "role": user["role"]})
    await account_collection(user).update_one({"id": user["id"]}, {"$unset": {"avatar_version": ""}})
    return profile_view({**user, "avatar_version": None})


def safe_href(value, role):
    if not isinstance(value, str) or not value.startswith("/") or value.startswith("//") or "\\" in value:
        return None
    parts = urlsplit(value)
    if parts.scheme or parts.netloc or any(ord(c) < 32 for c in value):
        return None
    prefix = {"admin": "/admin", "client": "/portal", "auditor": "/auditor", "reviewer": "/reviewer"}.get(role)
    if not prefix or not (parts.path == prefix or parts.path.startswith(prefix + "/")):
        return None
    return value


def notification_view(item, role):
    return {
        "id": item.get("id"), "title": item.get("title") or "Workspace update",
        "message": item.get("message") or "", "read": item.get("read") is True,
        "level": item.get("level") or "info", "created_at": stamp(item.get("created_at")),
        "href": safe_href(item.get("href") or item.get("link"), role),
    }


@router.get("/notifications")
async def notifications(unread_only: bool = False, limit: int = Query(30, ge=1, le=100), user=Depends(read)):
    query = {"user_id": user["id"]}
    unread_query = {**query, "read": {"$ne": True}}
    documents = await db.notifications.find(unread_query if unread_only else query, {"_id": 0}).sort("created_at", -1).to_list(limit)
    unread_count = await db.notifications.count_documents(unread_query)
    return {"items": [notification_view(item, user["role"]) for item in documents], "unread_count": unread_count}


@router.post("/notifications/read-all")
async def read_all_notifications(user=Depends(write)):
    result = await db.notifications.update_many({"user_id": user["id"], "read": {"$ne": True}}, {"$set": {"read": True, "read_at": now_iso()}})
    return {"ok": True, "updated": result.modified_count}


@router.post("/notifications/{notification_id}/read")
async def read_notification(notification_id: str, user=Depends(write)):
    result = await db.notifications.update_one({"id": notification_id, "user_id": user["id"]}, {"$set": {"read": True, "read_at": now_iso()}})
    if not result.matched_count:
        raise HTTPException(404, "Notification not found")
    return {"ok": True}


def period_months(year, period):
    return energy_months(f"{year:04d}-{'04' if period == 'financial' else '01'}")


def audit_months(audit):
    expected = audit.get("expected")
    if isinstance(expected, list):
        return sorted({m for m in expected if isinstance(m, str) and re.fullmatch(r"\d{4}-(0[1-9]|1[0-2])", m)})
    try:
        return energy_months(audit.get("start"))
    except ValueError:
        return []


def year_for_month(month, period):
    return int(month[:4]) - (1 if period == "financial" and int(month[5:7]) < 4 else 0)


def project_year(project, period):
    explicit = project.get("reporting_year")
    if isinstance(explicit, int) and not isinstance(explicit, bool) and 1900 <= explicit <= 9998:
        return explicit
    created = str(stamp(project.get("created_at")) or "")[:7]
    return year_for_month(created, period) if re.fullmatch(r"\d{4}-(0[1-9]|1[0-2])", created) else None


def finite_amount(value):
    if isinstance(value, bool) or value is None:
        return None
    try:
        value = float(value)
        return value if math.isfinite(value) and value >= 0 else None
    except (ValueError, TypeError, OverflowError):
        return None


def supply_volts(raw):
    """Only use explicit units. A bare '11' could be volts or kilovolts."""
    if not isinstance(raw, str) or len(raw) > 250:
        return None
    match = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)\s*(k?v(?:olts?)?)", raw.strip(), re.I)
    if not match:
        return None
    value = float(match[1]) * (1000 if match[2].lower().startswith("k") else 1)
    return value if math.isfinite(value) and value > 0 else None


def energy_href(role, audit_id):
    prefix = {"client": "/portal/energy", "auditor": "/auditor/energy", "admin": "/admin/energy"}.get(role)
    return prefix + "?audit=" + quote(str(audit_id), safe="") if prefix else None


def rollup_energy(audits, bills, selected_months, role, reviewed_audits=None):
    """Coverage is per audit-month; physical duplicate bills are summed once."""
    reviewed_audits = reviewed_audits or set()
    month_set = set(selected_months)
    audit_by_id = {a["id"]: a for a in audits}
    by_audit_month = {}
    for bill in bills:
        if bill.get("audit_id") not in audit_by_id or bill.get("month") not in month_set:
            continue
        key = (bill["audit_id"], bill["month"])
        existing = by_audit_month.get(key)
        if existing is None or str(bill.get("confirmed_at") or bill.get("created_at") or "") > str(existing.get("confirmed_at") or existing.get("created_at") or ""):
            by_audit_month[key] = bill
    monthly = {m: {"month": m, "label": datetime.strptime(m, "%Y-%m").strftime("%b"), "kwh": None, "payable": None, "confirmed": 0, "expected": 0, "coverage": 0, "kwh_records": 0, "payable_records": 0} for m in selected_months}
    rows = []
    seen = set()
    duplicate_count = 0
    invalid_account_audits = 0
    for audit in audits:
        expected = [m for m in audit_months(audit) if m in month_set]
        pairs = [(m, by_audit_month.get((audit["id"], m))) for m in expected]
        valid = [(m, b) for m, b in pairs if b and b.get("confirmed") and (b.get("data") or {}).get("month") == m]
        accounts = {str(b["data"].get("account")) for _, b in valid if b["data"].get("account")}
        amounts_valid = len(accounts) <= 1
        if not amounts_valid:
            invalid_account_audits += 1
        month_status = []
        for month, bill in pairs:
            good = bool(bill and bill.get("confirmed") and (bill.get("data") or {}).get("month") == month)
            month_status.append({"month": month, "status": "confirmed" if good else "uploaded" if bill else "missing"})
            monthly[month]["expected"] += 1
            if not good:
                continue
            monthly[month]["confirmed"] += 1
            if not amounts_valid:
                continue
            data = bill["data"]
            # File hash is the strongest identity. Where unavailable, use the
            # same client's meter/account/month; never merge across customers.
            owner = audit.get("client_id") or audit["id"]
            identity = (owner, "sha", bill["sha256"]) if bill.get("sha256") else (
                (owner, "account", data["account"], data.get("meter"), month)
                if data.get("account") else (audit["id"], "month", month)
            )
            if identity in seen:
                duplicate_count += 1
                continue
            seen.add(identity)
            # Keep ranges across supplies, never add voltages across meters.
            volts = supply_volts(data.get("supply_voltage"))
            if volts is not None:
                point = monthly[month]
                point["voltage_min"] = min(point.get("voltage_min", volts), volts)
                point["voltage_max"] = max(point.get("voltage_max", volts), volts)
                point["voltage_records"] = point.get("voltage_records", 0) + 1
            for source, count_key in (("kwh", "kwh_records"), ("payable", "payable_records")):
                amount = finite_amount(data.get(source))
                if amount is not None:
                    monthly[month][source] = (monthly[month][source] or 0) + amount
                    monthly[month][count_key] += 1
        rows.append({
            "id": audit["id"], "name": audit.get("name") or "Energy audit", "city": audit.get("city") or "",
            "building_id": audit.get("building_id"), "start": audit.get("start"),
            "is_demo": audit.get("is_demo") is True,
            "status": "reviewed" if audit["id"] in reviewed_audits else audit.get("status", "draft"),
            "expected_bills": len(expected), "uploaded_bills": sum(b is not None for _, b in pairs),
            "confirmed_bills": len(valid), "missing_months": [m for m, b in pairs if not b],
            "month_status": month_status, "href": energy_href(role, audit["id"]),
        })
    for month in monthly.values():
        month["coverage"] = round(month["confirmed"] / month["expected"] * 100) if month["expected"] else 0
        for key in ("kwh", "payable"):
            if month[key] is not None:
                month[key] = round(month[key], 2)
    return rows, list(monthly.values()), {"duplicate_bills_excluded": duplicate_count, "mixed_account_audits_excluded": invalid_account_audits}


async def collect(collection, query, projection=None):
    # Metadata-only cursors avoid arbitrary to_list caps that silently change
    # dashboard totals as a portfolio grows.
    return [document async for document in collection.find(query, projection)]


DASHBOARD_CARDS = {
    "client": ("energy", "certification", "verified", "bills"),
    "reviewer": ("assigned", "waiting", "submitted", "completion"),
    "auditor": ("audits", "reports", "coverage", "visits"),
    "admin": ("leads", "bookings", "enquiries", "assessments", "finder", "followups",
              "projects", "services", "industries", "team", "posts", "downloads"),
}


class DashboardPreferences(BaseModel):
    model_config = ConfigDict(extra="forbid")
    order: list[str] = Field(default_factory=list, max_length=12)
    hidden: list[str] = Field(default_factory=list, max_length=12)
    density: Literal["comfortable", "compact"] = "comfortable"

    def for_role(self, role):
        allowed = DASHBOARD_CARDS[role]
        for keys in (self.order, self.hidden):
            if len(set(keys)) != len(keys) or not set(keys).issubset(allowed):
                raise HTTPException(422, "Choose distinct dashboard cards for this account.")
        return self.model_dump()


def dashboard_preferences(user, role):
    try:
        return DashboardPreferences.model_validate(user.get("dashboard_preferences") or {}).for_role(role)
    except (ValueError, HTTPException):
        return DashboardPreferences().model_dump()


@router.put("/dashboard/preferences")
async def save_dashboard_preferences(data: DashboardPreferences, user=Depends(write)):
    preferences = data.for_role(user["role"])
    result = await account_collection(user).update_one(
        {"id": user["id"]}, {"$set": {"dashboard_preferences": preferences}})
    if not result.matched_count:
        raise HTTPException(404, "Account not found")
    return preferences


@router.get("/dashboard")
async def dashboard(
    year: int = Query(default_factory=lambda: datetime.now(timezone.utc).year, ge=1900, le=9998),
    period: Literal["calendar", "financial"] = "calendar",
    building_id: str | None = Query(None, max_length=150),
    user=Depends(read),
):
    role = user["role"]
    energy_query = {} if role == "admin" else {"client_id" if role == "client" else "auditor_id": user["id"]}
    if role == "reviewer" or (role == "auditor" and user.get("auditor_status") != "approved"):
        energy_query = {"id": {"$in": []}}
    project_query = {} if role == "admin" else {"reviewer_id" if role == "reviewer" else "client_id": user["id"]}
    if role == "auditor":
        project_query = {"id": {"$in": []}}
    energy_query["status"] = {"$ne": "deleted"}
    project_query["status"] = {"$ne": "deleted"}
    all_audits, all_projects = await asyncio.gather(
        collect(db.energy_audits, energy_query, AUDIT_PROJECTION),
        collect(db.certification_projects, project_query, PROJECT_PROJECTION),
    )
    if role == "admin":
        building_query = {}
    elif role == "client":
        building_query = {"client_id": user["id"]}
    else:
        building_query = {"id": {"$in": list({a["building_id"] for a in all_audits + all_projects if a.get("building_id")})}}
    buildings = await collect(db.energy_buildings, building_query, {"_id": 0, "id": 1, "name": 1, "city": 1, "kind": 1, "area": 1, "is_demo": 1})
    buildings.sort(key=lambda x: str(x.get("name") or "").casefold())
    if building_id and not any(b.get("id") == building_id for b in buildings):
        raise HTTPException(404, "Building not found")
    selected_months = period_months(year, period)
    month_set = set(selected_months)
    years = {datetime.now(timezone.utc).year, year}
    for audit in all_audits:
        years.update(year_for_month(m, period) for m in audit_months(audit))
    years.update(y for p in all_projects if (y := project_year(p, period)) is not None)
    audits = [a for a in all_audits if month_set.intersection(audit_months(a)) and (not building_id or a.get("building_id") == building_id)]
    audits.sort(key=lambda a: str(a.get("start") or ""), reverse=True)
    projects = [p for p in all_projects if project_year(p, period) == year and (not building_id or p.get("building_id") == building_id)]
    projects.sort(key=lambda p: str(stamp(p.get("updated_at") or p.get("created_at")) or ""), reverse=True)
    ids = [a["id"] for a in audits]
    scope = {"audit_id": {"$in": ids}}
    bills, reviews, actions, visits = await asyncio.gather(
        collect(db.energy_bills, {**scope, "month": {"$in": selected_months}}, {"_id": 0, "audit_id": 1, "month": 1, "confirmed": 1, "created_at": 1, "confirmed_at": 1, "sha256": 1, "data.month": 1, "data.account": 1, "data.meter": 1, "data.kwh": 1, "data.payable": 1, "data.supply_voltage": 1}),
        collect(db.energy_reviews, {**scope, "revoked_at": {"$exists": False}}, {"_id": 0, "id": 1, "audit_id": 1, "created_at": 1}),
        collect(db.energy_actions, scope, {"_id": 0, "id": 1, "audit_id": 1, "title": 1, "priority": 1, "status": 1, "deadline": 1, "created_at": 1}),
        collect(db.energy_visits, scope, {"_id": 0, "id": 1, "audit_id": 1, "status": 1, "purpose": 1, "selected": 1, "slots": 1, "created_at": 1}),
    )
    reviewed_audits = {r["audit_id"] for r in reviews}
    audit_rows, monthly, quality = rollup_energy(audits, bills, selected_months, role, reviewed_audits)
    audit_names = {a["id"]: a.get("name") or "Energy audit" for a in audits}
    project_rows = []
    for project in projects:
        prefix = {"client": "/portal/projects/", "reviewer": "/reviewer/projects/"}.get(role)
        project_rows.append({
            **{key: project.get(key) for key in ("id", "name", "project_type", "certification_type", "status")},
            "created_at": stamp(project.get("created_at")),
            "is_demo": project.get("is_demo") is True,
            "href": prefix + quote(project["id"], safe="") if prefix else "/admin/certification/projects?project=" + quote(project["id"], safe=""),
        })
    for record in actions + visits:
        record["audit_name"] = audit_names.get(record["audit_id"], "Energy audit")
        record["href"] = energy_href(role, record["audit_id"])
        for key in ("created_at", "selected"):
            if key in record:
                record[key] = stamp(record[key])
    actions.sort(key=lambda a: (a.get("status") in {"completed", "rejected"}, {"high": 0, "medium": 1, "low": 2}.get(a.get("priority"), 1), a.get("deadline") or "9999"))
    visits.sort(key=lambda v: str(v.get("selected") or (v.get("slots") or [""])[0]))
    current_time = datetime.now(timezone.utc)

    def future_visit(visit):
        if visit.get("status") not in {"proposed", "confirmed"}:
            return False
        slots = [visit.get("selected")] if visit.get("selected") else visit.get("slots") or []
        for slot in slots:
            try:
                value = datetime.fromisoformat(str(slot).replace("Z", "+00:00"))
                if value.tzinfo and value > current_time:
                    return True
            except ValueError:
                pass
        return False

    completed = {"completed", "closed", "reviewed"}
    project_completed = {"certified", "rejected", "completed", "closed"}
    expected = sum(a["expected_bills"] for a in audit_rows)
    confirmed = sum(a["confirmed_bills"] for a in audit_rows)
    uploaded = sum(a["uploaded_bills"] for a in audit_rows)
    stats = {
        "buildings": len({a.get("building_id") for a in audits if a.get("building_id")} | {p.get("building_id") for p in projects if p.get("building_id")}),
        "audits": len(audit_rows), "completed_audits": sum(a["status"] in completed for a in audit_rows),
        "active_audits": sum(a["status"] not in completed for a in audit_rows),
        "projects": len(project_rows), "completed_projects": sum(p.get("status") in project_completed for p in projects),
        "active_projects": sum(p.get("status") not in project_completed for p in projects),
        "reviewed_projects": sum(p.get("status") in project_completed | {"forwarded"} for p in projects),
        "pending_review_projects": sum(p.get("status") in {"assigned", "submitted", "under_review", "changes_requested"} for p in projects),
        "confirmed_bills": confirmed, "expected_bills": expected, "missing_bills": expected - uploaded,
        "review_pending_bills": uploaded - confirmed,
        "open_actions": sum(a.get("status") not in {"completed", "rejected"} for a in actions),
        "upcoming_visits": sum(future_visit(v) for v in visits), "professional_reports": len(reviews),
    }
    for key, field in (("total_kwh", "kwh"), ("total_payable", "payable")):
        values = [m[field] for m in monthly if m[field] is not None]
        stats[key] = round(sum(values), 2) if values else None
    incomplete_values = any(m["kwh_records"] < m["confirmed"] or m["payable_records"] < m["confirmed"] for m in monthly)
    quality.update(
        partial=confirmed < expected or incomplete_values,
        demo_records_included=any(a.get("is_demo") for a in audits) or any(p.get("is_demo") for p in projects),
        note="Energy values are known totals from confirmed bills in the selected consumption period. Missing or unconfirmed values are not treated as zero. Coverage counts audit-months; duplicate evidence is summed once. Projects use their reporting year, or creation year for older records.",
    )
    start = selected_months[0] + "-01"
    end = energy_months(selected_months[-1], 2)[-1] + "-01"
    activity_docs = await db.notifications.find({"user_id": user["id"], "created_at": {"$gte": start, "$lt": end}}, {"_id": 0}).sort("created_at", -1).to_list(8)
    return {
        "role": role, "year": year, "period": period,
        "preferences": dashboard_preferences(user, role),
        "period_label": f"FY {year}–{str(year + 1)[-2:]}" if period == "financial" else str(year),
        "months": selected_months, "available_years": sorted(years, reverse=True), "buildings": buildings,
        "stats": stats, "monthly": monthly, "audits": audit_rows, "projects": project_rows,
        "actions": actions, "visits": visits, "activity": [notification_view(n, role) for n in activity_docs],
        "quality": quality,
    }
