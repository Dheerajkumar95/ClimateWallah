import ast
import json
import shutil
import tempfile
import unittest
from pathlib import Path

from audit import ROOT, dependency, inventory, ownership, routes, typescript_only


class TypeScriptTest(unittest.TestCase):
    def check(self, name, text):
        with tempfile.TemporaryDirectory() as folder:
            Path(folder, name).write_text(text)
            typescript_only(Path(folder))

    def test_accepts_typed_modules_and_ordinary_words(self):
        self.check("a.tsx", "// any reviewer, any project\nexport const a = (b: unknown) => b as string;\n")

    def test_rejects_plain_javascript(self):
        for name in ("a.js", "a.jsx", "a.mjs"):
            with self.assertRaises(ValueError):
                self.check(name, "export default 1;\n")

    def test_rejects_switched_off_checks(self):
        for text in ("const a: any = 1;\n", "const a = b as any;\n", "const a: any[] = [];\n", "useState<any>(null);\n", "// @ts-ignore\n"):
            with self.subTest(text), self.assertRaises(ValueError):
                self.check("a.ts", text)


class ScannerTest(unittest.TestCase):
    def test_content_mappings_expand_to_registered_routes(self):
        report = inventory(ROOT)
        admin = {key for key, source in report["spring"].items() if source.endswith("/ContentAdmin.java")}
        self.assertEqual(64, len(admin))
        self.assertTrue(admin <= report["fastapi"].keys())
        self.assertNotIn("POST /api/admin/users", admin)

    def test_factory_expands_only_registered_names(self):
        src = """
api = APIRouter(prefix="/api")
def register_crud(coll):
    @api.delete(f"/admin/{coll}/{{item}}")
    def remove(): pass
register_crud("a")
register_crud("b")
"""
        self.assertEqual(routes(ast.parse(src)), [
            ("DELETE /api/admin/a/{item}", "remove"),
            ("DELETE /api/admin/b/{item}", "remove")])

    def test_shared_prefix_and_constant(self):
        src = 'BASE="/a/{id}"\n@router.put(BASE+"/item")\nasync def update(): pass'
        self.assertEqual(routes(ast.parse(src), {"router": "/api"}),
                         [("PUT /api/a/{id}/item", "update")])

    def test_dynamic_code_is_not_executed(self):
        with self.assertRaisesRegex(ValueError, "dynamic route"):
            routes(ast.parse("@api.get(unknown())\ndef f(): pass"), {"api": "/api"})

    def test_duplicate_collection_rejected(self):
        with self.assertRaisesRegex(ValueError, "Duplicate owner"):
            ownership('add(map, "a", "x"); add(map, "b", "x");')

    def test_shared_collections_require_review(self):
        for name in ["users", "team_members"]:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "shared records"):
                ownership(f'add(map, "identity", "{name}");')

    def test_partial_gridfs_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "GridFS"):
            ownership('add(map, "docs", "energy_files.files");')

    def test_service_boundaries(self):
        dependency("identity-service", "platform-web")
        for source, target in [("gateway", "platform-web"), ("energy-service", "payments-service")]:
            with self.subTest(source=source), self.assertRaisesRegex(ValueError, "Forbidden"):
                dependency(source, target)


class RepositoryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.report = inventory(ROOT)

    def test_checked_in_snapshot(self):
        self.assertEqual(self.report, json.loads((ROOT / "docs/phase01/inventory.json").read_text()))

    def test_contract_anchors(self):
        for key in ["POST /api/auth/client/verify-otp", "POST /api/client/projects/{project_id}/submit",
                    "POST /api/collaboration/{pid}/decision/{key}", "POST /api/energy/audits/{id}/submit",
                    "POST /api/webhooks/razorpay", "GET /api/admin/team_members",
                    "GET /api/workspace/dashboard", "GET /api/uploads/evidence/preview/{pid}/{source}/{fid}"]:
            self.assertIn(key, self.report["fastapi"])
        self.assertIn("GET /api/health", self.report["matching_signatures_only"])
        self.assertNotIn("POST /internal/pricing/service", self.report["matching_signatures_only"])

    def test_ownership_coverage(self):
        self.assertEqual(set(self.report["direct_router_collection_refs"]) -
                         self.report["collections"].keys(), {"users", "team_members"})
        self.assertEqual(self.report["collections"]["payment_orders"], "pay")
        self.assertEqual(self.report["collections"]["reviewer_earnings"], "earn")

    def test_mutated_repository_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            skip = shutil.ignore_patterns("target", ".venv", "node_modules", "__pycache__", "build")
            for folder in ("backend/java", "backend/python", "frontend/src"):
                shutil.copytree(ROOT / folder, root / folder, ignore=skip)
            for config in ["tsconfig.json", "package.json"]:
                shutil.copy(ROOT / "frontend" / config, root / "frontend")
            cases = [
                ("backend/java/gateway/src/main/resources/application.yml",
                 "address: 127.0.0.1", "address: 0.0.0.0", "binding"),
                ("frontend/src/lib/workspace.ts", '"/client/projects"', '"/missing"', "Unknown workspace"),
                ("backend/python/server.py", '@api.get("/health")', '@api.get("/health")\n@api.get("/health")',
                 "Duplicate endpoint"),
            ]
            for path, old, new, message in cases:
                with self.subTest(path=path):
                    file = root / path
                    original = file.read_text()
                    self.assertIn(old, original)
                    try:
                        file.write_text(original.replace(old, new))
                        with self.assertRaisesRegex(ValueError, message):
                            inventory(root)
                    finally:
                        file.write_text(original)
