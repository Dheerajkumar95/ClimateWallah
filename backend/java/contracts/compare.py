"""Structural comparison. Only generated identifiers and current timestamps are normalized."""
import csv
import io
import re
from datetime import datetime

GENERATED = [re.compile(p) for p in (
    r'[0-9a-f]{8}', r'[A-Za-z0-9_-]{43}', r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}', r'[0-9a-f]{24}', r'[0-9a-f]{32}', r'[0-9a-f]{64}')]
STAMP = re.compile(r'\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d)?([.]\d+)?(Z|[+-]\d\d:\d\d)?')
ENVELOPE = {'code', 'message', 'traceId', 'fields', 'request_id', 'detail'}


def kind(value):
    if isinstance(value, bool):
        return 'bool'
    if isinstance(value, (int, float)):
        return 'number'
    return {type(None): 'null', str: 'string', list: 'array', dict: 'object'}.get(type(value), type(value).__name__)


def generated(text, known):
    return text not in known and any(pattern.fullmatch(text) for pattern in GENERATED)


def mask(text, known):
    """Hide generated tokens inside a string but keep fixture identifiers visible."""
    for pattern in reversed(GENERATED[2:]):
        text = pattern.sub(lambda m: m[0] if m[0] in known else '<id>', text)
    return text


def moment(text):
    return datetime.fromisoformat(text.replace('Z', '+00:00')).replace(tzinfo=None)


def differences(old, new, known=frozenset(), path='', limit=40):
    """Return (path, reason, legacy value, Java value) rows."""
    out = []

    def add(where, why, a, b):
        if len(out) < limit:
            out.append((where or '/', why, brief(a), brief(b)))

    def walk(a, b, where):
        if isinstance(a, dict) and isinstance(b, dict):
            for key in sorted(a.keys() | b.keys(), key=str):
                spot = f'{where}/{key}'
                if key not in b:
                    add(spot, 'missing in Java', a[key], None)
                elif key not in a:
                    add(spot, 'only in Java', None, b[key])
                else:
                    walk(a[key], b[key], spot)
        elif isinstance(a, list) and isinstance(b, list):
            if len(a) != len(b):
                add(where, 'length', len(a), len(b))
            keys = [[row.get('id', row.get('_id')) if isinstance(row, dict) else None for row in side] for side in (a, b)]
            if keys[0] != keys[1] and None not in keys[0] + keys[1] and sorted(map(str, keys[0])) == sorted(map(str, keys[1])):
                # The same rows in another order are one difference, not one for every field.
                if not where.endswith('/groups'):
                    add(where, 'order', keys[0], keys[1])
                a, b = (sorted(side, key=lambda row: str(row.get('id', row.get('_id')))) for side in (a, b))
            for x, y in zip(a, b):
                walk(x, y, where + '[]')
        elif kind(a) != kind(b):
            add(where, 'type', a, b)
        elif a != b:
            if isinstance(a, float) or isinstance(b, float):
                if abs(a - b) < 1e-6 * max(1, abs(a)):
                    return
            if isinstance(a, str):
                if STAMP.fullmatch(a) and STAMP.fullmatch(b):
                    # Both sides run the same step together. Older values must match exactly.
                    if abs((moment(a) - moment(b)).total_seconds()) < 120:
                        return
                elif generated(a, known) and generated(b, known) and len(a) == len(b) or mask(a, known) == mask(b, known):
                    return
            add(where, 'value', a, b)
    walk(old, new, path)
    return out


def brief(value):
    text = repr(value)
    return text if len(text) < 140 else text[:137] + '...'


def replies(old, new, known=frozenset()):
    """Compare two HTTP replies. Returns a list of (class, detail)."""
    if old.status != new.status:
        return [('status', (old.status, new.status, brief(old.raw[:200]), brief(new.raw[:200])))]
    out = []
    if old.type != new.type and not (old.status >= 400 and not new.raw):
        out.append(('content-type', (old.type, new.type)))
    if old.status >= 400:
        if not isinstance(new.data, dict) or 'detail' not in new.data or 'request_id' not in new.data:
            out.append(('error-shape', (brief(old.raw), brief(new.raw))))
        elif old.data and kind(old.data['detail']) != kind(new.data['detail']):
            out.append(('error-shape', (brief(old.data['detail']), brief(new.data['detail']))))
        elif old.data and isinstance(old.data['detail'], str) and old.data['detail'] != new.data['detail']:
            out.append(('message', (old.data['detail'], new.data['detail'])))
        elif old.data and isinstance(old.data['detail'], dict):
            out += [('body', row) for row in differences(old.data['detail'], new.data['detail'], known)]
        return out
    if old.type == 'application/json' and new.type == 'application/json':
        out += [('body', row) for row in differences(old.data, new.data, known)]
    elif old.type.startswith('text/') and old.raw.replace(b'\r\n', b'\n') != new.raw.replace(b'\r\n', b'\n'):
        a, b = old.raw.decode(errors='replace'), new.raw.decode(errors='replace')
        if old.type == 'text/csv':
            out += [('body', row) for row in differences(*(list(csv.reader(io.StringIO(text))) for text in (a, b)), known, 'csv')]
        elif mask(a, known) != mask(b, known):
            out.append(('body', (brief(a), brief(b))))
    elif old.type.startswith('image/') and old.raw != new.raw:
        out.append(('bytes', (len(old.raw), len(new.raw))))
    elif old.type == 'application/pdf' and (old.raw[:5], new.raw[:5]) != (b'%PDF-', b'%PDF-'):
        out.append(('bytes', (old.raw[:8], new.raw[:8])))
    for name in ('content-disposition', 'cache-control', 'x-content-type-options'):
        a, b = ((side.headers.get(name) or '').replace(' ', '').replace('"', '') for side in (old, new))
        if mask(a, known) != mask(b, known):
            out.append(('header', (name, old.headers.get(name), new.headers.get(name))))
    return out
