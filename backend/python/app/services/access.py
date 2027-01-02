"""Module-level delegation. Only the configured bootstrap identity manages admins."""
import os
from fastapi import HTTPException

MODULES = ("energy", "certification", "checklists", "billing", "people", "audit")


ACTIONS = {
    "assign": "certification", "finalize": "certification", "awards": "certification",
    "publish": "checklists", "payouts": "billing", "gateway": "billing",
    "credentials": "people", "assign_audits": "energy",
}


def action_for(path):
    parts=path.split("/")
    if path.startswith("/api/collaboration/") and "award" in parts:
        return "awards"
    if path.startswith("/api/energy/") and parts[-1] in ("assign","unassign"):
        return "assign_audits"
    if not path.startswith("/api/admin/portal/"):
        return None
    if parts[4]=="assign" or parts[-1]=="unassign":
        return "assign"
    if parts[-1]=="finalize":
        return "finalize"
    if parts[-1]=="publish":
        return "publish"
    if parts[4].startswith("payout"):
        return "payouts"
    if parts[4]=="payment-settings":
        return "gateway"
    if parts[-1]=="password":
        return "credentials"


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
    # This read model scopes each metric separately. Writes only affect the signed-in account.
    if (path, request.method) in {("/api/admin/overview", "GET"), ("/api/admin/overview/cards", "PUT")}:
        return
    if path in {"/api/auth/me", "/api/auth/csrf", "/api/admin/auth/me", "/api/admin/auth/logout",
                "/api/admin/auth/change-password"} or path.startswith(("/api/workspace/profile", "/api/workspace/notifications", "/api/checklist-guides/")):
        return
    module = module_for(path)
    level = (account.get("permissions") or {}).get(module)
    if request.method not in ("GET","HEAD"):
        action=action_for(path)
        if action and action in account.get("blocked_actions",[]):
            raise HTTPException(403,"This operation is restricted by the Super Admin.")
    if not module or level not in ("view", "manage") or (request.method not in ("GET", "HEAD") and level != "manage"):
        raise HTTPException(403, "This action is outside your assigned permissions.")
