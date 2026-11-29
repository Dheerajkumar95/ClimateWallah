"""Database-free authorization tests; fake only the database boundary."""
import asyncio, importlib.util, os, sys, types
from pathlib import Path
from unittest.mock import AsyncMock, patch
import pytest
from fastapi import HTTPException, Request
ROOT=Path(__file__).resolve().parents[1]
@pytest.fixture
def modules():
    db=types.SimpleNamespace(admins=types.SimpleNamespace(find_one=AsyncMock(return_value={'id':'same','name':'Admin'})),users=types.SimpleNamespace(find_one=AsyncMock(return_value={'id':'same','role':'client','active':True})))
    def load(name):
        spec=importlib.util.spec_from_file_location(name,ROOT/(name+'.py')); mod=importlib.util.module_from_spec(spec); sys.modules[name]=mod; spec.loader.exec_module(mod); return mod
    with patch.dict(os.environ,{'JWT_SECRET':'test-only-secret-32-bytes-minimum'}),patch.dict(sys.modules,{'database':types.SimpleNamespace(db=db)}):
        auth=load('auth'); portal=load('portal_auth'); yield auth,portal,db

def req(token):
    return Request({'type':'http','method':'GET','path':'/','headers':[(b'cookie',('access_token='+token).encode())]})
@pytest.mark.parametrize('role',['client','reviewer','auditor','invalid'])
def test_non_admin_token_cannot_access_admin_even_with_same_id(modules,role):
    auth,_,db=modules
    with pytest.raises(HTTPException) as e: asyncio.run(auth.get_current_admin(req(auth.create_access_token('same',role))))
    assert e.value.status_code==401; db.admins.find_one.assert_not_called()
def test_admin_token_accepted(modules):
    auth,portal,_=modules; r=req(auth.create_access_token('same','admin'))
    assert asyncio.run(auth.get_current_admin(r))['id']=='same'; assert asyncio.run(portal.get_current_user(r))['role']=='admin'
def test_changed_role_rejected(modules):
    auth,portal,_=modules
    with pytest.raises(HTTPException): asyncio.run(portal.get_current_user(req(auth.create_access_token('same','reviewer'))))
def test_disabled_admin_rejected(modules):
    auth,portal,db=modules; db.admins.find_one.return_value={'id':'same','active':False}; r=req(auth.create_access_token('same','admin'))
    for fn in (auth.get_current_admin,portal.get_current_user):
        with pytest.raises(HTTPException): asyncio.run(fn(r))
@pytest.mark.parametrize('role',['client','reviewer','auditor'])
def test_portal_roles(modules,role):
    auth,portal,db=modules; db.users.find_one.return_value={'id':'same','active':True,'role':role}
    assert asyncio.run(portal.get_current_user(req(auth.create_access_token('same',role))))['role']==role
