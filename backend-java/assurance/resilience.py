"""Stop the database, the identity service and other services while requests arrive, and check answers, recovery and alerts. See README.md."""
import argparse
import http.client
import http.server
import json
import os
import re
import select
import shutil
import socket
import subprocess
import tempfile
import threading
import time
from pathlib import Path

from lab import HERE, Lab, contract
from stack import SERVICES

PROBES = dict(identity=('client', '/api/auth/me'), public=(None, '/api/public/home'), certification=('client', '/api/client/projects'),
              energy=('client', '/api/energy/audits'), payments=('client', '/api/client/invoices'), insights=('client', '/api/workspace/notifications'))
IMAGES = dict(prometheus='prom/prometheus:v3.17.0', alertmanager='prom/alertmanager:v0.35.1')


def free():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


class Wire:
    """A TCP connection to MongoDB that can be cut or can fall silent."""

    def __init__(self, port):
        self.target, self.mode, self.pairs = port, 'open', []
        self.server = socket.create_server(('127.0.0.1', 0), backlog=200)
        self.port = self.server.getsockname()[1]
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            near, _ = self.server.accept()
            if self.mode == 'cut':
                near.close()
                continue
            far = socket.create_connection(('127.0.0.1', self.target))
            self.pairs.append((near, far))
            threading.Thread(target=self.pump, args=(near, far), daemon=True).start()

    def pump(self, near, far):
        try:
            while True:
                if self.mode == 'silent':
                    time.sleep(.05)
                    continue
                for ready in select.select([near, far], [], [], .1)[0]:
                    data = ready.recv(65536)
                    if not data:
                        return
                    (far if ready is near else near).sendall(data)
        except (OSError, ValueError):
            pass
        finally:
            near.close()
            far.close()

    def set(self, mode):
        self.mode = mode
        if mode == 'cut':
            for pair in self.pairs:
                for end in pair:
                    try:
                        end.shutdown(socket.SHUT_RDWR)
                    except OSError:
                        pass
            self.pairs = []


class Checks:
    def __init__(self):
        self.rows = []

    def note(self, name, good, detail=''):
        self.rows.append(dict(check=name, passed=bool(good), detail=str(detail)))
        print('ok    ' if good else 'FAILED', name, detail, flush=True)


def ask(port, path):
    link = http.client.HTTPConnection('127.0.0.1', port, timeout=60)
    try:
        link.request('GET', path)
        got = link.getresponse()
        got.read()
        return got.status
    except OSError as failure:
        return type(failure).__name__
    finally:
        link.close()


def probe(stack, names=SERVICES):
    """All services at the same time: status and seconds."""
    out = {}

    def one(name):
        side = contract.Side('probe', stack.spring.locate)
        side.jars = stack.spring.jars
        actor, path = PROBES[name]
        began = time.time()
        try:
            status = side.send('GET', path, actor).status
        except Exception as failure:
            status = type(failure).__name__
        out[name] = (status, round(time.time() - began, 1))
    crew = [threading.Thread(target=one, args=(name,)) for name in names]
    [t.start() for t in crew]
    [t.join() for t in crew]
    return out


def back(stack, names=SERVICES, limit=30):
    began = time.time()
    while time.time() - began < limit:
        got = probe(stack, names)
        if all(status == 200 for status, _ in got.values()):
            return round(time.time() - began, 1)
        time.sleep(.5)
    return None


def outages(stack, wire, checks):
    got = probe(stack)
    checks.note('all services answer', all(s == 200 for s, _ in got.values()), got)

    wire.set('cut')
    got = probe(stack)
    checks.note('database gone: every request ends with 503 within 8 seconds', all(s == 503 and t < 8 for s, t in got.values()), got)
    states = {n: (ask(stack.ports[n], '/livez'), ask(stack.ports[n], '/readyz')) for n in SERVICES}
    checks.note('database gone: services are alive but not ready', all(s == (200, 503) for s in states.values()), states)
    wire.set('open')
    checks.note('database back: all services continue without a restart', (took := back(stack)) is not None, f'{took} s')

    wire.set('silent')
    got = probe(stack)
    checks.note('database silent: every request ends with 503 within 26 seconds', all(s == 503 and t < 26 for s, t in got.values()), got)
    wire.set('cut')
    wire.set('open')
    checks.note('database answers again: all services continue', (took := back(stack)) is not None, f'{took} s')

    stack.procs['identity'].kill()
    stack.procs['identity'].wait()
    others = [n for n in SERVICES if n not in ('identity', 'public')]
    got = probe(stack, others)
    checks.note('identity killed: signed-in requests end with 503 within 5 seconds', all(s == 503 and t < 5 for s, t in got.values()), got)
    checks.note('identity killed: the public website still answers', probe(stack, ['public'])['public'][0] == 200)
    stack.restart('identity')
    checks.note('identity started again: the old sessions are still valid', (took := back(stack)) is not None, f'{took} s')

    for name in ('payments', 'certification', 'energy', 'insights', 'public'):
        stack.procs[name].kill()
        stack.procs[name].wait()
        rest = probe(stack, [n for n in SERVICES if n != name])
        stack.restart(name)
        took = back(stack)
        checks.note(f'{name} killed: the other services answer, and it works again after its start', took is not None and all(s == 200 for s, _ in rest.values()), rest)


