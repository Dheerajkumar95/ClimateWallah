"""Run one business step on both implementations and compare the reply and the durable records it changed."""
import copy
import re
from concurrent.futures import ThreadPoolExecutor

from compare import differences, replies
from stack import RENAMED

# Bookkeeping that carries no business meaning, or that only one implementation needs.
SKIP = {'auth_sessions': 'Session storage has its own checks in the session scenario.',
        'login_attempts': 'Throttle counters.', 'rate_limits': 'Throttle counters.', 'energy_signup_limits': 'Throttle counters.', 'counters': 'Public identifier sequences.'}
INTERNAL = {'_id', 'pendingActivity', 'appliedBillEvents'}


class Flow:
    pool = ThreadPoolExecutor(2)

    def __init__(self, stack, results, name):
        self.stack, self.results, self.name = stack, results, name
        self.sides = (stack.legacy, stack.spring)
        self.vars = ({}, {})
        self.known = stack.known
        self.routes = [(k.split(' ', 1)[0], re.compile(re.sub(r'\{[^}]+\}', '[^/]+', k.split(' ', 1)[1]) + '$'), k)
                       for k in sorted(stack.inventory['fastapi'], key=lambda k: k.count('{'))]
        self.shot, self.seen = None, set()

    def op(self, method, path):
        path = path.split('?')[0]
        return next(key for verb, pattern, key in self.routes if verb == method and pattern.match(path))

    def set(self, collection, query, change, side=None):
        """Arrange the same precondition directly in both disposable databases."""
        for n, table in enumerate((self.stack.old[collection], self.stack.target(collection))):
            if side in (None, n):
                table.update_one(self.fill(query, n), self.fill(change, n))
        self.shot = None

    def put(self, collection, row):
        """Add the same record directly to both disposable databases."""
        for n, table in enumerate((self.stack.old[collection], self.stack.target(collection))):
            table.insert_one(copy.deepcopy(self.fill(row, n)))
        self.shot = None

    def fill(self, value, n):
        if isinstance(value, str):
            if value.startswith('$') and value[1:] in self.vars[n]:
                return self.vars[n][value[1:]]
            return re.sub(r'\{(\w+)\}', lambda m: str(self.vars[n].get(m[1], m[0])), value)
        if isinstance(value, dict):
            return {self.fill(k, n) if k[:1] != '$' else k: self.fill(v, n) for k, v in value.items()}
        if isinstance(value, list):
            return [self.fill(v, n) for v in value]
        return value(self.vars[n]) if callable(value) else value

    def snapshot(self):
        def legacy(_):
            return {name: rows(self.stack.old[name]) for name in self.stack.old.list_collection_names()
                    if name not in SKIP and not name.endswith(('.chunks', '.files'))} | {'stored files': stored(self.stack.old)}

        def java(_):
            out = {}
            seen = {}
            for name in self.names:
                table = self.stack.target(name)
                seen[(table.database.name, table.name)] = name
            files = {}
            for owner in {t.split('_')[1] for t, _ in seen}:
                base = self.stack.base(owner)
                files.update(stored(base))
                for name in base.list_collection_names():
                    logical = seen.get((base.name, name))
                    if logical and not name.endswith('.chunks'):
                        out[logical] = rows(base[name])
            # Client invitations and website staff share one FastAPI collection. Identity owns the invitations.
            out['team_members'] = {**out.get('team_members', {}), **rows(self.stack.base('identity')['team_members'])}
            return out | {'stored files': files}
        self.names = [n for n in self.stack.owners if n not in SKIP and not n.endswith('.files')]
        return tuple(self.pool.map(lambda job: job(0), (legacy, java)))

    def step(self, case, method, path, actor=None, body=None, *, files=None, save=None, expect=200, stored=True, headers=None, **more):
        """expect is the documented result of the existing application. A different one means that the scenario is wrong."""
        paths = [self.fill(path, n) for n in (0, 1)]
        op = self.op(method, paths[0])
        stored = stored and method != 'GET'
        if stored and self.shot is None:
            self.shot = self.snapshot()
        if body is False:
            body = None
        elif body is None and method in ('POST', 'PUT', 'PATCH') and files is None and 'raw' not in more:
            body = {}
        raw = more.pop('raw', None)

        def call(n):
            data = raw(self.vars[n], n) if raw else self.fill(body, n)
            extra = headers(self.vars[n], n) if callable(headers) else headers
            return self.sides[n].send(method, paths[n], actor, data[0] if raw else data, files=files,
                                      headers={**(extra or {}), **(data[1] if raw else {})}, **more)
        a, b = self.pool.map(call, (0, 1))
        found = replies(a, b, self.known)
        if expect and a.status != expect:
            found.append(('scenario', (f'expected {expect}', a.status, repr(a.raw[:300]))))
        writes = ()
        if stored:
            after = self.snapshot()
            writes = changes(self.shot[0], after[0])
            # A stored difference stays in the record. Report it only at the step that introduced it.
            for row in written(self.shot, after, self.known):
                key = tuple(re.sub(r'\d{4}-\d\d-\d\dT[^\']+', '<time>', str(part)) for part in row)
                if key not in self.seen:
                    self.seen.add(key)
                    found.append(('storage', row))
            self.shot = after
        self.results.note(op, f'{self.name}: {case}', actor, a, b, found, writes)
        for n, reply in enumerate((a, b)):
            for name, pick in (save or {}).items():
                try:
                    self.vars[n][name] = pick(reply.data) if callable(pick) else dig(reply.data, pick)
                except (KeyError, IndexError, TypeError):
                    self.vars[n][name] = f'missing-{name}'
        return a, b


