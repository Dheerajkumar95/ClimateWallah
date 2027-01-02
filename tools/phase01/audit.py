"""Static Phase 01 inventory. Never import the application or connect to a database."""
import argparse
import ast
from collections import Counter
import json
from pathlib import Path
import re
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
HTTP = {"get", "post", "patch", "put", "delete", "options", "head"}
MODULES = {
    "platform-web": "platform.web", "gateway": "gateway", "mongo-migration": "migration",
    "job-worker": "jobs", "public-service": "catalog",
    **{name + "-service": name for name in (
        "certification", "collaboration", "documents", "earnings", "energy",
        "identity", "insights", "payments")},
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def literal(node, env):
    if isinstance(node, ast.Constant) and isinstance(node.value, str):
        return node.value
    if isinstance(node, ast.Name) and node.id in env:
        return env[node.id]
    if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Add):
        return literal(node.left, env) + literal(node.right, env)
    if isinstance(node, ast.JoinedStr):
        return "".join(literal(part.value if isinstance(part, ast.FormattedValue) else part, env)
                       for part in node.values)
    raise ValueError(f"Review dynamic route at line {node.lineno}")


def routes(tree, inherited=None):
    prefixes = dict(inherited or {})
    constants = {}
    for stmt in tree.body:
        if not isinstance(stmt, ast.Assign) or not isinstance(stmt.targets[0], ast.Name):
            continue
        name, value = stmt.targets[0].id, stmt.value
        if isinstance(value, ast.Constant) and isinstance(value.value, str):
            constants[name] = value.value
        if isinstance(value, ast.Call) and isinstance(value.func, ast.Name) and value.func.id == "APIRouter":
            prefixes[name] = next((literal(k.value, constants) for k in value.keywords if k.arg == "prefix"), "")

    def walk(nodes, env):
        for fn in nodes:
            if not isinstance(fn, (ast.FunctionDef, ast.AsyncFunctionDef)):
                continue
            if fn.name in ("register_crud", "register_singleton"):
                calls = [s.value for s in tree.body if isinstance(s, ast.Expr) and isinstance(s.value, ast.Call)
                         and isinstance(s.value.func, ast.Name) and s.value.func.id == fn.name]
                require(calls, "Missing factory registrations")
                for call in calls:
                    yield from walk(fn.body, {**env, "coll": literal(call.args[0], env)})
            for deco in fn.decorator_list:
                if not isinstance(deco, ast.Call) or not isinstance(deco.func, ast.Attribute):
                    continue
                method = deco.func.attr
                router = ast.unparse(deco.func.value)
                if router not in prefixes:
                    continue
                require(method in HTTP, f"Review decorator {router}.{method}")
                path = prefixes[router] + literal(deco.args[0], env)
                yield method.upper() + " " + path, fn.name
    return list(walk(tree.body, constants))


def legacy(root):
    source = root / "backend/python"
    server = ast.parse((source / "server.py").read_text())
    imports = {a.asname or a.name: n.module for n in server.body if isinstance(n, ast.ImportFrom)
               for a in n.names}
    mounted = [n for n in ast.walk(server) if isinstance(n, ast.Call)
               and isinstance(n.func, ast.Attribute) and n.func.attr == "include_router"]
    modules = {"server"}
    for call in mounted:
        require(not call.keywords, "Review mounted prefix or dependencies")
        alias = call.args[0].id
        if alias != "api":
            modules.add(imports[alias])
    for stmt in server.body:
        if isinstance(stmt, ast.ImportFrom) and stmt.module == "app.energy":
            modules.update("app.energy." + a.name for a in stmt.names)
    registry = {}
    direct = set()
    energy_prefix = ast.parse((source / "app/energy/routes.py").read_text())
    prefix = next(literal(k.value, {}) for n in ast.walk(energy_prefix)
                  if isinstance(n, ast.Call) and isinstance(n.func, ast.Name)
                  and n.func.id == "APIRouter" for k in n.keywords if k.arg == "prefix")
    for module in sorted(modules):
        path = source / (module.replace(".", "/") + ".py")
        tree = ast.parse(path.read_text())
        inherited = {}
        if any(isinstance(n, ast.ImportFrom) and n.module == "routes" for n in tree.body):
            inherited["router"] = prefix
        for n in ast.walk(tree):
            if (isinstance(n, ast.Attribute) and isinstance(n.value, ast.Attribute)
                    and isinstance(n.value.value, ast.Name) and n.value.value.id == "db"):
                direct.add(n.value.attr)
        for key, fn in routes(tree, inherited):
            require(key not in registry, f"Duplicate endpoint {key} in {module}")
            registry[key] = f"{module}.{fn}"
    return registry, sorted(direct)


def ownership(text):
    result = {}
    for owner, expr in re.findall(r'add\(map, "(\w+)", (.*?)\);', text, re.S):
        for name in "".join(re.findall(r'"([^"]*)"', expr)).split():
            require(name not in result, f"Duplicate owner for {name}")
            require(name not in {"users", "team_members"}, f"Unreviewed shared records: {name}")
            result[name] = owner
    for bucket in ("energy_files", "uploads_fs"):
        for suffix in ("files", "chunks"):
            require(result.get(bucket + "." + suffix) == "docs", f"Incomplete GridFS {bucket}")
    return result


def dependency(module, artifact):
    require(artifact == "platform-web" and module.endswith("-service"),
            f"Forbidden module dependency {module} -> {artifact}")


