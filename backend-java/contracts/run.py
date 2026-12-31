"""Compare FastAPI and Java behavior on separate seeded databases. See README.md."""
import argparse
import json
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path

import accepted
import scenarios
import sweep
from compare import kind
from stack import ACTORS, Stack


def plans(stack):
    """Every Java query that scanned a collection, with the largest scan seen. MongoDB's own profiler records them."""
    found = {}
    for name in stack.client.list_database_names():
        if not name.endswith(stack.run) or name == stack.old.name:
            continue
        for row in stack.client[name]['system.profile'].find({'planSummary': {'$exists': True}, 'appName': {'$ne': 'contract-harness'},
                                                                      'ns': {'$not': {'$regex': 'system[.]'}}}):
            key = (row['ns'].split('.', 1)[1], row['op'], row['planSummary'])
            command = row.get('command', {})
            fields = sorted((command.get('filter') or command.get('q') or {}).keys())
            entry = found.setdefault(key, dict(collection=key[0], op=key[1], plan=key[2], calls=0, max_examined=0, filters=[]))
            entry['calls'] += 1
            entry['max_examined'] = max(entry['max_examined'], row.get('docsExamined', 0))
            if fields not in entry['filters'] and len(entry['filters']) < 8:
                entry['filters'].append(fields)
    return sorted(found.values(), key=lambda e: (e['collection'], e['op'], e['plan']))


def shape(reply):
    """Field names and value types of a successful FastAPI reply, without any value."""
    data, name = reply.data, lambda v: kind(v)
    if reply.type != 'application/json':
        return reply.type
    if isinstance(data, list):
        return [{k: name(v) for k, v in data[0].items()} if isinstance(data[0], dict) else name(data[0])] if data else []
    return {k: name(v) for k, v in data.items()} if isinstance(data, dict) else name(data)


class Results:
    def __init__(self):
        self.rows = []

    def note(self, op, case, actor, old, new, found, writes=()):
        open_, known = [], []
        for kind, detail in found:
            detail = list(map(str, detail))
            why = accepted.reason(op, kind, detail)
            (known if why else open_).append([kind, detail] + ([why] if why else []))
        self.rows.append(dict(op=op, case=case, actor=actor, legacy=old.status, java=new.status, differences=open_, accepted=known,
                              reply=shape(old) if old.status < 400 else None, writes=sorted(writes)))


    def broken(self, name, failure):
        self.rows.append(dict(op='SCENARIO ' + name, case=name + ': stopped', actor=None, legacy=0, java=0,
                              differences=[['scenario', [repr(failure)[:300]]]]))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--logs')
    parser.add_argument('--out', default='/tmp/contract-results.json')
    parser.add_argument('--scenario')
    parser.add_argument('--plans', help='record the query plans of the Java services in this file')
    parser.add_argument('--only', choices=('sweep', 'flows'))
    args = parser.parse_args()
    results, started = Results(), time.time()
    with Stack(args.logs) as stack:
        for side in (stack.legacy, stack.spring):
            for actor in ACTORS:
                side.login(actor)
        if args.plans:
            for owner in ('identity', 'public', 'cert', 'energy', 'pay', 'views'):
                base = stack.base(owner)
                base.create_collection('system.profile', capped=True, size=64 << 20)
                base.command('profile', 2)
        print('ready', round(time.time() - started, 1))
        if args.only != 'flows':
            sweep.run(stack, results.note)
            print('sweep', round(time.time() - started, 1))
        if args.only != 'sweep':
            scenarios.run(stack, results, args.scenario)
            print('flows', round(time.time() - started, 1))
        if args.plans:
            Path(args.plans).write_text(json.dumps(plans(stack), indent=1))
    Path(args.out).write_text(json.dumps(results.rows, indent=1))
    print(len(results.rows), Counter(k for r in results.rows for k in ({d[0] for d in r['differences']} or {'same'})))


if __name__ == '__main__':
    main()