def alarms(stack, wire, checks, ports):
    """The real alert rules with short waiting times, a real Prometheus and Alertmanager, and a receiver on loopback."""
    heard = []

    class Receiver(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            for alert in json.loads(self.rfile.read(int(self.headers['Content-Length'])))['alerts']:
                heard.append((alert['labels']['alertname'], alert['labels'].get('service'), alert['status']))
            self.send_response(200)
            self.end_headers()

        def log_message(self, *_):
            pass
    receiver = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Receiver)
    threading.Thread(target=receiver.serve_forever, daemon=True).start()
    here, web, manager = Path(tempfile.mkdtemp(prefix='cw-alarms-')), free(), free()
    here.chmod(0o755)
    rules = (HERE.parent / 'monitoring/alerts.yml').read_text()
    (here / 'alerts.yml').write_text(re.sub(r'(?m)^(\s+for:) \d+m$', r'\1 2s', rules))
    text = (HERE.parent / 'monitoring/prometheus.yml').read_text().replace('scrape_interval: 30s', 'scrape_interval: 4s').replace(': 30s', ': 1s').replace('127.0.0.1:9093', f'127.0.0.1:{manager}')
    text = re.sub(r".*19080.*\n|.*job_name: worker\n(.*\n)*", '', text)  # The gateway and the job worker do not run here.
    for name, port in ports.items():
        text = re.sub(r"127\.0\.0\.1:\d+('\], labels: \{service: " + name + r'\})', rf'127.0.0.1:{port}\1', text)
    (here / 'prometheus.yml').write_text(text)
    (here / 'alertmanager.yml').write_text(json.dumps(dict(route=dict(receiver='test', group_by=['alertname', 'service'], group_wait='0s', group_interval='1s'),
        receivers=[dict(name='test', webhook_configs=[dict(url=f'http://127.0.0.1:{receiver.server_port}/')])])))
    names = [f'cw-prometheus-{web}', f'cw-alertmanager-{web}']
    run = ['docker', 'run', '-d', '--rm', '--network', 'host', '-v', f'{here}:/w:ro', '--name']
    subprocess.run([*run, names[1], IMAGES['alertmanager'], '--config.file=/w/alertmanager.yml', f'--web.listen-address=127.0.0.1:{manager}',
                    '--cluster.listen-address=', '--storage.path=/tmp'], check=True, stdout=subprocess.DEVNULL)
    try:
        subprocess.run([*run, names[0], IMAGES['prometheus'], '--config.file=/w/prometheus.yml', f'--web.listen-address=127.0.0.1:{web}',
                        '--storage.tsdb.path=/tmp/p'], check=True, stdout=subprocess.DEVNULL)

        def until(alert, service, state, limit=45):
            began = time.time()
            while time.time() - began < limit:
                if (alert, service, state) in heard:
                    return round(time.time() - began, 1)
                time.sleep(.5)
            return None

        time.sleep(10)
        checks.note('healthy services raise no alert', not heard, heard)
        wire.set('cut')
        took = until('DatabaseDown', 'payments', 'firing')
        checks.note('database gone: the alert arrives at the receiver', took is not None, f'{took} s')
        wire.set('open')
        took = until('DatabaseDown', 'payments', 'resolved')
        checks.note('database back: the alert is closed', took is not None, f'{took} s')
        stack.procs['energy'].kill()
        stack.procs['energy'].wait()
        took = until('ServiceDown', 'energy', 'firing')
        checks.note('energy service killed: the alert arrives at the receiver', took is not None, f'{took} s')
        stack.restart('energy')
        took = until('ServiceDown', 'energy', 'resolved')
        checks.note('energy service started again: the alert is closed', took is not None, f'{took} s')

        def guess(crew):
            side = contract.Side('guess', stack.spring.locate)
            for n in range(20):
                side.send('POST', '/api/auth/login', None, dict(identifier=f'guess{crew}{n % 5}@example.org', password='Wrong-Password-1'))
        crew = [threading.Thread(target=guess, args=(n,)) for n in range(6)]
        [t.start() for t in crew]
        [t.join() for t in crew]
        took = until('LoginAttack', None, 'firing')
        checks.note('120 wrong logins: the alert arrives at the receiver', took is not None, f'{took} s')
    finally:
        subprocess.run(['docker', 'stop', '-t', '2', *names], stdout=subprocess.DEVNULL)
        receiver.shutdown()
        shutil.rmtree(here, ignore_errors=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--parts', default='outages,alarms', help='alarms needs docker')
    parser.add_argument('--out', default='/tmp/resilience.json')
    parser.add_argument('--logs')
    args = parser.parse_args()
    wire = Wire(int(re.search(r':(\d+)', contract.MONGO.split('//')[1])[1]))
    contract.MONGO = f'mongodb://127.0.0.1:{wire.port}'
    ports, checks = {name: free() for name in SERVICES}, Checks()

    class Watched(Lab):
        def java(self, name, *args, **more):
            super().java(name, *args, f'--cw.monitoring-port={ports[name]}', **more)
    with Watched(args.logs, profiles=['monitoring']) as stack:
        stack.spring.login('client')
        published = {n: (ask(stack.ports[n], '/actuator/prometheus'), ask(ports[n], '/actuator/prometheus'), ask(ports[n], '/actuator/env')) for n in SERVICES}
        checks.note('metrics are only on the monitoring port, and nothing else is there', all(s == (404, 200, 404) for s in published.values()), published)
        for part in args.parts.split(','):
            dict(outages=lambda: outages(stack, wire, checks), alarms=lambda: alarms(stack, wire, checks, ports))[part]()
    failed = [row for row in checks.rows if not row['passed']]
    json.dump(checks.rows, open(args.out, 'w'), indent=1)
    print(f'{len(checks.rows)} checks, {len(failed)} failed')
    raise SystemExit(1 if failed else 0)


if __name__ == '__main__':
    main()
