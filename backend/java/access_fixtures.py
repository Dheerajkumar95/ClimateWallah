"""Record delegated access decisions made by the legacy policy for every known operation.

The Java policy test replays this file. Run with --write after a reviewed change to the
legacy rules or the route inventory. The default mode only checks that the file is current.
"""
import json
import sys
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "backend/python"))
from fastapi import HTTPException  # noqa: E402
from app.services.access import ACTIONS, MODULES, enforce  # noqa: E402

OUTPUT = ROOT / "backend/java/identity-service/src/test/resources/access-rules.json"
ACCOUNTS = {
    "none": {},
    "view": {"permissions": {m: "view" for m in MODULES}},
    "manage": {"permissions": {m: "manage" for m in MODULES}},
    "blocked": {"permissions": {m: "manage" for m in MODULES}, "blocked_actions": list(ACTIONS)},
    **{"only_" + m: {"permissions": {m: "manage"}} for m in MODULES},
}


def allowed(method, path, account):
    request = SimpleNamespace(method=method, url=SimpleNamespace(path=path))
    try:
        enforce(request, {"delegated": True, **account})
    except HTTPException as error:
        assert error.status_code == 403
        return False
    return True


def build():
    inventory = json.loads((ROOT / "docs/phase01/inventory.json").read_text())
    rules = {}
    for operation in sorted(inventory["fastapi"]):
        method, path = operation.split(" ")
        rules[operation] = [name for name, account in ACCOUNTS.items() if allowed(method, path, account)]
    return {"modules": list(MODULES), "actions": ACTIONS, "accounts": ACCOUNTS, "allowed": rules}


if __name__ == "__main__":
    text = json.dumps(build(), indent=1) + "\n"
    if "--write" in sys.argv:
        OUTPUT.write_text(text)
    elif OUTPUT.read_text() != text:
        sys.exit("Delegated access fixtures are stale. Run access_fixtures.py --write and review the diff.")
    print("Delegated access fixtures cover", len(json.loads(text)["allowed"]), "operations")
