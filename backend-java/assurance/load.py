"""Measure response times, errors and memory of the Java services and FastAPI under load, on synthetic records. See README.md."""
import argparse
import copy
import json
import multiprocessing as mp
import random
import statistics
import sys
import time
import uuid
from collections import defaultdict
from datetime import datetime, timedelta, timezone

from lab import JAVA_SIDE, Lab, memory, seconds

SIZES = dict(small=.1, medium=1, large=4)
# About ten years of a mid-size customer base at size 1.
ROWS = dict(users=2000, certification_projects=1500, energy_audits=1500, energy_bills=18000, notifications=40000, payment_orders=8000,
            audit_logs=20000, leads=8000, enquiries=4000, room_messages=20000)


def fill(stack, scale):
    """Copy the seeded records many times, with new identifiers and owners, into both databases."""
    now, rng = datetime.now(timezone.utc), random.Random(6)
    fresh = lambda: str(uuid.UUID(int=rng.getrandbits(128), version=4))
    samples = {name: list(stack.old[name].find()) for name in ROWS}
    ident = stack.info['ident']
    people = {role: [fresh() for _ in range(int(ROWS['users'] * scale) // 3)] for role in ('client', 'reviewer', 'auditor')}
    # The account that is measured is busier than others: it owns 1 in 60 records.
    busy = {role: ident('user', role, 1) for role in people}
    owner = lambda role: busy[role] if rng.random() < 1 / 60 else rng.choice(people[role])
    kept = {}
    for name, count in ROWS.items():
        count, rows = max(20, int(count * scale)), []
        for n in range(count):
            row = copy.deepcopy(rng.choice(samples[name]))
            row.pop('_id', None)
            key = fresh()
            row['id'] = key
            stamp = (now - timedelta(minutes=rng.randrange(60 * 24 * 900))).isoformat()
            for field in ('created_at', 'updated_at', 'submitted_at', 'paid_at', 'changed_at'):
                if row.get(field):
                    row[field] = stamp
            if name == 'users':
                role = ('client', 'reviewer', 'auditor')[n % 3]
                if n // 3 >= len(people[role]):
                    continue
                row = dict(copy.deepcopy(next(s for s in samples[name] if s['role'] == role)), id=people[role][n // 3], created_at=stamp)
                row.pop('_id')
                row.update(email=f'load{n}@example.com', public_id=f'LOAD-{n:06d}', name=f'Load Person {n}')
            elif name == 'certification_projects':
                row.update(client_id=owner('client'), reviewer_id=owner('reviewer'), name=f'Load Project {n}')
            elif name == 'energy_audits':
                row.update(client_id=owner('client'), auditor_id=owner('auditor'))
            elif name == 'energy_bills':
                audit = kept['energy_audits'][n // 12 % len(kept['energy_audits'])]
                row.update(audit_id=audit, month=f'{2025 + n % 12 // 12}-{n % 12 + 1:02d}', sha256=key.replace('-', '') * 2)
            elif name == 'notifications':
                row.update(user_id=owner(rng.choice(('client', 'reviewer', 'auditor'))), key=key, read=rng.random() < .8)
            elif name == 'payment_orders':
                row.update(owner_id=owner('client'), request_key=key, provider_order_id='order_' + key, razorpay_order_id='order_' + key,
                           transaction_id='pay_' + key, project_id=rng.choice(kept['certification_projects']))
            elif name == 'room_messages':
                row.update(project=ident('project', 1, 1, 2026) if rng.random() < .02 else rng.choice(kept['certification_projects']))
            rows.append(row)
        kept[name] = [row['id'] for row in rows]
        for table in (stack.old[name], stack.target(name)):
            for at in range(0, len(rows), 1000):
                table.insert_many([dict(row) for row in rows[at:at + 1000]])
    return {name: len(ids) for name, ids in kept.items()}


def plan(stack):
    """What the people of the application do, with weights. Every entry has one actor."""
    ident = stack.info['ident']
    project, audit = ident('project', 1, 1, 2026), ident('audit', 1, 1, 2025)
    read = lambda weight, actor, path: (weight, 'GET', path, actor, None)
    return [
        read(6, None, '/api/public/home'), read(4, None, '/api/public/services'), read(3, None, '/api/public/projects'), read(2, None, '/api/public/settings'),
        read(8, 'client', '/api/auth/me'), read(8, 'client', '/api/workspace/notifications'), read(6, 'client', '/api/workspace/dashboard'),
        read(6, 'client', '/api/client/projects'), read(6, 'client', f'/api/client/projects/{project}'), read(3, 'client', f'/api/client/projects/{project}/assessment'),
        read(4, 'client', '/api/energy/audits'), read(4, 'client', f'/api/energy/audits/{audit}'), read(2, 'client', f'/api/collaboration/{project}/feed'),
        read(1, 'client', '/api/client/invoices'), read(4, 'reviewer', '/api/reviewer/assignments'), read(3, 'reviewer', f'/api/reviewer/projects/{project}'),
        read(3, 'auditor', '/api/energy/audits'), read(2, 'root', '/api/admin/overview'), read(2, 'root', '/api/admin/portal/certification-projects'),
        read(2, 'root', '/api/admin/leads'), read(1, 'root', '/api/admin/portal/billing-report'), read(1, 'root', '/api/admin/portal/audit-logs'),
        read(1, 'root', '/api/admin/portal/clients'), read(1, 'root', '/api/admin/dashboard'),
        (3, 'POST', '/api/workspace/notifications/read-all', 'client', {}),
        (3, 'POST', f'/api/collaboration/{project}/messages', 'client', dict(body='Synthetic load message', kind='Message')),
        (1, 'PATCH', '/api/admin/leads/lead-1', 'root', dict(admin_note='Synthetic load note')),
    ]


def work(side, jobs, until, seed, out):
    rng, rows = random.Random(seed), []
    side.links = {}
    weights = [job[0] for job in jobs]
    while time.time() < until:
        _, method, path, actor, body = rng.choices(jobs, weights)[0]
        began = time.perf_counter()
        try:
            got = side.send(method, path, actor, body, files={} if path.endswith('/messages') else None)
            status = got.status
        except Exception as failure:
            status = type(failure).__name__
            side.links = {}
        rows.append((f'{method} {path}', status, (time.perf_counter() - began) * 1000))
    out.put(rows)


def burst(side, jobs, people, duration):
    """People who click without a pause, so the server is asked for as much as it can give."""
    queue, until = mp.Queue(), time.time() + duration
    crew = [mp.Process(target=work, args=(side, jobs, until, n, queue)) for n in range(people)]
    [one.start() for one in crew]
    rows = [row for _ in crew for row in queue.get()]
    [one.join() for one in crew]
    return rows


def digest(rows, duration):
    def times(values):
        values = sorted(values)
        pick = lambda share: round(values[min(len(values) - 1, int(len(values) * share))], 1)
        return dict(p50=pick(.5), p95=pick(.95), p99=pick(.99), worst=round(values[-1], 1))
    groups = defaultdict(list)
    for name, status, took in rows:
        groups[name].append((status, took))
    failed = [status for _, status, _ in rows if not isinstance(status, int) or status >= 400]
    return dict(requests=len(rows), per_second=round(len(rows) / duration, 1), failed=len(failed), statuses=sorted({str(s) for s in failed}), **times([t for *_, t in rows]),
                operations={name: dict(count=len(part), failed=sum(not isinstance(s, int) or s >= 400 for s, _ in part), **times([t for _, t in part]))
                            for name, part in sorted(groups.items())})


def check(runs, limits):
    """Every limit that a Java run breaks. A run without any request also counts as broken."""
    found = []
    for run in runs:
        if run['side'] != 'java':
            continue
        name, slow = f"{run['people']} people", limits['operation_p95_ms']
        if run['failed'] > limits['failed'] or not run['requests']:
            found.append(f"{name}: {run['failed']} of {run['requests']} requests failed {run['statuses']}")
        if run['p95'] > limits['p95_ms']:
            found.append(f"{name}: p95 {run['p95']} ms, limit {limits['p95_ms']} ms")
        if sum(run['memory'].values()) > limits['memory_mb']:
            found.append(f"{name}: memory {sum(run['memory'].values())} MB, limit {limits['memory_mb']} MB")
        found += [f"{name}: {op} p95 {row['p95']} ms, limit {slow} ms" for op, row in run['operations'].items() if row['p95'] > slow]
    return found


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--size', choices=SIZES, default='medium', help='amount of synthetic records')
    parser.add_argument('--people', default='5,20,50', help='simultaneous people without pauses, one run per number')
    parser.add_argument('--seconds', type=int, default=15)
    parser.add_argument('--cpu', help='processors of the services, for example 0. MongoDB must be limited separately')
    parser.add_argument('--heap', help='heap of each service, for example 160m')
    parser.add_argument('--limits', help='file with the largest accepted values. A higher value fails the run')
    parser.add_argument('--sides', default='java,fastapi')
    parser.add_argument('--out', default='/tmp/load.json')
    parser.add_argument('--logs')
    args = parser.parse_args()
    report = dict(size=args.size, cpu=args.cpu, heap=args.heap, runs=[])
    with Lab(args.logs, cpu=args.cpu, heap=args.heap) as stack:
        idle = {name: memory(proc.pid) for name, proc in stack.procs.items()}
        report['rows'] = fill(stack, SIZES[args.size])
        print('records', report['rows'], flush=True)
        jobs = plan(stack)
        for name in args.sides.split(','):
            side = stack.spring if name == 'java' else stack.legacy
            for actor in ('client', 'reviewer', 'auditor', 'root'):
                side.login(actor)
            burst(side, jobs, 4, 8)  # The first requests load classes and connections.
            owned = JAVA_SIDE if name == 'java' else ('fastapi',)
            for people in map(int, args.people.split(',')):
                before = {n: seconds(stack.procs[n].pid) for n in owned}
                result = digest(burst(side, jobs, people, args.seconds), args.seconds)
                result.update(side=name, people=people, memory={n: memory(stack.procs[n].pid) for n in owned},
                              cpu={n: round((seconds(stack.procs[n].pid) - before[n]) / args.seconds, 2) for n in owned})
                report['runs'].append(result)
                print(f"{name} {people:3} people: {result['per_second']:7} requests/s, p50 {result['p50']} ms, p95 {result['p95']} ms, p99 {result['p99']} ms, "
                      f"failed {result['failed']} {result['statuses'] or ''}, memory {sum(result['memory'].values())} MB", flush=True)
        report['idle_memory'] = idle
    broken = []
    if args.limits:
        report['limits'] = json.load(open(args.limits))
        report['broken'] = broken = check(report['runs'], report['limits'])
    json.dump(report, open(args.out, 'w'), indent=1)
    print('\n'.join(broken) or 'within the limits' if args.limits else 'no limits given')
    raise SystemExit(1 if broken else 0)


if __name__ == '__main__':
    main()
