import hashlib
import os
import secrets
from datetime import datetime, timezone, timedelta

import bcrypt
import jwt
from fastapi import HTTPException, Request, Response, Depends

from database import db

JWT_ALGORITHM = "HS256"
JWT_SECRET = os.environ["JWT_SECRET"]
JWT_EXPIRE_MINUTES = int(os.environ.get("JWT_EXPIRE_MINUTES", "480"))
COOKIE_SECURE_SETTING = os.environ.get("COOKIE_SECURE", "auto").strip().lower()


def cookie_secure() -> bool:
    """Use Secure cookies in HTTPS deployments while keeping localhost HTTP usable."""
    if COOKIE_SECURE_SETTING in {"1", "true", "yes", "on"}:
        return True
    if COOKIE_SECURE_SETTING in {"0", "false", "no", "off"}:
        return False
    frontend_url = os.environ.get("FRONTEND_URL", "").strip().lower()
    return frontend_url.startswith("https://")

MAX_ATTEMPTS = 5
LOCKOUT_MINUTES = 15


def hash_password(password: str) -> str:
    return bcrypt.hashpw(password.encode("utf-8"), bcrypt.gensalt()).decode("utf-8")


def verify_password(plain: str, hashed: str) -> bool:
    try:
        return bcrypt.checkpw(plain.encode("utf-8"), hashed.encode("utf-8"))
    except Exception:
        return False


IDLE_SECONDS = 7 * 24 * 60 * 60
ACCESS_SECONDS = min(15 * 60, max(60, JWT_EXPIRE_MINUTES * 60))
SESSION_PATH = "/api"


def _digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def _expired():
    return HTTPException(401, "Session expired")


def _utc(value):
    # Motor returns naive UTC unless timezone-aware document mode is enabled.
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value


def create_access_token(subject_id, role="admin", *, sid, expires):
    return jwt.encode({"sub": subject_id, "role": role, "type": "access", "sid": sid,
                       "exp": expires, "iat": datetime.now(timezone.utc)},
                      JWT_SECRET, algorithm=JWT_ALGORITHM)


def set_csrf_cookie(response, csrf, ttl=IDLE_SECONDS):
    response.set_cookie("csrf_token", csrf, secure=cookie_secure(), samesite="lax", max_age=ttl, path="/")


def _cookies(response, session, refresh, now):
    deadline = _utc(session["expires"])
    ttl = max(1, int((deadline - now).total_seconds()))
    access = min(deadline, now + timedelta(seconds=ACCESS_SECONDS))
    token = create_access_token(session["uid"], session["role"], sid=session["_id"], expires=access)
    flags = dict(httponly=True, secure=cookie_secure(), samesite="lax")
    response.headers["Cache-Control"] = "private, no-store"
    response.set_cookie("access_token", token, max_age=min(ttl, ACCESS_SECONDS), path="/", **flags)
    if refresh:
        response.set_cookie("cw_refresh", session["_id"] + "." + refresh, max_age=ttl, path=SESSION_PATH, **flags)
    set_csrf_cookie(response, session["csrf"], ttl)
    return {"expires_at": int(deadline.timestamp()), "access_until": int(access.timestamp())}


async def start_session(response, account, role):
    now = datetime.now(timezone.utc)
    refresh = secrets.token_urlsafe(32)
    session = {"_id": secrets.token_urlsafe(24), "uid": account["id"], "role": role,
               "credential": _digest(account["password_hash"]), "csrf": new_csrf_token(),
               "refresh": _digest(refresh), "expires": now + timedelta(seconds=IDLE_SECONDS)}
    await db.auth_sessions.insert_one(session)
    _cookies(response, session, refresh, now)


def clear_auth_cookies(response):
    for key in ("access_token", "csrf_token", "cw_refresh"):
        response.delete_cookie(key, path=SESSION_PATH if key == "cw_refresh" else "/",
                               secure=cookie_secure(), httponly=key != "csrf_token", samesite="lax")


def new_csrf_token():
    return secrets.token_urlsafe(32)


async def _account(session):
    role = session["role"]
    collection = db.admins if role == "admin" else db.users
    doc = await collection.find_one({"id": session["uid"]}, {"_id": 0})
    if (not doc or not doc.get("active", True) or (role != "admin" and doc.get("role") != role)
            or _digest(doc.get("password_hash") or "") != session["credential"]):
        await db.auth_sessions.delete_one({"_id":session["_id"]})
        raise _expired()
    return {k:v for k,v in doc.items() if k != "password_hash"}


