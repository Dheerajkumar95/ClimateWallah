"""Exercise authenticated CSRF recovery with real HTTP requests and a fake DB boundary."""
import asyncio
import importlib.util
import os
import sys
import types
from http.cookies import SimpleCookie
from pathlib import Path
from unittest.mock import AsyncMock, patch

import httpx
import pytest
from fastapi import Depends, FastAPI, Request, Response

ROOT = Path(__file__).resolve().parents[1]


@pytest.fixture
def session_app():
    principal = {'id': 'client-a', 'name': 'Test Client', 'role': 'client', 'active': True}
    database = types.SimpleNamespace(
        users=types.SimpleNamespace(find_one=AsyncMock(return_value=principal)),
        admins=types.SimpleNamespace(find_one=AsyncMock(return_value=None)),
    )
    def load(name):
        spec = importlib.util.spec_from_file_location(name, ROOT / (name + '.py'))
        module = importlib.util.module_from_spec(spec)
        sys.modules[name] = module
        spec.loader.exec_module(module)
        return module
    settings = {'JWT_SECRET': 'isolated-csrf-test-secret-at-least-32-bytes',
                'COOKIE_SECURE': 'true', 'FRONTEND_URL': 'https://portal.example.test/workspace',
                'CORS_ORIGINS': ' https://review.example.test , * '}
    with patch.dict(os.environ, settings), patch.dict(sys.modules, {'database': types.SimpleNamespace(db=database)}):
        auth, portal = load('auth'), load('portal_auth')
        app = FastAPI()
        writes = []

        @app.get('/api/auth/csrf')
        async def security(request: Request, response: Response, user=Depends(portal.get_current_user)):
            return {'csrf_token': auth.csrf_session_token(request, response),
                    'user_id': user['id'], 'role': user['role']}

        @app.post('/api/protected')
        async def protected(user=Depends(portal.require_role_write('client'))):
            writes.append(user['id'])
            return {'saved': True}

        yield types.SimpleNamespace(app=app, auth=auth, database=database, writes=writes)


def client_for(state, *, authenticated=True):
    client = httpx.AsyncClient(transport=httpx.ASGITransport(app=state.app), base_url='https://api.example.test')
    if authenticated:
        client.cookies.set('access_token', state.auth.create_access_token('client-a', 'client'),
                           domain='api.example.test', path='/')
    return client


def test_recovery_requires_authentication_and_reveals_no_token(session_app):
    async def exercise():
        async with client_for(session_app, authenticated=False) as client:
            response = await client.get('/api/auth/csrf')
            assert response.status_code == 401
            assert 'csrf_token' not in response.json()
            assert 'set-cookie' not in response.headers
    asyncio.run(exercise())


def test_missing_csrf_recovers_without_renewing_access_and_write_stays_protected(session_app):
    async def exercise():
        async with client_for(session_app) as client:
            original_access = client.cookies['access_token']
            denied = await client.post('/api/protected')
            assert denied.status_code == 403 and denied.json()['detail'] == 'Invalid CSRF token'
            assert not session_app.writes
            response = await client.get('/api/auth/csrf', headers={'Origin': 'https://portal.example.test'})
            assert response.status_code == 200
            token = response.json()['csrf_token']
            assert token and len(token) >= 32
            assert response.json()['user_id'] == 'client-a' and response.json()['role'] == 'client'
            assert response.headers['cache-control'] == 'no-store'
            assert response.headers['pragma'] == 'no-cache'
            cookies = SimpleCookie()
            cookies.load(response.headers['set-cookie'])
            assert set(cookies) == {'csrf_token'}
            assert cookies['csrf_token']['path'] == '/'
            assert cookies['csrf_token']['secure']
            assert cookies['csrf_token']['samesite'] == 'lax'
            assert not cookies['csrf_token']['httponly']
            assert int(cookies['csrf_token']['max-age']) == session_app.auth.JWT_EXPIRE_MINUTES * 60
            assert client.cookies['access_token'] == original_access
            assert (await client.post('/api/protected', headers={'X-CSRF-Token': 'wrong'})).status_code == 403
            saved = await client.post('/api/protected', headers={'X-CSRF-Token': token})
            assert saved.status_code == 200 and session_app.writes == ['client-a']
    asyncio.run(exercise())


