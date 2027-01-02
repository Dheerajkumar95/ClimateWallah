"""Admin-managed production payment gateway settings."""
from __future__ import annotations

import os
from database import db
from app.services.secure_data import decrypt_json, encrypt_json


from fastapi import HTTPException
from app.services.razorpay_service import test_connection


def _env_credentials() -> dict:
    return {
        "key_id": os.getenv("RAZORPAY_KEY_ID", "").strip(),
        "key_secret": os.getenv("RAZORPAY_KEY_SECRET", "").strip(),
        "payment_webhook_secret": os.getenv("RAZORPAY_PAYMENT_WEBHOOK_SECRET", "").strip(),
    }


async def payment_settings(include_secrets: bool = False) -> dict:
    row = await db.marketplace_settings.find_one(
        {"id": "billing"}, {"paid_mode": 1, "gateway": 1}
    ) or {}
    gateway = row.get("gateway")
    if gateway is None:
        gateway = await db.marketplace_settings.find_one({"id": "payment_gateways"}) or {}
    token = gateway.get("credentials_encrypted")
    secrets = decrypt_json(token) if token else {}
    credentials = {k: secrets.get(k) or v for k, v in _env_credentials().items()}
    live = row.get("paid_mode") is True
    configured = bool(credentials["key_id"] and credentials["key_secret"])
    ready = configured and credentials["key_id"].startswith("rzp_live_") and bool(credentials["payment_webhook_secret"])
    result = {
        "mode": "live" if live else "test",
        "revision": gateway.get("revision", 0),
        "razorpay_enabled": bool(live and ready and gateway.get("razorpay_enabled")),
        "razorpay_configured": configured,
        "key_id_masked": mask_secret(credentials["key_id"], keep_start=6, keep_end=4),
        "key_secret_masked": mask_secret(credentials["key_secret"]),
        "webhook_secret_masked": mask_secret(credentials["payment_webhook_secret"]),
    }
    if include_secrets:
        result["credentials"] = credentials
    return result


def mask_secret(value: str, keep_start: int = 0, keep_end: int = 4) -> str:
    value = (value or "").strip()
    if not value:
        return ""
    if len(value) <= keep_start + keep_end:
        return "•" * len(value)
    return f"{value[:keep_start]}{'•' * max(8, len(value) - keep_start - keep_end)}{value[-keep_end:]}"


async def save_payment_settings(payload: dict) -> dict:
    current = await payment_settings(include_secrets=True)
    revision = current["revision"]
    if payload["revision"] != revision:
        raise HTTPException(409, "Settings changed. Reload before saving.")
    live = payload["mode"] == "live"
    credentials = current["credentials"].copy()
    for key in credentials:
        value = (payload.get(key) or "").strip()
        if value:
            credentials[key] = value
    if live:
        if not payload.get("confirm_live"):
            raise HTTPException(400, "Confirm real payments before switching to Live Mode.")
        if not credentials["key_id"].startswith("rzp_live_") or not all(credentials.values()):
            raise HTTPException(400, "Live Key ID, key secret and webhook secret are required.")
        try:
            await test_connection(credentials)
        except Exception as exc:
            raise HTTPException(502, "Razorpay could not verify these keys. Settings unchanged.") from exc

    # Change mode and credentials together. Pricing writes never touch either field.
    gateway = {"revision": revision + 1, "razorpay_enabled": live,
               "credentials_encrypted": encrypt_json(credentials), "updated_at": payload["updated_at"]}
    result = await db.marketplace_settings.update_one(
        {"id": "billing", "gateway.revision": revision if revision else {"$exists": False}},
        {"$set": {"paid_mode": live, "gateway": gateway}},
    )
    if not result.matched_count:
        raise HTTPException(409, "Billing settings changed or missing. Reload and retry.")
    return await payment_settings()
