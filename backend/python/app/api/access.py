from uuid import uuid4

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, EmailStr, Field
from pymongo.errors import DuplicateKeyError
from auth import hash_password
from database import db
from portal_auth import current_admin_portal, current_admin_portal_write
from app.services.access import MODULES, ACTIONS, root
from seed import now_iso

router = APIRouter(prefix="/api/access")


class Grants(BaseModel):
    permissions: dict[str, str]
    active: bool = True
    blocked_actions: list[str] = Field(default_factory=list,max_length=32)


class NewAdmin(Grants):
    name: str = Field(min_length=2, max_length=100)
    email: EmailStr
    password: str = Field(min_length=12, max_length=64)


def check(user, data=None):
    if not root(user):
        raise HTTPException(403, "Super Admin access required.")
    if data and any(key not in ACTIONS for key in data.blocked_actions):
        raise HTTPException(422,"Unknown restriction.")
    if data and any(k not in MODULES or v not in ("view", "manage") for k, v in data.permissions.items()):
        raise HTTPException(422, "Invalid permission.")


@router.get("/admins")
async def list_admins(user=Depends(current_admin_portal)):
    check(user)
    return {"actions":ACTIONS,"modules": MODULES, "accounts": await db.admins.find({"delegated": True},
        {"_id": 0, "name": 1, "id": 1, "email": 1, "active": 1, "permissions": 1,"blocked_actions":1}).to_list(500)}


@router.post("/admins")
async def create(data: NewAdmin, user=Depends(current_admin_portal_write)):
    check(user, data)
    email = str(data.email).lower()
    if await db.users.find_one({"email": email}) or await db.admins.find_one({"$or":[{"email":email},{"login_id":email}]}):
        raise HTTPException(409, "Email is already registered.")
    if len(data.password.encode()) > 72 or not data.name.strip():
        raise HTTPException(422, "Check name and password length.")
    key = uuid4().hex
    try:
        await db.admins.insert_one({"id":key, "name":data.name.strip(), "email":email, "login_id":email,
            "password_hash":hash_password(data.password), "delegated":True, "permissions":data.permissions,"blocked_actions":data.blocked_actions,
            "created_by":user["id"], "created_at":now_iso(), "active":data.active,
            "grant_history":[{"at":now_iso(),"by":user["id"],"permissions":data.permissions,"blocked_actions":data.blocked_actions,"active":data.active}]})
    except DuplicateKeyError as exc:
        raise HTTPException(409, "Account already exists.") from exc
    return {"id":key}


@router.put("/admins/{key}")
async def change(key: str, data: Grants, user=Depends(current_admin_portal_write)):
    check(user, data)
    result = await db.admins.update_one({"id":key, "delegated":True},
        {"$set":data.model_dump(), "$push":{"grant_history":{"at":now_iso(),"by":user["id"],**data.model_dump()}}})
    if not result.matched_count:
        raise HTTPException(404, "Delegated account not found.")
    if not data.active:
        await db.auth_sessions.delete_many({"uid":key, "role":"admin"})
    return {"saved": True}


@router.get("/admins/{key}/history")
async def history(key:str,user=Depends(current_admin_portal)):
    check(user)
    record=await db.admins.find_one({"id":key,"delegated":True},
                                   {"_id":0,"grant_history":{"$slice":-50}})
    if not record:
        raise HTTPException(404,"Account unavailable.")
    return list(reversed(record.get("grant_history",[])))