def test_existing_api_cookie_is_returned_without_rotating_either_cookie(session_app):
    async def exercise():
        async with client_for(session_app) as client:
            client.cookies.set('csrf_token', 'api-host-token', domain='api.example.test', path='/')
            response = await client.get('/api/auth/csrf', headers={'Origin': 'https://review.example.test'})
            assert response.status_code == 200 and response.json()['csrf_token'] == 'api-host-token'
            assert 'set-cookie' not in response.headers
            saved = await client.post('/api/protected', headers={'X-CSRF-Token': response.json()['csrf_token']})
            assert saved.status_code == 200
    asyncio.run(exercise())


def test_duplicate_cookie_recovery_uses_the_same_token_as_the_server_verifier(session_app):
    async def exercise():
        async with client_for(session_app) as client:
            raw_cookie = 'access_token=' + client.cookies['access_token'] + '; csrf_token=legacy-first; csrf_token=current-last'
            headers = {'Cookie': raw_cookie, 'X-CSRF-Token': 'legacy-first'}
            assert (await client.post('/api/protected', headers=headers)).status_code == 403
            security = await client.get('/api/auth/csrf', headers={'Cookie': raw_cookie})
            assert security.status_code == 200 and security.json()['csrf_token'] == 'current-last'
            assert 'set-cookie' not in security.headers
            headers['X-CSRF-Token'] = security.json()['csrf_token']
            assert (await client.post('/api/protected', headers=headers)).status_code == 200
    asyncio.run(exercise())


@pytest.mark.parametrize('origin', [
    'https://portal.example.test', 'https://review.example.test',
    'https://api.example.test', 'https://API.example.test:443',
])
def test_only_configured_or_own_origins_can_receive_the_token(session_app, origin):
    async def exercise():
        async with client_for(session_app) as client:
            response = await client.get('/api/auth/csrf', headers={'Origin': origin})
            assert response.status_code == 200
    asyncio.run(exercise())


@pytest.mark.parametrize('origin', [
    'https://untrusted.example.test', 'null', '*', '',
    'https://portal.example.test.evil.test', 'http://portal.example.test',
    'https://portal.example.test:444', 'https://api.example.test:0',
    'https://user@portal.example.test', 'https://portal.example.test/path',
    'https://portal.example.test, https://untrusted.example.test',
])
def test_wildcard_cors_does_not_expose_csrf_to_untrusted_origins(session_app, origin):
    async def exercise():
        async with client_for(session_app) as client:
            response = await client.get('/api/auth/csrf', headers={'Origin': origin})
            assert response.status_code == 403 and response.json()['detail'] == 'Untrusted CSRF origin'
            assert 'csrf_token' not in response.json() and 'set-cookie' not in response.headers
    asyncio.run(exercise())


def test_cross_site_fetch_without_origin_is_rejected(session_app):
    async def exercise():
        async with client_for(session_app) as client:
            denied = await client.get('/api/auth/csrf', headers={'Sec-Fetch-Site': 'cross-site'})
            assert denied.status_code == 403 and 'set-cookie' not in denied.headers
            for fetch_site in ('same-origin', 'same-site', 'none'):
                allowed = await client.get('/api/auth/csrf', headers={'Sec-Fetch-Site': fetch_site})
                assert allowed.status_code == 200
    asyncio.run(exercise())


def test_csrf_bootstrap_does_not_grant_a_different_role_write_access(session_app):
    async def exercise():
        session_app.database.users.find_one.return_value = {'id': 'reviewer-a', 'role': 'reviewer', 'active': True}
        async with client_for(session_app, authenticated=False) as client:
            client.cookies.set('access_token', session_app.auth.create_access_token('reviewer-a', 'reviewer'),
                               domain='api.example.test', path='/')
            response = await client.get('/api/auth/csrf')
            assert response.status_code == 200 and response.json()['role'] == 'reviewer'
            denied = await client.post('/api/protected', headers={'X-CSRF-Token': response.json()['csrf_token']})
            assert denied.status_code == 403 and denied.json()['detail'] == 'Forbidden'
            assert not session_app.writes
    asyncio.run(exercise())
