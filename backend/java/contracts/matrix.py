"""Build the contract matrix from comparison results: python matrix.py --results sweep.json flows.json [--write]"""
import argparse
import json
import re
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
OUT = ROOT / 'docs/phase02/contract-matrix.json'
CALL = re.compile(r'\b(?:api|axios|http|client)\s*\.\s*(get|post|put|patch|delete)\s*(?:<[^()]*?>)?\(', re.I)
EDITING = 'New editing of stored files. FastAPI has none. The frontend calls it in a build with REACT_APP_FILE_EDITING=true.'
KYC = 'New verification of reviewers and auditors. FastAPI has none. The frontend calls it in a build with REACT_APP_PROFESSIONAL_KYC=true.'
PEOPLE, APPLICANT = 'admin/portal/professional-kyc', 'professional/kyc'
CHANGES, CHANGE = 'admin/portal/professional-role-changes', 'professional/role-change'
SPRING_ONLY = {
    **{f'{method} /api/{path}': KYC for method, paths in {
        'GET': (APPLICANT, f'{APPLICANT}/documents/{{id}}', CHANGE, f'{CHANGE}/files/{{id}}', PEOPLE, f'{PEOPLE}/{{user_id}}', f'{PEOPLE}/{{user_id}}/documents/{{id}}',
                f'{PEOPLE}/{{user_id}}/documents/{{id}}/picture', f'{PEOPLE}-fields', CHANGES, f'{CHANGES}/{{id}}', f'{CHANGES}/{{id}}/files/{{file_id}}',
                f'{CHANGES}/{{id}}/files/{{file_id}}/picture', 'admin/portal/professional-sms'),
        'POST': (f'{APPLICANT}/documents', f'{APPLICANT}/phone/code', f'{APPLICANT}/phone/confirm', f'{APPLICANT}/submit', f'{CHANGE}/files', f'{CHANGE}/submit',
                 f'{CHANGE}/withdraw', f'{CHANGE}/agree', f'{PEOPLE}-fields', f'{PEOPLE}/{{user_id}}/bank', f'{PEOPLE}/{{user_id}}/decision',
                 f'{CHANGES}/{{id}}/check', f'{CHANGES}/{{id}}/decision'),
        'PUT': (APPLICANT, CHANGE, f'{PEOPLE}-fields/{{id}}', f'{PEOPLE}/{{user_id}}/documents/{{id}}/mark', 'admin/portal/professional-sms'),
        'DELETE': (f'{APPLICANT}/documents/{{field}}', f'{CHANGE}/files/{{id}}'),
    }.items() for path in paths},
    **{f'POST /api/{base}/edit{part}': EDITING for base in ('collaboration/{pid}/files/{fid}', 'energy/audits/{id}/documents/{did}')
       for part in ('', '/plan', '/preview', '/restore')},
    'POST /api/admin/portal/transactions/{id}/cancel': 'New administrator action for an unpaid checkout. Full administrators only. No frontend caller.',
    'POST /api/admin/portal/transactions/{id}/refund': 'New administrator action that asks the provider for a refund. Full administrators only. No frontend caller.',
}


def argument(text, start):
    """Return the first argument of a call as source text."""
    depth, quote, out = 0, None, []
    for char in text[start:start + 600]:
        if quote:
            if char == quote:
                quote = None
        elif char in '"\'`':
            quote = char
        elif char in '([{':
            depth += 1
        elif char in ')]}':
            if depth == 0:
                break
            depth -= 1
        elif char == ',' and depth == 0:
            break
        out.append(char)
    return ''.join(out)


def address(source):
    """Turn a string expression into a path in which * stands for a computed part."""
    out, rest = '', source.strip()
    while rest:
        text = re.match(r'(["\'])(.*?)\1', rest, re.S)
        template = re.match(r'`(.*?)`', rest, re.S)
        if text:
            out, rest = out + text[2], rest[text.end():]
        elif template:
            out, rest = out + re.sub(r'\$\{(?:[^{}]|\{[^{}]*\})*\}', '*', template[1]), rest[template.end():]
        else:
            other = re.match(r'[^"\'`]+', rest)
            piece = other[0] if other else rest[0]
            rest = rest[len(piece):]
            if piece.strip(' +()\n\t'):
                out += '*'
    return re.sub(r'\*+', '*', out.split('?')[0])


