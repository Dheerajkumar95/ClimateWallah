"""Server-authoritative GST and project review pricing."""
from __future__ import annotations

from decimal import Decimal, ROUND_HALF_UP

from database import db

SQM_TO_SQFT = Decimal("10.7639104167")


def _money(value) -> int:
    return int(Decimal(str(value)).quantize(Decimal("1"), rounding=ROUND_HALF_UP))


def area_in_sqft(building_info: dict) -> int:
    info = building_info or {}
    try:
        target_area = Decimal(str(info.get("target_area") or 0))
    except Exception:
        target_area = Decimal("0")
    try:
        built_up_area = Decimal(str(info.get("built_up_area") or 0))
    except Exception:
        built_up_area = Decimal("0")

    # The browser can submit the string "0" for target_area. It is truthy in
    # Python, but it must not hide a valid gross built-up area.
    if target_area > 0:
        area = target_area
        unit = info.get("target_unit") or "sq.m"
    else:
        area = built_up_area
        unit = info.get("built_up_unit") or "sq.m"
    if str(unit).lower().replace(" ", "") in {"sq.m", "sqm", "m2", "m²"}:
        area *= SQM_TO_SQFT
    return max(0, _money(area))


async def billing_settings() -> dict:
    row = await db.marketplace_settings.find_one({"id": "billing"}, {"_id": 0, "gateway": 0}) or {}
    return {**row, "paid_mode": row.get("paid_mode") is True}


async def project_review_quote(project: dict, expert=False, settings=None) -> dict:
    settings = await billing_settings() if settings is None else settings
    square_feet = area_in_sqft(project.get("building_info") or {})
    if square_feet <= 0:
        return {
            "custom_quote": True,
            "area_sqft": square_feet,
            "message": "Enter a valid certification or built-up area before requesting a review quote.",
        }
    tier = next(
        (item for item in settings.get("area_tiers", []) if square_feet <= int(item.get("max_sqft", 0))),
        None,
    )
    if not tier:
        return {
            "custom_quote": True,
            "area_sqft": square_feet,
            "message": "This project exceeds the configured area tiers. Contact support for a quotation.",
        }

    cert = await db.certification_types.find_one(
        {"code": project.get("certification_type", "IGBC")}, {"_id": 0}
    ) or {}
    multiplier = Decimal(str(cert.get("price_multiplier", 1)))
    base = tier.get("expert_paise", tier["base_paise"]) if expert else tier["base_paise"]
    subtotal = _money(Decimal(str(base)) * multiplier)
    gst_rate = Decimal(str(settings.get("gst_rate", 18)))
    gst = _money(Decimal(subtotal) * gst_rate / Decimal("100"))
    return {
        "custom_quote": False,
        "currency": "INR",
        "area_sqft": square_feet,
        "tier_id": tier.get("id"),
        "tier_label": tier.get("label"),
        "certification_type": project.get("certification_type", "IGBC"),
        "subtotal_paise": subtotal,
        "gst_rate": float(gst_rate),
        "gst_paise": gst,
        "total_paise": subtotal + gst,
    }


PLAN_ROLES = ("reviewer", "auditor")
PLAN_FIELDS = {f"{role}_{suffix}" for role in PLAN_ROLES
               for suffix in ("monthly_plan_paise", "plan_days", "monthly_limit")}


def plan_terms(settings, role):
    if role not in PLAN_ROLES:
        raise ValueError("Invalid professional role")
    # Older installations shared the reviewer price and duration.
    return {
        "subtotal_paise": settings.get(role + "_monthly_plan_paise", settings.get("reviewer_monthly_plan_paise", 29900)),
        "plan_days": settings.get(role + "_plan_days", settings.get("reviewer_plan_days", 30)),
        "limit": settings.get(role + "_monthly_limit", 0),
    }


def professional_quote(settings, role):
    terms = plan_terms(settings, role)
    rate = Decimal(str(settings.get("gst_rate", 18)))
    gst = _money(Decimal(terms["subtotal_paise"]) * rate / 100)
    return {**terms, "role": role, "label": f"{role.title()} plan - {terms['plan_days']} days",
            "currency": "INR", "gst_rate": float(rate), "gst_paise": gst,
            "total_paise": terms["subtotal_paise"] + gst}


def validate_plan_changes(changes):
    for key in PLAN_FIELDS.intersection(changes):
        value = changes[key]
        if type(value) is not int or not 0 <= value <= 100000000:
            raise ValueError
        if key.endswith("_plan_days") and not 1 <= value <= 366:
            raise ValueError
        if key.endswith("_paise") and 0 < value < 100:
            raise ValueError


def covered(project, expert=False):
    payment = project.get("review_payment") or {}
    if payment.get("status") == "paid":
        # Older payments did not distinguish the two services.
        return not expert or (payment.get("quote") or {}).get("service", "expert") == "expert"
    return bool(not expert and (project.get("complimentary_submission") or
                                (project.get("expert_request") or {}).get("complimentary")))


async def service_quote(project, *, energy, expert, settings=None):
    settings = await billing_settings() if settings is None else settings
    service = "expert" if expert else "standard"
    product = "energy" if energy else "certification"
    label = ("Energy audit" if energy else "Building certification") + (" - Expert assistance" if expert else " - Review")
    info = dict(product=product, service=service, label=label)
    if not settings.get("paid_mode") or covered(project, expert):
        return dict(info, total_paise=0, currency="INR")
    if not energy:
        return {**await project_review_quote(project, expert, settings), **info}
    subtotal = settings.get("energy_" + service + "_paise", 0)
    rate = Decimal(str(settings.get("gst_rate", 18)))
    tax = _money(Decimal(subtotal) * rate / 100)
    return dict(info, subtotal_paise=subtotal, gst_rate=float(rate), gst_paise=tax,
                total_paise=subtotal + tax, currency="INR")


async def require_client_fee(project, user, *, energy, expert, settings=None):
    from fastapi import HTTPException
    from demo_guard import demo_review_waiver
    if covered(project, expert) or demo_review_waiver(user, project):
        return
    if expert and (project.get("review_payment") or {}).get("status") == "paid":
        raise HTTPException(409, "Standard review already paid. Contact support before changing service.")
    quote = await service_quote(project, energy=energy, expert=expert, settings=settings)
    if quote.get("custom_quote") or quote["total_paise"]:
        if user["id"] != project["client_id"]:
            raise HTTPException(402, "The project owner must complete payment first.")
        raise HTTPException(402, quote)