async def authenticated(request, admin_only=False):
    token = request.cookies.get("access_token")
    if not token and request.headers.get("Authorization", "").startswith("Bearer "):
        token = request.headers["Authorization"][7:]
    if not token:
        raise HTTPException(401, "Not authenticated")
    try:
        payload = jwt.decode(token, JWT_SECRET, algorithms=[JWT_ALGORITHM],
                             options={"require": ["exp","sub","sid","iat"]})
    except jwt.InvalidTokenError:
        raise _expired()
    role = payload.get("role")
    if (payload.get("type") != "access" or role not in {"client","reviewer","auditor","admin"}
            or (admin_only and role != "admin")):
        raise _expired()
    session = await db.auth_sessions.find_one({"_id":payload["sid"], "role":role,
        "uid":payload["sub"], "expires":{"$gt":datetime.now(timezone.utc)}})
    if not session:
        raise _expired()
    doc = await _account(session)
    request.state.session_csrf = session["csrf"]
    request.state.session_expiry = int(_utc(session["expires"]).timestamp())
    request.state.session_id = session["_id"]
    request.state.access_until = payload["exp"]
    if role == "admin":
        from app.services.access import enforce
        enforce(request, doc)
        if not admin_only:
            doc["role"] = "admin"
    return doc


async def get_current_admin(request: Request) -> dict:
    return await authenticated(request, admin_only=True)


async def _refresh_record(request, now):
    sid, _, secret = request.cookies.get("cw_refresh", "").partition(".")
    if not sid or not secret:
        raise _expired()
    digest = _digest(secret)
    session = await db.auth_sessions.find_one({"_id":sid, "expires":{"$gt":now},
        "$or":[{"refresh":digest},{"previous":digest, "grace":{"$gt":now}}]})
    if not session:
        raise _expired()
    request.state.session_csrf = session["csrf"]
    return session, digest


async def refresh_csrf(request, response):
    session, _ = await _refresh_record(request, datetime.now(timezone.utc))
    response.headers["Cache-Control"] = "private, no-store"
    set_csrf_cookie(response, session["csrf"])
    return {"csrf_token":session["csrf"]}


async def renew_session(request, response, active):
    now = datetime.now(timezone.utc)
    session, digest = await _refresh_record(request, now)
    await verify_csrf(request)
    await _account(session)
    # Only foreground activity slides the deadline. Passive reads and polling
    # can renew the short access token but never extend idle time.
    refresh = None
    if digest == session["refresh"]:
        refresh = secrets.token_urlsafe(32)
        patch = {"previous":digest, "grace":now+timedelta(seconds=30), "refresh":_digest(refresh)}
        if active:
            patch["expires"] = now + timedelta(seconds=IDLE_SECONDS)
        updated = await db.auth_sessions.find_one_and_update(
            {"_id":session["_id"], "refresh":digest, "expires":{"$gt":now}},
            {"$set":patch}, return_document=True)
        if updated:
            session = updated
        else:
            # A parallel tab won the rotation. Never overwrite its refresh cookie.
            session, _ = await _refresh_record(request, now)
            refresh = None
    return _cookies(response, session, refresh, now)


async def end_session(request, response):
    await verify_csrf(request)
    try:
        session, _ = await _refresh_record(request, datetime.now(timezone.utc))
    except HTTPException as exc:
        if exc.status_code != 401:
            raise
        # Logout also works if the refresh cookie was cleared separately.
        try:
            await authenticated(request)
        except HTTPException as auth_error:
            if auth_error.status_code != 401:
                raise
        else:
            await verify_csrf(request)
            await db.auth_sessions.delete_one({"_id":request.state.session_id})
    else:
        await verify_csrf(request)
        await db.auth_sessions.delete_one({"_id":session["_id"]})
    clear_auth_cookies(response)
    response.headers["Cache-Control"] = "no-store"
    return {"message":"Logged out"}


async def verify_csrf(request: Request):
    if request.method in ("POST", "PUT", "PATCH", "DELETE"):
        header = request.headers.get("X-CSRF-Token")
        cookie = request.cookies.get("csrf_token")
        if not header or header != cookie or header != getattr(request.state, "session_csrf", header):
            raise HTTPException(status_code=403, detail="Invalid CSRF token")


async def admin_write(request: Request, admin: dict = Depends(get_current_admin)):
    await verify_csrf(request)
    return admin


async def check_lockout(identifier: str):
    rec = await db.login_attempts.find_one({"identifier": identifier})
    if rec and rec.get("count", 0) >= MAX_ATTEMPTS:
        locked_until = rec.get("locked_until")
        if locked_until and datetime.fromisoformat(locked_until) > datetime.now(timezone.utc):
            raise HTTPException(status_code=429, detail="Too many attempts. Try again later.")


async def register_failed(identifier: str):
    rec = await db.login_attempts.find_one({"identifier": identifier})
    count = (rec.get("count", 0) if rec else 0) + 1
    update = {"count": count}
    if count >= MAX_ATTEMPTS:
        update["locked_until"] = (datetime.now(timezone.utc) + timedelta(minutes=LOCKOUT_MINUTES)).isoformat()
    await db.login_attempts.update_one({"identifier": identifier}, {"$set": update}, upsert=True)


async def clear_attempts(identifier: str):
    await db.login_attempts.delete_one({"identifier": identifier})
