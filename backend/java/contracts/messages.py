"""Extract the user-visible rejection text of every legacy operation.

The frontend shows the error detail in its forms. A message is used only when the operation has exactly one possible text
for that HTTP status, so that Java never guesses between business reasons. Field validation (422) is excluded because the
legacy framework reports it separately. Run with --write after a legacy change.
"""
import ast
import json
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
TARGET = ROOT / 'backend/java/platform-web/src/main/resources/legacy-messages.json'
SKIP = {'auth', 'portal_auth', 'access', 'demo_guard'}


def text(node):
    return node.value if isinstance(node, ast.Constant) and isinstance(node.value, str) else None


def build():
    inventory = json.loads((ROOT / 'docs/phase01/inventory.json').read_text())
    functions, names = {}, defaultdict(list)
    for path in (ROOT / 'backend/python').rglob('*.py'):
        relative = path.relative_to(ROOT / 'backend/python').with_suffix('')
        if relative.parts[0] in ('tests', 'scripts') or relative.name in SKIP and relative.name != 'access':
            continue
        module = '.'.join(relative.parts)
        for node in ast.parse(path.read_text()).body:
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                functions[module, node.name] = node
                names[node.name].append(module)

    def errors(module, name, depth, seen):
        found, key = defaultdict(set), (module, name)
        if key not in functions or key in seen or depth < 0:
            return found
        seen = seen | {key}
        for node in ast.walk(functions[key]):
            if not isinstance(node, ast.Call):
                continue
            called = node.func.id if isinstance(node.func, ast.Name) else node.func.attr if isinstance(node.func, ast.Attribute) else ''
            args = {k.arg: k.value for k in node.keywords}
            if called == 'HTTPException':
                status = node.args[0] if node.args else args.get('status_code')
                detail = node.args[1] if len(node.args) > 1 else args.get('detail')
                if isinstance(status, ast.Constant):
                    found[status.value].add(text(detail) or '')
            elif called == 'fail':
                status = node.args[1] if len(node.args) > 1 else args.get('code') or args.get('status')
                value = status.value if isinstance(status, ast.Constant) else 400 if status is None else None
                if value:
                    found[value].add(text(node.args[0]) or '')
            elif called:
                owner = module if (module, called) in functions else names[called][0] if len(names[called]) == 1 else None
                if owner and owner.split('.')[-1] not in SKIP:
                    for status, values in errors(owner, called, depth - 1, seen).items():
                        found[status] |= values
        return found

    result = {}
    for operation, handler in sorted(inventory['fastapi'].items()):
        module, name = handler.rsplit('.', 1)
        unique = {str(status): next(iter(values)) for status, values in sorted(errors(module, name, 4, frozenset()).items())
                  if status in (400, 403, 404, 409, 410, 413, 429) and len(values) == 1 and '' not in values}
        if unique:
            result[operation] = unique
    return result


def main():
    content = json.dumps(build(), indent=1, ensure_ascii=False) + '\n'
    if '--write' in sys.argv:
        TARGET.parent.mkdir(parents=True, exist_ok=True)
        TARGET.write_text(content)
    elif TARGET.read_text() != content:
        raise SystemExit('Legacy error text changed. Review it and run contracts/messages.py --write.')
    print(sum(map(len, build().values())), 'unambiguous messages')


if __name__ == '__main__':
    main()
