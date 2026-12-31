import asyncio
import os
import unittest
from unittest.mock import patch
from uuid import uuid4

import httpx

from app.energy.ai_worker import app, analyze_snapshot, InvalidSnapshot
from app.energy.engine import months
from app.energy.recommendations import input_fingerprint


def sample():
    uid = str(uuid4())
    expected = months("2025-04")
    bills = [{"audit_id": uid, "id": str(i), "confirmed": True, "month": m,
              "data": {"month": m, "provider": "Example", "account": "private-id", "meter": "A",
                       "kwh": 120, "payable": 800, "pf": 0.88}}
             for i, m in enumerate(expected)]
    return {"reference": uid, "eventId": str(uuid4()), "revision": 1, "consent": False,
            "audit": {"id": uid, "client_id": "client", "input_revision": 1, "area": 240,
                      "start": expected[0], "expected": expected, "address": "private-address"},
            "actor": {"role": "client", "id": "client"}, "bills": bills, "rules": []}


class BridgeTest(unittest.IsolatedAsyncioTestCase):
    async def test_no_consent_and_legacy_parity(self):
        data = sample()
        async def forbidden(_):
            raise AssertionError("provider must not run")
        report = await analyze_snapshot(data, forbidden)
        self.assertEqual(report["ai"]["status"], "not_requested")
        self.assertEqual(report["summary"]["total_kwh"], 1440)
        self.assertEqual(report["summary"]["epi_screening"], 6)
        self.assertEqual(report["input_fingerprint"], input_fingerprint(data["audit"], data["bills"], []))

    async def test_numeric_authority_and_minimal_prompt(self):
        data = sample()
        data["consent"] = True
        async def fake(prompt):
            self.assertNotIn("private-id", prompt)
            self.assertNotIn("private-address", prompt)
            return {"summary": "Check demand.", "next_steps": ["Verify bills."], "total_kwh": 0}
        result = await analyze_snapshot(data, fake)
        self.assertEqual(result["method"], "gemini_assisted")
        self.assertEqual(result["summary"]["total_kwh"], 1440)
        self.assertNotIn("total_kwh", result["narrative"])

    async def test_timeout_malformed_and_disabled_fallback(self):
        data = sample()
        data["consent"] = True
        async def slow(_):
            await asyncio.sleep(1)
        async def invalid(_):
            return {"summary": "x", "next_steps": ["y"] * 6}
        async def disabled(_):
            return None
        for handler, expected in [(slow, "failed"), (invalid, "failed"), (disabled, "not_configured")]:
            report = await analyze_snapshot(data, handler, timeout=.02)
            self.assertEqual(report["ai"]["status"], expected)
            self.assertIsNone(report["narrative"])
            self.assertEqual(report["summary"]["total_payable"], 9600)

    async def test_invalid_snapshots(self):
        for change in [lambda d: d["actor"].update(id="other"),
                       lambda d: d["actor"].update(role="admin"),
                       lambda d: d["actor"].update(is_demo=True),
                       lambda d: d["audit"].update(status="deleted"),
                       lambda d: d["audit"].update(input_revision=2),
                       lambda d: d["bills"].pop(),
                       lambda d: d["bills"][0].update(confirmed=False),
                       lambda d: d["bills"][0]["data"].update(kwh=None),
                       lambda d: d["bills"][0]["data"].update(account="other"),
                       lambda d: d["bills"][0]["data"].update(meter="other"),
                       lambda d: d["rules"].append({"approved": False})]:
            data = sample()
            data["consent"] = True
            change(data)
            with self.assertRaises(InvalidSnapshot):
                await analyze_snapshot(data)

    async def test_service_auth_and_invalid_input(self):
        key = uuid4().hex
        with patch.dict(os.environ, CW_AI_BRIDGE_TOKEN=key):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
                path = "/internal/v1/analysis"
                self.assertEqual((await client.post(path, json=sample())).status_code, 401)
                client.headers["Authorization"] = "Bearer " + key
                self.assertEqual((await client.post(path, json={})).status_code, 422)
                response = await client.post(path, json=sample())
                self.assertEqual(response.status_code, 200)
                self.assertEqual(response.headers["cache-control"], "no-store")


    async def test_fingerprint_requires_service_auth_and_never_calls_model(self):
        key = uuid4().hex
        payload = sample()
        with patch.dict(os.environ, CW_AI_BRIDGE_TOKEN=key):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
                path = "/internal/v1/fingerprint"
                self.assertEqual((await client.post(path, json=payload)).status_code, 401)
                client.headers["Authorization"] = "Bearer " + key
                response = await client.post(path, json=payload)
                self.assertEqual(response.json(), {"input_fingerprint": input_fingerprint(payload["audit"], payload["bills"], [])})
                self.assertEqual(response.headers["cache-control"], "no-store")
                self.assertEqual((await client.post(path, json={})).status_code, 422)