def dig(value, path):
    for part in path.split('.'):
        value = value[int(part)] if isinstance(value, list) else value[part]
    return value


def rows(table):
    return {str(row['_id']): row for row in table.find()}


def stored(base):
    """Each Java service keeps the files of its own records, so files are compared together by size.
    FastAPI stores certificate documents at approval. Java builds them from the same record on download."""
    return {str(row['_id']): dict(length=row['length']) for name in base.list_collection_names() if name.endswith('.files')
            for row in base[name].find({'filename': {'$not': re.compile('^certificates/')}}, {'length': 1})}


def changes(before, after):
    out = {}
    for name in before.keys() | after.keys():
        old, new = before.get(name, {}), after.get(name, {})
        added = [strip(row) for key, row in new.items() if key not in old]
        gone = sorted(str(old[key].get('id', key)) for key in old if key not in new)
        edits = {}
        for key, row in new.items():
            if key in old and strip(old[key]) != strip(row):
                was = old[key]
                edits[str(row.get('id', key))] = {field: row.get(field, '<removed>') for field in was.keys() | row.keys()
                                                  if field not in INTERNAL and was.get(field, '<absent>') != row.get(field, '<absent>')}
        if added or gone or edits:
            out[name] = dict(added=added, removed=len(gone), changed=edits)
    return out


def strip(row):
    return {k: plain(v) for k, v in row.items() if k not in INTERNAL}


def plain(value):
    if isinstance(value, dict):
        return {k: plain(v) for k, v in value.items()}
    if isinstance(value, list):
        return [plain(v) for v in value]
    return value if isinstance(value, (str, int, float, bool, type(None))) else str(value)


def written(before, after, known):
    old, new = (changes(b, a) for b, a in zip(before, after))
    out = []
    for name in sorted(old.keys() | new.keys()):
        a, b = old.get(name), new.get(name)
        if a is None or b is None:
            row = a or b
            text = f"added {len(row['added'])}, changed {[sorted(v) for v in row['changed'].values()]}, removed {row['removed']}"
            out.append((name, 'only written by ' + ('Java' if a is None else 'FastAPI'), text, ''))
            continue
        # Records with new identifiers are paired by their readable content.
        order = lambda row: (str(row.get('user_id', '')), str(row.get('title', row.get('event', row.get('name', row.get('action', ''))))))
        a, b = (dict(row, added=sorted(row['added'], key=order), changed=pair(row['changed'], known)) for row in (a, b))
        out += [(name + path, why, x, y) for path, why, x, y in differences(plain(a), plain(b), known)]
    return out


def pair(edits, known):
    """Rows created earlier in a scenario have different identifiers on each side, so they are numbered."""
    fresh = 0
    out = {}
    for key, row in edits.items():
        if key not in known:
            fresh += 1
            key = f'new-{fresh}'
        out[key] = row
    return out
