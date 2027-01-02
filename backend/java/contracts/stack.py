"""Start the FastAPI baseline and the packaged Java services on separate disposable databases."""
import base64
import http.client
import json
import os
import re
import secrets
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from uuid import uuid4

import pymongo

from gateway import PAYOUT_SECRET, Gateway
from fixtures import BACKEND, PASSWORD, ROOT_LOGIN, install

JAVA = Path(__file__).resolve().parents[1]
ROOT = JAVA.parents[1]
MONGO = os.environ.get('CW_CONTRACT_MONGO', 'mongodb://127.0.0.1:27017')
if not re.fullmatch(r'mongodb://(127[.]0[.]0[.]1|localhost):[0-9]{1,5}/?', MONGO):
    raise SystemExit('Contract checks only run against a local disposable MongoDB.')
# Seals the payout details of the invented people. Every run has its own.
SEAL_KEY = base64.urlsafe_b64encode(secrets.token_bytes(32)).decode()
SERVICES = ('identity', 'public', 'certification', 'energy', 'payments', 'insights')
OWNED = dict(users='identity', team_members='public', reviewer_applications='pay', reviewer_documents='pay',
             reviewer_welcome_attachments='pay', payouts='pay', reviewer_earnings='pay', audit_logs='pay', room_messages='cert',
             energy_messages='energy', energy_auditor_applications='identity', energy_signup_limits='identity')
OWNED.update({name + part: owner for name, owner in (('energy_files', 'energy'), ('uploads_fs', 'docs')) for part in ('.files', '.chunks')})
RENAMED = dict(team_members='public_staff')
ACTORS = dict(client='client1@example.com', other='client2@example.com', reviewer='reviewer1@example.com',
              reviewer2='reviewer2@example.com', auditor='auditor1@example.com', auditor2='auditor2@example.com', root=ROOT_LOGIN,
              manage='desk-manage', view='desk-view', none='desk-none', blocked='desk-blocked')


class Reply:
    def __init__(self, status, headers, raw):
        self.status, self.headers, self.raw = status, headers, raw
        self.type = (headers.get('content-type') or '').split(';')[0]
        self.data = None
        if self.type == 'application/json' and raw:
            self.data = json.loads(raw)

    def __repr__(self):
        return f'<{self.status} {self.type} {self.raw[:400]!r}>'


class Side:
    """One API origin per operation, with explicit cookies so that Secure cookies work on loopback."""

    def __init__(self, name, locate):
        self.name, self.locate, self.jars, self.links = name, locate, {}, {}

    def send(self, method, path, actor=None, body=None, files=None, headers=None, cookies=True, csrf=True, route=None):
        port = self.locate(method, route or path)
        head = {'Accept': '*/*', **(headers or {})}
        jar = self.jars.get(actor, {}) if cookies else {}
        if jar:
            head['Cookie'] = '; '.join(f'{k}={v}' for k, v in jar.items())
            if csrf and method not in ('GET', 'HEAD'):
                head.setdefault('X-CSRF-Token', jar.get('csrf_token', ''))
        payload = None
        if files is not None:
            payload, head['Content-Type'] = multipart(body or {}, files)
        elif isinstance(body, bytes):
            payload = body
            head.setdefault('Content-Type', 'application/json')
        elif body is not None:
            payload = json.dumps(body).encode()
            head.setdefault('Content-Type', 'application/json')
        for attempt in range(2):
            link = self.links.get(port) or http.client.HTTPConnection('127.0.0.1', port, timeout=60)
            self.links[port] = link
            try:
                link.request(method, path, payload, head)
                got = link.getresponse()
                raw = got.read()
                break
            except (http.client.RemoteDisconnected, BrokenPipeError, ConnectionResetError):
                link.close()
                self.links.pop(port, None)
                if attempt:
                    raise
        cookies_set = got.headers.get_all('Set-Cookie') or []
        reply = Reply(got.status, {k.lower(): v for k, v in got.headers.items()}, raw)
        reply.cookies = {}
        for item in cookies_set:
            name, value = item.split(';')[0].split('=', 1)
            reply.cookies[name] = (value.strip('"'), item.partition(';')[2].strip())
        if actor and cookies:
            for name, (value, _) in reply.cookies.items():
                if value:
                    self.jars.setdefault(actor, {})[name] = value
        return reply

    def login(self, actor, password=PASSWORD):
        self.jars[actor] = {}
        reply = self.send('POST', '/api/auth/login', actor, dict(identifier=ACTORS.get(actor, actor), password=password))
        if reply.status != 200:
            raise RuntimeError(f'{self.name} login {actor}: {reply}')
        return reply


def multipart(fields, files):
    mark = uuid4().hex
    out = b''
    for key, value in fields.items():
        out += f'--{mark}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
    for key, (name, raw, kind) in files.items():
        out += (f'--{mark}\r\nContent-Disposition: form-data; name="{key}"; filename="{name}"\r\n'
                f'Content-Type: {kind}\r\n\r\n').encode() + raw + b'\r\n'
    return out + f'--{mark}--\r\n'.encode(), 'multipart/form-data; boundary=' + mark


