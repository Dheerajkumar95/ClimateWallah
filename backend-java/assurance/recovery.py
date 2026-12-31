"""Lose all databases and bring them back from a backup, and stop MongoDB in the middle of its work. See README.md."""
import argparse
import json
import os
import subprocess
import tempfile
import threading
import time
from pathlib import Path

import pymongo
from pymongo.write_concern import WriteConcern

from lab import HERE, Lab, contract
from load import SIZES, fill
from resilience import Checks, back, free
from scenarios import pdf
from stack import SERVICES

TOOLS = HERE.parent / 'recovery'


def state(client, names, prefix=''):
    """MongoDB's own checksum of every collection, and all indexes."""
    out = {}
    for name in names:
        db = client[prefix + name]
        sums = db.command('dbHash')['collections']
        for table in db.list_collection_names():
            index = sorted((i['name'], json.dumps({k: v for k, v in i.items() if k not in ('v', 'ns')}, sort_keys=True, default=str)) for i in db[table].list_indexes())
            out[f'{name}.{table}'] = (sums.get(table), index)
    return out


def script(name, *args, **env):
    began = time.time()
    done = subprocess.run([str(TOOLS / name), *map(str, args)], env={**os.environ, **{k: str(v) for k, v in env.items()}}, capture_output=True, text=True)
    return done.returncode, round(time.time() - began, 1), (done.stdout + done.stderr).strip()[-300:]


