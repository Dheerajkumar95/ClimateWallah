"""Module-level delegation. Only the configured bootstrap identity manages admins."""
import os
from fastapi import HTTPException

MODULES = ("energy", "certification", "checklists", "billing", "people", "audit")


def root(account):
    identity = os.getenv("SUPER_ADMIN_ID")
    if identity:
        return account.get("id") == identity
    return not account.get("delegated") and account.get("login_id") == os.getenv("ADMIN_LOGIN_ID", "admin")


def admin_view(account):
    return {"super_admin": root(account), "delegated": bool(account.get("delegated")),
            "permissions": account.get("permissions", {})}


def module_for(path):
    if path.startswith("/api/energy/"):
        return "energy"
    if path.startswith(("/api/collaboration/", "/api/uploads/evidence/", "/api/uploads/certificates/")):
        return "certification"
    if path.startswith("/api/admin/portal/"):
        part = path.split("/")[4]
        if part.startswith(("billing", "payout", "payment", "transaction", "razorpay", "qr-", "earning", "plan")):
            return "billing"
        if part.startswith(("checklist", "certification-types")):
            return "checklists"
        if part.startswith(("reviewer", "client")):
            return "people"
        if part.startswith("audit"):
            return "audit"
        if part in ("projects", "assign", "certification-projects"):
            return "certification"
    return None


def enforce(request, account):
    if not account.get("delegated"):
        return
    path = request.url.path.rstrip("/")
    if path in {"/api/auth/me", "/api/auth/csrf", "/api/admin/auth/me", "/api/admin/auth/logout",
                "/api/admin/auth/change-password"} or path.startswith(("/api/workspace/profile", "/api/workspace/notifications", "/api/checklist-guides/")):
        return
    module = module_for(path)
    level = (account.get("permissions") or {}).get(module)
    if not module or level not in ("view", "manage") or (request.method not in ("GET", "HEAD") and level != "manage"):
        raise HTTPException(403, "This action is outside your assigned permissions.")
