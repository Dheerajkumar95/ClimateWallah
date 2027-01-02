"""Database-free authorization tests; fake only the database boundary."""
import asyncio, importlib.util, os, sys, types
from pathlib import Path
from unittest.mock import AsyncMock, patch
import pytest
from datetime import datetime, timezone, timedelta
from fastapi import HTTPException, Request
ROOT=Path(__file__).resolve().parents[1]
@pytest.fixture
def modules():
    db=types.SimpleNamespace(admins=types.SimpleNamespace(find_one=AsyncMock(return_value={'id':'same','name':'Admin'})),users=types.SimpleNamespace(find_one=AsyncMock(return_value={'id':'same','role':'client','active':True})))
    def load(name):
        spec=importlib.util.spec_from_file_location(name,ROOT/(name+'.py')); mod=importlib.util.module_from_spec(spec); sys.modules[name]=mod; spec.loader.exec_module(mod); return mod
    with patch.dict(os.environ,{'JWT_SECRET':'test-only-secret-32-bytes-minimum'}),patch.dict(sys.modules,{'database':types.SimpleNamespace(db=db)}):
        auth=load('auth'); portal=load('portal_auth')
        async def lookup(query):
            return {"_id":"test","uid":"same","role":query["role"],"csrf":"test",
                    "credential":auth._digest(""),"expires":datetime.now(timezone.utc)+timedelta(days=7)}
        db.auth_sessions=types.SimpleNamespace(find_one=lookup,delete_one=AsyncMock())
        yield auth,portal,db

def token_for(auth,role):
    return auth.create_access_token('same',role,sid="test",expires=datetime.now(timezone.utc)+timedelta(minutes=15))

def req(token):
    return Request({'type':'http','method':'GET','path':'/','headers':[(b'cookie',('access_token='+token).encode())]})
@pytest.mark.parametrize('role',['client','reviewer','auditor','invalid'])
def test_non_admin_token_cannot_access_admin_even_with_same_id(modules,role):
    auth,_,db=modules
    with pytest.raises(HTTPException) as e: asyncio.run(auth.get_current_admin(req(token_for(auth,role))))
    assert e.value.status_code==401; db.admins.find_one.assert_not_called()
def test_admin_token_accepted(modules):
    auth,portal,_=modules; r=req(token_for(auth,'admin'))
    assert asyncio.run(auth.get_current_admin(r))['id']=='same'; assert asyncio.run(portal.get_current_user(r))['role']=='admin'
def test_changed_role_rejected(modules):
    auth,portal,_=modules
    with pytest.raises(HTTPException): asyncio.run(portal.get_current_user(req(token_for(auth,'reviewer'))))
def test_disabled_admin_rejected(modules):
    auth,portal,db=modules; db.admins.find_one.return_value={'id':'same','active':False}; r=req(token_for(auth,'admin'))
    for fn in (auth.get_current_admin,portal.get_current_user):
        with pytest.raises(HTTPException): asyncio.run(fn(r))
@pytest.mark.parametrize('role',['client','reviewer','auditor'])
def test_portal_roles(modules,role):
    auth,portal,db=modules; db.users.find_one.return_value={'id':'same','active':True,'role':role}
    assert asyncio.run(portal.get_current_user(req(token_for(auth,role))))['role']==role

def test_expired_access_never_authorizes(modules):
    auth,portal,_=modules
    token=auth.create_access_token("same","client",sid="test",expires=datetime.now(timezone.utc)-timedelta(seconds=5))
    with pytest.raises(HTTPException) as error:
        asyncio.run(portal.get_current_user(req(token)))
    assert error.value.status_code==401

def test_password_reset_invalidates_access(modules):
    auth,portal,db=modules
    db.users.find_one.return_value={"role":"client","active":True,"password_hash":"new"}
    with pytest.raises(HTTPException) as error:
        asyncio.run(portal.get_current_user(req(token_for(auth,"client"))))
    assert error.value.status_code==401
    db.auth_sessions.delete_one.assert_awaited_once()

def test_revoked_session_denied(modules):
    auth,portal,db=modules
    db.auth_sessions.find_one=AsyncMock(return_value=None)
    with pytest.raises(HTTPException) as error:
        asyncio.run(portal.get_current_user(req(token_for(auth,"client"))))
    assert error.value.status_code==401

def test_cookie_lifetimes(modules):
    from fastapi import Response
    auth,_,db=modules
    db.auth_sessions.insert_one=AsyncMock()
    response=Response()
    asyncio.run(auth.start_session(response,{"id":"same","password_hash":"hash"},"client"))
    headers=response.headers.getlist("set-cookie")
    assert any("cw_refresh=" in h and "HttpOnly" in h and "Max-Age=604800" in h for h in headers)
    assert any("access_token=" in h and "HttpOnly" in h and "Max-Age="+str(auth.ACCESS_SECONDS) in h for h in headers)
    assert auth.ACCESS_SECONDS<=900