def frontend(routes):
    """Static scan. A computed address can match more than one route, and an unusual one can be missed."""
    callers = defaultdict(set)
    shapes = [(key, key.split(' ', 1)[0], key.split(' ', 1)[1].removeprefix('/api').strip('/').split('/')) for key in routes]
    for file in sorted((ROOT / 'frontend/src').rglob('*')):
        if file.suffix not in ('.js', '.jsx', '.ts', '.tsx') or 'test' in file.name:
            continue
        text = file.read_text(errors='replace')
        for call in CALL.finditer(text):
            path = address(argument(text, call.end())).removeprefix('/api').strip('/')
            parts = path.split('/')
            if not path or path == '*':
                continue
            spot = f"{file.relative_to(ROOT)}:{text.count(chr(10), 0, call.start()) + 1}"
            for key, verb, route in shapes:
                if verb != call[1].upper():
                    continue
                tail = route
                if parts[0].startswith('*'):
                    # The base is a variable. Compare the fixed end only.
                    tail = route[len(route) - len(parts):] if len(route) >= len(parts) else []
                if len(tail) == len(parts) and any('*' not in p for p in parts) and all(
                        p == '*' or r[:1] == '{' and p or p == r or '*' in p and re.fullmatch(re.escape(p).replace(r'\*', '.*'), r)
                        for p, r in zip(parts, tail)) and any(p == r for p, r in zip(parts, tail)):
                    callers[key].add(spot)
    return callers


def build(rows, inventory):
    groups = defaultdict(list)
    for row in rows:
        groups[row['op']].append(row)
    callers = frontend(inventory['fastapi'])
    out = {}
    for key, handler in sorted(inventory['fastapi'].items(), key=lambda item: (item[0].split()[1], item[0])):
        found = groups.get(key, [])
        good = [r for r in found if r['legacy'] < 400]
        differ = [r for r in found if r['differences']]
        shape = max((r['reply'] for r in good if r.get('reply') is not None), key=lambda v: len(json.dumps(v)), default=None)
        flows = [r for r in found if ' as ' not in r['case'] and 'without CSRF' not in r['case']]
        out[key] = dict(
            handler=handler, java=inventory['spring'].get(key), frontend=sorted(callers.get(key, [])),
            principals=sorted({r['actor'] or 'anonymous' for r in good}),
            refused=sorted({r['actor'] or 'anonymous' for r in found if r['legacy'] in (401, 403)} - {r['actor'] or 'anonymous' for r in good}),
            success=shape, statuses=sorted({r['legacy'] for r in found}), writes=sorted({w for r in good for w in r.get('writes', [])}),
            compared=dict(success=len(good), refusal=len(found) - len(good), accepted=sum(bool(r['accepted']) for r in found), differ=len(differ)),
            reviewed=sorted({d[2] for r in found for d in r['accepted']}),
            tests=sorted({r['case'] for r in flows}) or ['sweep'],
            status='untested' if not found else 'differs' if differ else 'pass' if good else 'refusals only')
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--results', nargs='+', required=True)
    parser.add_argument('--write', action='store_true')
    parser.add_argument('--check', action='store_true', help='fail on an unreviewed difference or when an operation is compared less than recorded')
    args = parser.parse_args()
    rows = [row for name in args.results for row in json.loads(Path(name).read_text())]
    inventory = json.loads((ROOT / 'docs/phase01/inventory.json').read_text())
    table = build(rows, inventory)
    extra = sorted(set(inventory['spring']) - set(inventory['fastapi']))
    summary = dict(operations=len(table), status=dict(Counter(r['status'] for r in table.values())),
                   cases=dict(total=len(rows), same=sum(not r['differences'] and not r['accepted'] for r in rows),
                              reviewed=sum(bool(r['accepted']) and not r['differences'] for r in rows), differ=sum(bool(r['differences']) for r in rows)),
                   without_frontend_caller=sum(not r['frontend'] for r in table.values()), java_only=len(extra))
    print(json.dumps(summary, indent=1))
    for name in ('differs', 'refusals only', 'untested'):
        print(name + ':', *[f'\n  {k}  {v["statuses"]}' for k, v in table.items() if v['status'] == name])
    if args.check:
        known = json.loads(OUT.read_text())['operations']
        now = {k: (v['handler'], v['java'], v['status']) for k, v in table.items()}
        wrong = {k for k in now.keys() | known.keys() if k not in known or now.get(k) != tuple(known[k][name] for name in ('handler', 'java', 'status'))}
        for row in rows:
            if row['differences']:
                print('DIFFERENCE', row['op'], row['case'], json.dumps(row['differences'])[:600])
        if wrong or summary['cases']['differ']:
            raise SystemExit(f'The matrix does not match this run: {sorted(wrong)}. Differences: {summary["cases"]["differ"]}')
    if args.write:
        OUT.parent.mkdir(parents=True, exist_ok=True)
        line = lambda value: json.dumps(value, ensure_ascii=False)
        other = {k: SPRING_ONLY.get(k, 'Internal call between services. The gateway never exposes /internal.') for k in extra}
        # One operation per line keeps a later diff readable.
        rows = ',\n'.join(f'  {line(k)}: {line(v)}' for k, v in table.items())
        OUT.write_text(f'{{\n "summary": {line(summary)},\n "operations": {{\n{rows}\n }},\n "java_only": {json.dumps(other, indent=1, ensure_ascii=False)}\n}}\n')


if __name__ == '__main__':
    main()