def reactor(root):
    base = root / "backend/java"
    parent = ET.parse(base / "pom.xml")
    require(parent.findtext(".//{*}java.version") == "21", "Expected Java 21")
    modules = [n.text for n in parent.findall("./{*}modules/{*}module")]
    require(sorted(modules) == sorted(MODULES), "Review reactor module changes")
    api, ports = {}, {}
    for module, package in MODULES.items():
        directory = base / module
        pom = ET.parse(directory / "pom.xml")
        require(pom.findtext("{*}artifactId") == module, f"Bad artifact {module}")
        for dep in pom.findall(".//{*}dependency"):
            if dep.findtext("{*}groupId") in {"com.climatewallah", "${project.groupId}"}:
                dependency(module, dep.findtext("{*}artifactId"))
        if module.endswith("-service") or module == "gateway":
            config = (directory / "src/main/resources/application.yml").read_text()
            require(re.search(r"(?m)^  address: 127\.0\.0\.1\s*$", config), f"Check binding {module}")
            port = int(re.search(r"(?m)^  port: (\d+)", config)[1])
            require(port not in ports.values(), f"Port collision {port}")
            ports[module] = port
        files = sorted(directory.glob("src/main/java/**/*.java"))
        require(files, f"No source for {module}")
        for file in files:
            text = file.read_text()
            require(f"package com.climatewallah.{package};" in text, f"Review package {file.name}")
            for imported in re.findall(r"(?m)^import (?:static )?com\.climatewallah\.([^;]+);", text):
                if not imported.startswith(package + "."):
                    require(imported.startswith("platform.web."), f"Cross-service import {file.name}")
                    dependency(module, "platform-web")
            prefix = re.findall(r'@RequestMapping\("([^"]*)"\)', text)
            require(len(prefix) <= 1, f"Review class mappings {file.name}")
            mappings = re.findall(r'@(Get|Post|Put|Delete|Patch)Mapping\((?:value=)?"([^"]*)"', text)
            require(len(mappings) == len(re.findall(r"@(?:Get|Post|Put|Delete|Patch)Mapping\b", text)),
                    f"Review mapping syntax {file.name}")
            for verb, path in mappings:
                match = re.search(r"\{coll:([a-z_]+(?:\|[a-z_]+)+)\}", path)
                concrete = [path.replace(match[0], name) for name in match[1].split("|")] if match else [path]
                for route in concrete:
                    key = verb.upper() + " " + "".join(prefix) + route
                    require(key not in api, f"Duplicate Java operation {key}")
                    api[key] = module + "/" + file.name
    owners = ownership(next(base.glob("mongo-migration/src/main/java/**/Ownership.java")).read_text())
    return api, ports, owners


def typescript_only(src):
    """Every module is strict TypeScript. Plain JavaScript and switched-off checks must not return."""
    for path in sorted(src.rglob("*")):
        require(path.suffix not in {".js", ".jsx", ".mjs", ".cjs"}, f"Use TypeScript for {path}")
        if path.suffix in {".ts", ".tsx"}:
            found = re.search(r"@ts-(?:ignore|nocheck|expect-error)|(?::|\bas|[<|])\s*any\b\s*(?=[\[\]>,;=)|{}\n])", path.read_text())
            require(not found, f"Write a type instead of {found and found[0]!r} in {path}")


def inventory(root):
    py, direct = legacy(root)
    java, ports, owners = reactor(root)
    unknown = set(direct) - owners.keys() - {"users", "team_members"}
    require(not unknown, f"Review collection ownership {sorted(unknown)}")
    src = root / "frontend/src"
    config = json.loads((root / "frontend/tsconfig.json").read_text())
    require(config["compilerOptions"].get("strict") is True, "Keep strict TypeScript")
    package = json.loads((root / "frontend/package.json").read_text())
    require(package["scripts"].get("prebuild") == "npm run typecheck", "Prebuild must check types")
    require(config["compilerOptions"].get("allowJs") is False, "Keep allowJs off")
    typescript_only(src)
    routes = "".join((src / "apps" / app / "routes.tsx").read_text() for app in ("site", "admin", "portal"))
    paths = re.findall(r'<Route\s+path="([^"]+)"', routes)
    typed = re.findall(r'^\s*"(/[^"]+)":', (src / "lib/workspace.ts").read_text(), re.M)
    require(typed and paths, "Missing frontend contracts")
    for path in typed:
        require("GET /api" + path in py, f"Unknown workspace read {path}")
    return {
        "direct_router_collection_refs": direct, "fastapi": py, "spring": java, "ports": ports, "collections": owners,
        "matching_signatures_only": sorted(py.keys() & java.keys()),
        "frontend_route_literals": paths, "workspace_reads": typed,
        "handlers_by_module": dict(Counter(v.rsplit(".", 1)[0] for v in py.values())),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--write", action="store_true", help="Regenerate for deliberate review")
    args = parser.parse_args()
    actual = inventory(ROOT)
    output = ROOT / "docs/phase01/inventory.json"
    if args.write:
        output.write_text(json.dumps(actual, indent=2, sort_keys=True) + "\n")
    else:
        require(actual == json.loads(output.read_text()), "Inventory changed. Run audit.py --write and review the diff.")
    print({k: len(v) for k, v in actual.items()})


if __name__ == "__main__":
    main()