def disaster(checks, size, container, logs):
    with tempfile.TemporaryDirectory(prefix='cw-backup-') as where:
        folder = Path(where)
        env = dict(CW_BACKUP_DIR=folder, CW_BACKUP_KEEP=2, CW_RESTORE_PREFIX='drill_')
        if container:
            env.update(CW_MONGODUMP=f'docker exec {container} mongodump', CW_MONGORESTORE=f'docker exec -i {container} mongorestore')
        with Lab(logs) as stack:
            print('records', sum(fill(stack, SIZES[size]).values()), flush=True)
            side, client, project = stack.spring, stack.client, stack.info['ident']('project', 1, 1, 2026)
            side.login('client')
            raw = pdf('Recovery drawing')
            room = f'/api/collaboration/{project}/messages'
            sent = side.send('POST', room, 'client', dict(body='Before the backup'), files={'file': ('plan.pdf', raw, 'application/pdf')}).data['id']
            for name in (*SERVICES, 'fastapi'):
                stack.procs[name].terminate()
                stack.procs[name].wait()
            mine = [n for n in client.list_database_names() if n.endswith(stack.run)]
            before = state(client, mine)
            code, took, text = script('backup.sh', **env)
            checks.note('backup written and checked', code == 0, text)
            file, = folder.glob('cw-*.archive.gz')
            print(f'       {took} s, {file.stat().st_size >> 20} MB, {len(mine)} databases, {len(before)} collections')

            damaged = folder / 'damaged.archive.gz'
            data = bytearray(file.read_bytes())
            data[len(data) // 2] ^= 1
            damaged.write_bytes(data)
            (folder / 'damaged.archive.gz.sha256').write_text((folder / (file.name + '.sha256')).read_text().replace(file.name, damaged.name))
            drills = lambda: [n for n in client.list_database_names() if n.startswith('drill_')]
            code, _, text = script('restore.sh', damaged, **env)
            checks.note('a backup with one wrong bit is refused before anything is written', code == 1 and not drills(), text)
            code, _, text = script('restore.sh', file, **{**env, 'CW_RESTORE_PREFIX': ''})
            checks.note('a restore without a prefix, over the existing data, is refused', code == 2, text)

            for name in mine:
                client.drop_database(name)
            checks.note('all databases of this run are lost', not [n for n in client.list_database_names() if n.endswith(stack.run)])
            others = set(client.list_database_names())
            code, took, text = script('restore.sh', file, **env)
            found = state(client, mine, 'drill_')
            checks.note('restored: every collection has the same checksum and the same indexes', code == 0 and found == before,
                        f'{took} s ' + (text if code else str([k for k in before if found.get(k) != before[k]][:5])))

            # The services only accept their own database names. The operator moves the checked data there.
            for name in mine:
                for table in client['drill_' + name].list_collection_names():
                    client.admin.command('renameCollection', f'drill_{name}.{table}', to=f'{name}.{table}')
            for name in set(drills()) - others:  # The backup holds every database of this MongoDB, also those of other runs.
                client.drop_database(name)
            began = time.time()
            for name in SERVICES:
                stack.restart(name)
            took = back(stack)
            checks.note('the services work on the restored data, and the old session is still valid', took is not None, f'{round(time.time() - began, 1)} s')
            got = side.send('GET', f'{room}/{sent}/file', 'client')
            checks.note('an uploaded file is complete', got.status == 200 and got.raw == raw)

            for _ in range(2):
                time.sleep(1.1)
                code, _, text = script('backup.sh', **env)
            left = sorted(p.name for p in folder.glob('cw-*.archive.gz'))
            checks.note('only the chosen number of backups stays', code == 0 and len(left) == 2 and file.name not in left, left)
            modes = {oct(p.stat().st_mode & 0o777) for p in folder.glob('cw-*')}
            checks.note('nobody else can read a backup', modes == {'0o600'}, modes)


def crash(checks, rounds):
    """Kill the database process while records are written. Compare what it confirmed with what is there afterwards."""
    # The Java services ask for this confirmation. FastAPI uses the default of the driver.
    journal = WriteConcern('majority', j=True)
    kinds = {'replica set, as the services write': (['--replSet', 'cw'], journal), 'single server, as the services write': ([], journal),
             'single server, default of the driver': ([], WriteConcern())}
    seen = {}

    def run(kind, options, concern):
        port = free()
        name = f'cw-crash-{port}'
        subprocess.run(['docker', 'run', '-d', '--name', name, '-p', f'127.0.0.1:{port}:27017', 'mongo:8.0', *options], check=True, stdout=subprocess.DEVNULL)
        lost = count = 0
        try:
            for turn in range(rounds):
                client = pymongo.MongoClient('127.0.0.1', port, serverSelectionTimeoutMS=30000, retryWrites=False, directConnection=True)
                if options and not turn:
                    client.admin.command('replSetInitiate', dict(_id='cw', members=[dict(_id=0, host='127.0.0.1:27017')]))
                while not client.admin.command('hello').get('isWritablePrimary'):
                    time.sleep(.2)
                table, confirmed = client.drill.get_collection(f'turn{turn}', write_concern=concern), []
                table.insert_one(dict(_id='first'))

                def work(crew):
                    n = 0
                    try:
                        while True:
                            table.insert_one(dict(_id=f'{crew}-{n}'))
                            confirmed.append(f'{crew}-{n}')
                            n += 1
                    except pymongo.errors.PyMongoError:
                        pass
                crews = [threading.Thread(target=work, args=(c,)) for c in range(4)]
                [t.start() for t in crews]
                time.sleep(1)
                subprocess.run(['docker', 'kill', '-s', 'KILL', name], check=True, stdout=subprocess.DEVNULL)
                [t.join() for t in crews]
                subprocess.run(['docker', 'start', name], check=True, stdout=subprocess.DEVNULL)
                lost += len(set(confirmed) - {row['_id'] for row in table.find({}, {'_id': 1})})
                count += len(confirmed)
                client.close()
            seen[kind] = dict(confirmed=count, lost=lost)
        finally:
            subprocess.run(['docker', 'rm', '-f', '-v', name], stdout=subprocess.DEVNULL)
    crew = [threading.Thread(target=run, args=(kind, *how)) for kind, how in kinds.items()]
    [t.start() for t in crew]
    [t.join() for t in crew]
    # A single server can lose the last confirmed changes, so its numbers are only reported. See README.md.
    safe = seen.get('replica set, as the services write', dict(confirmed=0, lost=1))
    checks.note('database killed: a replica set, also with one member, keeps every confirmed change', safe['lost'] == 0 and safe['confirmed'] > 100, seen)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--parts', default='disaster,crash', help='crash needs docker')
    parser.add_argument('--size', choices=SIZES, default='small')
    parser.add_argument('--container', help='container of MongoDB, if mongodump and mongorestore are not installed here')
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--out', default='/tmp/recovery.json')
    parser.add_argument('--logs')
    args, checks = parser.parse_args(), Checks()
    for part in args.parts.split(','):
        disaster(checks, args.size, args.container, args.logs) if part == 'disaster' else crash(checks, args.rounds)
    failed = [row for row in checks.rows if not row['passed']]
    json.dump(checks.rows, open(args.out, 'w'), indent=1)
    print(f'{len(checks.rows)} checks, {len(failed)} failed')
    raise SystemExit(1 if failed else 0)


if __name__ == '__main__':
    main()
