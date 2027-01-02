"""Role-based auth helpers for the Client Certification Portal.

Roles: admin (db.admins) | client / reviewer (db.users). Reuses the same
HTTP-only cookie + CSRF scheme as the existing admin auth.
"""
from fastapi import Depends, HTTPException, Request

from auth import authenticated, verify_csrf


async def get_current_user(request: Request) -> dict:
    return await authenticated(request)


def require_role(*roles: str):
    async def dep(user: dict = Depends(get_current_user)) -> dict:
        if user.get("role") not in roles:
            raise HTTPException(status_code=403, detail="Forbidden")
        return user
    return dep


def require_role_write(*roles: str):
    async def dep(request: Request, user: dict = Depends(get_current_user)) -> dict:
        if user.get("role") not in roles:
            raise HTTPException(status_code=403, detail="Forbidden")
        await verify_csrf(request)
        return user
    return dep


current_client = require_role("client")
current_client_write = require_role_write("client")
current_reviewer = require_role("reviewer")
current_reviewer_write = require_role_write("reviewer")
current_admin_portal = require_role("admin")
current_admin_portal_write = require_role_write("admin")