class BillBridgeTest(unittest.IsolatedAsyncioTestCase):
    async def test_authorization_and_local_fallback(self):
        key = "b" * 40
        headers = {"Content-Type": "application/pdf"}
        with patch.dict(os.environ, CW_AI_BRIDGE_TOKEN=key, CW_AI_ENABLE_GEMINI="false"), \
                patch("app.energy.local_extract.extract_local", return_value={"provider": "Example"}) as local:
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
                route = "/internal/v1/bill"
                self.assertEqual(401, (await client.post(route, headers=headers, content=b"%PDF-test")).status_code)
                headers["Authorization"] = "Bearer " + key
                self.assertEqual(400, (await client.post(route, headers=headers, content=b"bad")).status_code)
                result = await client.post(route, headers=headers, content=b"%PDF-test")
                self.assertEqual(result.json()["data"], {"provider": "Example"})
                self.assertEqual(result.headers["cache-control"], "no-store")
                local.assert_called_once()


class AuditLifecycleBridgeTest(unittest.IsolatedAsyncioTestCase):
    async def test_review_rejects_incomplete_and_mixed_accounts(self):
        key = "r" * 40
        with patch.dict(os.environ, CW_AI_BRIDGE_TOKEN=key, CW_AI_ENABLE_GEMINI="false"):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
                route = "/internal/v1/review"
                payload = sample()
                self.assertEqual(401, (await client.post(route, json=payload)).status_code)
                client.headers["Authorization"] = "Bearer " + key
                response = await client.post(route, json=payload)
                self.assertEqual(1440, response.json()["analysis"]["total_kwh"])
                payload["bills"][0]["data"]["account"] = "other"
                self.assertEqual(422, (await client.post(route, json=payload)).status_code)
                payload["bills"].pop(0)
                self.assertEqual(422, (await client.post(route, json=payload)).status_code)

    async def test_settings_and_scan_fail_closed(self):
        key = "s" * 40
        with patch.dict(os.environ, CW_AI_BRIDGE_TOKEN=key, CW_AI_ENABLE_GEMINI="false", DB_NAME="wrong"):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
                route = "/internal/v1/settings"
                self.assertEqual(401, (await client.post(route, json={})).status_code)
                client.headers["Authorization"] = "Bearer " + key
                self.assertEqual(503, (await client.post(route, json={"action": "read"})).status_code)
                route = "/internal/v1/label"
                headers = {"Content-Type": "image/jpeg"}
                self.assertEqual(400, (await client.post(route, content=b"bad", headers=headers)).status_code)
                headers["X-Owner-Consent"] = "true"
                self.assertEqual(503, (await client.post(route, content=b"\xff\xd8", headers=headers)).status_code)


class CertificationBridgeTest(unittest.IsolatedAsyncioTestCase):
    async def test_service_identity_consent_and_disabled_provider(self):
        key = "t" * 40
        with patch.dict(os.environ, CW_AI_BRIDGE_TOKEN=key, CW_AI_ENABLE_GEMINI="false"):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as c:
                path = "/internal/v1/certification"
                self.assertEqual(401, (await c.post(path, json={})).status_code)
                c.headers["Authorization"] = "Bearer " + key
                self.assertEqual(403, (await c.post(path, json={"consent": "true"})).status_code)
                self.assertEqual(503, (await c.post(path, json={"consent": True})).status_code)

    async def test_advice_limits_and_minimal_context(self):
        from app.energy.ai_worker import certification_advice
        import base64

        async def provider(prompt, **kwargs):
            self.assertNotIn("private@example.org", prompt)
            return {"summary": "Check evidence", "gaps": [], "observations": ["x" * 800] * 9, "points": 99}

        data = {"question": "What next?", "points": 5, "missing": 2, "gaps": 1, "email": "private@example.org"}
        self.assertEqual({"answer": "Check evidence"}, await certification_advice(data, provider))
        data["content"] = base64.b64encode(b"%PDF-test").decode()
        report = await certification_advice(data, provider)
        self.assertEqual(["x" * 500] * 6, report["observations"])
        self.assertNotIn("points", report)