class Stack:
    def __init__(self, logs=None, origins=('https://example.test',) * 2, mail=None, provider=None):
        # The browser tests give each side its own web address and a mailbox on loopback. Without them mail stays off.
        self.origins, self.mail = origins, mail
        # A file that starts the AI worker with a stand-in for the provider. Without it external AI is off.
        self.provider = provider
        self.run = 'ct' + secrets.token_hex(5)
        self.client = pymongo.MongoClient(MONGO, serverSelectionTimeoutMS=5000, appname='contract-harness')
        self.old = self.client['cw_ci_contract_' + self.run]
        self.logs = Path(logs or tempfile.mkdtemp(prefix='cw-contract-'))
        self.logs.mkdir(parents=True, exist_ok=True)
        self.procs, self.ports = {}, {}
        self.gateway = Gateway()
        self.inventory = json.loads((ROOT / 'docs/phase01/inventory.json').read_text())
        self.owners = {**self.inventory['collections'], **OWNED}

    def base(self, owner):
        return self.client[f'cw_{owner}_preview_{self.run}']

    def target(self, collection):
        return self.base(self.owners[collection])[RENAMED.get(collection, collection)]

    def start(self, name, command, cwd, env):
        log = open(self.logs / (name + '.log'), 'wb')
        self.procs[name] = subprocess.Popen(command, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT)

    def wait(self, name, pattern):
        path = self.logs / (name + '.log')
        for _ in range(480):
            found = re.search(pattern, path.read_text(errors='replace'))
            if found:
                self.ports[name] = int(found[1])
                return
            if self.procs[name].poll() is not None:
                break
            time.sleep(.25)
        raise RuntimeError(name + ' did not start: ' + path.read_text(errors='replace')[-3000:])

    def __enter__(self):
        # No provider can be reached: credentials are absent and the proxy address is closed.
        keep = {k: v for k, v in os.environ.items() if k in ('PATH', 'HOME', 'LANG', 'JAVA_HOME', 'TMPDIR')}
        blocked = {k: 'http://127.0.0.1:9' for k in ('HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy')}
        try:
            secret = secrets.token_urlsafe(64)
            mail = dict(self.mail.settings('fastapi'), EMAIL_ENABLED='true', SSL_CERT_FILE=self.mail.certificate) if self.mail else dict(EMAIL_ENABLED='false')
            self.start('fastapi', [sys.executable, '-m', 'uvicorn', 'legacy_app:app', '--host', '127.0.0.1', '--port', '0'],
                       BACKEND, dict(keep, **blocked, NO_PROXY='127.0.0.1,localhost', MONGO_URL=MONGO, DB_NAME=self.old.name, JWT_SECRET=secret,
                                     COOKIE_SECURE='true', **mail, ENERGY_EMAIL_NOTIFICATIONS='true' if self.mail else 'false', PYTHONDONTWRITEBYTECODE='1',
                                     ADMIN_INITIAL_PASSWORD=PASSWORD, RAZORPAYX_WEBHOOK_SECRET=PAYOUT_SECRET, DATA_ENCRYPTION_KEY=SEAL_KEY,
                                     CW_CONTRACT_GATEWAY_PORT=str(self.gateway.port), PYTHONPATH=os.pathsep.join((str(BACKEND), str(Path(__file__).parent))), FRONTEND_URL=self.origins[0]))
            self.wait('fastapi', r'running on http://127[.]0[.]0[.]1:(\d+)')
            self.info = install(self.old)
            for name in self.old.list_collection_names():
                rows = list(self.old[name].find())
                if name == 'team_members':
                    # The legacy collection mixes public profiles with client invitations. The owners are separate in Java.
                    mine = [r for r in rows if 'owner' in r]
                    if mine:
                        self.base('identity')[name].insert_many(mine)
                    rows = [r for r in rows if 'owner' not in r]
                if rows:
                    self.target(name).insert_many(rows)
                # A migration copies the existing indexes, so the Java services must start and run with them.
                for index in self.old[name].list_indexes():
                    if index['name'] != '_id_':
                        options = {k: v for k, v in index.items() if k in ('unique', 'sparse', 'partialFilterExpression', 'expireAfterSeconds')}
                        self.target(name).create_index(list(index['key'].items()), name=index['name'], **options)
            key = base64.b64encode(secrets.token_bytes(32)).decode()
            db = {o: self.base(o).name for o in ('identity', 'public', 'cert', 'energy', 'pay', 'views')}
            self.java('identity', '', f'--cw.identity.uri={MONGO}', '--cw.identity.database=' + db['identity'],
                      '--cw.identity.secret=' + secret, '--cw.identity.address-failures=100000', '--cw.identity.root=' + self.info['root'],
                      jvm=self.mail.trust if self.mail else (), **(dict(self.mail.settings('java'), CW_OTP_PREVIEW_RECIPIENT=','.join(self.mail.people)) if self.mail else {}))
            self.wait('identity', r'Tomcat started on port (\d+)')
            who = str(self.ports['identity'])
            env = dict(CW_PAY_PREVIEW_KEY=key, FRONTEND_URL=self.origins[1])
            letters = {}
            if self.mail:
                # The same recipients on both sides. The desk is the address that receives enquiries of visitors.
                env.update(self.mail.settings('java'), EMAIL_ENABLED='true', CW_MAIL_PREVIEW_RECIPIENT=','.join([*self.mail.people, 'desk@example.org']))
                letters = dict(jvm=self.mail.trust)
            token = secrets.token_urlsafe(32)
            self.start('worker', [sys.executable, '-m', 'uvicorn', f'{self.provider.stem}:app' if self.provider else 'app.energy.ai_worker:app',
                                  '--host', '127.0.0.1', '--port', '0', '--no-access-log'],
                       BACKEND, dict(keep, **blocked, CW_AI_BRIDGE_TOKEN=token, CW_AI_ENABLE_GEMINI='true' if self.provider else 'false', MONGO_URL=MONGO, DB_NAME=db['energy'],
                                     AI_CONFIG_ENCRYPTION_SECRET=secrets.token_urlsafe(48), JWT_SECRET=secrets.token_urlsafe(48), PYTHONDONTWRITEBYTECODE='1',
                                     PYTHONPATH=os.pathsep.join(map(str, [BACKEND] + ([self.provider.parent] if self.provider else [])))))
            self.wait('worker', r'running on http://127[.]0[.]0[.]1:(\d+)')
            env.update(CW_AI_BRIDGE_TOKEN=token, CW_AI_BRIDGE_PORT=str(self.ports['worker']))
            self.java('public', 'rehearsal,content-preview', '--cw.catalog.uri=' + MONGO, '--cw.catalog.database=' + db['public'], '--cw.limits.public-writes=100000', '--cw.catalog.identity-port=' + who, **letters, **env)
            self.java('certification', 'project-preview', '--cw.projects.uri=' + MONGO, '--cw.projects.database=' + db['cert'], '--cw.projects.identity-port=' + who,
                      '--cw.reminders.first=PT24H', **letters, **env)
            self.java('energy', 'energy-preview', '--cw.energy.uri=' + MONGO, '--cw.energy.database=' + db['energy'], '--cw.energy.identity-port=' + who,
                      '--cw.energy.pay-database=' + db['pay'], '--cw.energy.identity-database=' + db['identity'], '--cw.energy.inbox=' + db['views'], **letters, **env)
            self.java('payments', 'payments-preview', '--cw.pay.uri=' + MONGO, '--cw.pay.database=' + db['pay'], '--cw.pay.identity-port=' + who,
                      '--cw.pay.fixture-port=' + str(self.gateway.port), '--cw.reminders.first=PT24H', **letters, CW_PAY_PREVIEW_X_SECRET=PAYOUT_SECRET, **env)
            self.java('insights', 'notification-preview', '--cw.views.uri=' + MONGO, '--cw.views.database=' + db['views'], '--cw.views.identity-port=' + who, **env)
            for name in SERVICES[1:]:
                self.wait(name, r'Tomcat started on port (\d+)')
        except BaseException:
            self.__exit__()
            raise
        table = []
        for key, target in self.inventory['spring'].items():
            verb, path = key.split(' ', 1)
            table.append((verb, re.compile(re.sub(r'\{[^}]+\}', '[^/]+', path) + '$'), path.count('{'), target.split('-service/')[0]))
        table.sort(key=lambda row: row[2])

        def locate(method, path):
            path = path.split('?')[0]
            for verb, pattern, _, service in table:
                if verb == method and pattern.match(path):
                    return self.ports[service]
            return self.ports['identity']
        from sweep import known_ids
        self.known = frozenset(known_ids(self))
        self.legacy = Side('fastapi', lambda *_: self.ports['fastapi'])
        self.spring = Side('java', locate)
        return self

    def java(self, name, profile, *args, jvm=(), **env):
        jar, = (JAVA / (name + '-service') / 'target').glob('*-SNAPSHOT.jar')
        keep = {k: v for k, v in os.environ.items() if k in ('PATH', 'HOME', 'LANG', 'JAVA_HOME', 'TMPDIR', 'JAVA_TOOL_OPTIONS')}
        self.start(name, ['java', '-Xmx256m', '-XX:TieredStopAtLevel=1', *jvm, '-jar', str(jar), '--server.address=127.0.0.1', '--server.port=0',
                          '--spring.profiles.active=' + profile, *args], JAVA, dict(keep, **env))

    def __exit__(self, *_):
        self.gateway.close()
        for proc in self.procs.values():
            if proc.poll() is None:
                proc.send_signal(signal.SIGTERM)
        for proc in self.procs.values():
            try:
                proc.wait(timeout=25)
            except subprocess.TimeoutExpired:
                proc.kill()
        for name in self.client.list_database_names():
            if name.endswith(self.run):
                self.client.drop_database(name)
        self.client.close()
