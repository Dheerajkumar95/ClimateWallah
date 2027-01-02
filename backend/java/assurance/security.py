"""Attack the running services with synthetic accounts and hostile input. Every check names the expected refusal. See README.md."""
import argparse
import base64
import hashlib
import hmac
import http.client
import http.server
import io
import json
import re
import struct
import threading
import time
import zipfile
import zlib

from lab import Lab, contract, memory
from fixtures import PASSWORD
from resilience import Checks
from scenarios import pdf
from stack import ACTORS, SERVICES

NOWHERE = '00000000-0000-4000-8000-000000000000'
# Answers without a session, by design: the website, its tools, the sign-in forms and the signed events of the payment provider.
OPEN = re.compile(r'/api/(public/|tools/ghg/(factors|calculate)|auth/|health|robots[.]txt|sitemap[.]xml|payments/methods|uploads/images/|certificates?/verify|energy/verify)|/api/?$')


def token(claims, key, head=None):
    pack = lambda data: base64.urlsafe_b64encode(data).rstrip(b'=').decode()
    text = pack(json.dumps(head or dict(alg='HS256', typ='JWT')).encode()) + '.' + pack(json.dumps(claims).encode())
    return text + '.' + (pack(hmac.new(key, text.encode(), hashlib.sha256).digest()) if key else '')


def claims(raw):
    part = raw.split('.')[1]
    return json.loads(base64.urlsafe_b64decode(part + '=' * (-len(part) % 4)))


def raw_request(port, method, path, pieces, headers):
    """Send a body in pieces without a declared length. The server may answer before the end."""
    link = http.client.HTTPConnection('127.0.0.1', port, timeout=30)
    try:
        link.putrequest(method, path)
        for name, value in {**headers, 'Transfer-Encoding': 'chunked'}.items():
            link.putheader(name, value)
        link.endheaders()
        try:
            for piece in pieces:
                link.send(b'%x\r\n%s\r\n' % (len(piece), piece))
            link.send(b'0\r\n\r\n')
        except OSError:
            pass
        return link.getresponse().status
    except OSError as failure:
        return type(failure).__name__
    finally:
        link.close()


def sessions(stack, side, checks):
    routes = [key.split(' ', 1) for key in stack.inventory['spring'] if '/api/' in key]
    jar = dict(side.jars['client'])
    good = claims(jar['access_token'])
    forged = {'none': token(good, None, dict(alg='none', typ='JWT')), 'other key': token(good, b'x' * 64),
              'other role': jar['access_token'].split('.')[0] + '.' + token({**good, 'role': 'admin'}, None).split('.')[1] + '.' + jar['access_token'].split('.')[2]}
    leaks, broken = [], []
    for method, path in routes:
        if OPEN.match(path) or path.startswith('/api/webhooks/'):
            continue
        url = re.sub(r'\{[^}]+\}', NOWHERE, path)
        for label, value in dict(forged, anonymous=None).items() if method == 'GET' else [('anonymous', None)]:
            head = {'Cookie': f'access_token={value}'} if value else {}
            got = side.send(method, url, None, None if method == 'GET' else {}, headers=head, route=path)
            if got.status < 400:
                leaks.append(f'{label} {method} {path} {got.status}')
            if got.status >= 500:
                broken.append(f'{label} {method} {path} {got.status}')
    checks.note(f'{len(routes)} routes: no answer without a valid session', not leaks, leaks[:8])
    checks.note('no route fails with a server error for a stranger', not broken, broken[:8])
    seen = {name: side.send('GET', '/api/auth/me', None, headers={'Cookie': f'access_token={value}'}).status for name, value in
            {**forged, **{f'{name} as access token': value for name, value in jar.items() if name != 'access_token'}, 'garbage': 'a.b.c', 'long': 'a' * 6000}.items()}
    checks.note('forged and foreign tokens are refused', set(seen.values()) <= {400, 401, 431}, seen)

    internal = []
    for key in stack.inventory['spring']:
        method, path = key.split(' ', 1)
        if path.startswith('/internal/') and path.endswith('/authorize'):
            got = side.send(method, path + '?write=false', None, {}, headers={'Authorization': 'Bearer ' + forged['other key'], 'X-CW-Method': 'GET', 'X-CW-Route': '/api/auth/me'}, route=path)
            internal.append((path, got.status))
    checks.note('internal session checks refuse a forged token', internal and all(s in (400, 401, 403) for _, s in internal), internal)

    write = lambda **more: side.send('POST', '/api/workspace/notifications/read-all', 'client', {}, **more).status
    seen = dict(missing=write(csrf=False), wrong=write(headers={'X-CSRF-Token': 'x' * 43}), foreign=write(headers={'Sec-Fetch-Site': 'cross-site'}), right=write())
    checks.note('a change needs the CSRF token of the session', (seen['missing'], seen['wrong'], seen['foreign'], seen['right']) == (403, 403, 403, 200), seen)

    got = side.login('other')
    flags = {name: attributes for name, (_, attributes) in got.cookies.items()}
    good = all('Secure' in a and 'SameSite' in a and ('HttpOnly' in a or n == 'csrf_token') for n, a in flags.items())
    checks.note('session cookies are Secure, SameSite and hidden from scripts', flags and good, flags)
    old = dict(side.jars['other'])
    side.send('POST', '/api/auth/logout', 'other', {})
    side.jars['other'] = old
    checks.note('a session is dead after the logout', side.send('GET', '/api/auth/me', 'other').status == 401)
    got = side.send('GET', '/api/auth/me', 'client', headers={'Origin': 'https://evil.example'})
    checks.note('a foreign origin gets no permission to read', got.headers.get('access-control-allow-origin') in (None, 'https://example.test'), got.headers.get('access-control-allow-origin'))


def injection(stack, side, checks):
    seen = {}
    for name, value in dict(object={'$ne': None}, regex={'$regex': '.*'}, array=['admin'], where={'$where': 'sleep(5000)'}).items():
        seen[name] = side.send('POST', '/api/auth/login', None, dict(identifier=value, password=value)).status
        seen[name + ' reset'] = side.send('POST', '/api/auth/forgot-password', None, dict(identifier=value, email=value)).status
    checks.note('query operators in the login are refused', all(400 <= s < 500 for s in seen.values()), seen)
    count = len(side.send('GET', '/api/public/projects').data['items'])
    seen = {q: (got := side.send('GET', '/api/public/projects?' + q)).status for q in
            ('category[$ne]=x', 'category=%7B%22%24ne%22%3A1%7D', 'search=.*', 'search=%28a%2B%29%2B%24', 'search=' + 'a' * 5000, 'search=%00')}
    found = {q: len(side.send('GET', '/api/public/projects?' + q).data['items']) for q in ('category=%7B%22%24ne%22%3A1%7D', 'search=.*')}
    checks.note('query operators and patterns in a search are plain text', all(s < 500 for s in seen.values()) and not any(found.values()) and count, (seen, found))
    seen = {}
    for path in ('/api/uploads/images/', '/api/uploads/documents/', '/api/uploads/certificates/', f'/api/uploads/evidence/{NOWHERE}/'):
        for attack in ('..%2f..%2f..%2fetc%2fpasswd', '%2e%2e%2f%2e%2e%2fetc%2fpasswd', '..%5c..%5cwindows%5cwin.ini', '%00.png', '....//....//etc/passwd', '..;/..;/admin'):
            for actor in (None, 'root'):
                got = side.send('GET', path + attack, actor, route=path + 'x')
                seen[path + attack] = got.status
                if b'root:' in got.raw:
                    seen[path + attack] = 'LEAK'
    checks.note('no path leaves the file store', all(isinstance(s, int) and 400 <= s < 500 for s in seen.values()), sorted(set(map(str, seen.values()))))


def bodies(stack, side, checks):
    before = {n: memory(stack.procs[n].pid) for n in SERVICES}
    text = {'Content-Type': 'application/json'}
    login = lambda size: b'{"identifier":"' + b'a' * size + b'","password":"x"}'
    seen = {}
    for size in (300 * 1024, 20 * 1024 * 1024):
        side.links = {}
        try:
            seen[f'open form, {size} bytes'] = side.send('POST', '/api/auth/login', None, login(size)).status
        except OSError as failure:  # The server answers and closes the connection. A large body can still be on its way.
            seen[f'open form, {size} bytes'] = type(failure).__name__
    side.links = {}
    for name, path in dict(identity='/api/auth/login', public='/api/public/assessment').items():
        for _ in range(5):
            seen[name + ' without a length'] = raw_request(stack.ports[name], 'POST', path, [login(0)[:15]] + [b'a' * 65536] * 400, text)
    jar = side.jars['client']
    head = {'Cookie': '; '.join(f'{k}={v}' for k, v in jar.items()), 'X-CSRF-Token': jar['csrf_token'], **text}
    for name, path in dict(certification='/api/client/projects', energy='/api/energy/buildings', payments='/api/payments/verify').items():
        seen[name + ' signed in'] = raw_request(stack.ports[name], 'POST', path, [b'{"name":"'] + [b'a' * 65536] * 200, head)
    closed = (413, 'ConnectionResetError', 'BrokenPipeError')
    checks.note('large bodies are refused', all(s in closed for s in seen.values()) and 413 in seen.values(), seen)
    grown = {n: memory(stack.procs[n].pid) - before[n] for n in SERVICES}
    checks.note('refused bodies do not fill the memory', max(grown.values()) < 150, grown)
    deep = b'{"name":"Aa","email":"a@b.co","answers":' + b'[' * 50000 + b']' * 50000 + b'}'
    wide = dict(name='Aa', email='a@b.co', company='x' * 5000, answers={})
    seen = dict(deep=side.send('POST', '/api/public/assessment', None, deep).status, wide=side.send('POST', '/api/public/assessment', None, wide).status,
                number=side.send('POST', '/api/public/assessment', None, b'{"name":"Aa","email":"a@b.co","answers":{"q":1e999999999}}').status,
                broken=side.send('POST', '/api/public/assessment', None, b'{"name":').status)
    checks.note('deep, wide and broken input is refused or harmless', all(s < 500 for s in seen.values()) and seen['deep'] >= 400 and seen['wide'] == 422, seen)


def limits(stack, side, checks):
    form = dict(name='Aa', email='a@b.co', answers={})
    # The proxy adds the real address on the right. Everything on the left comes from the visitor and can be invented.
    ask = lambda address, n: side.send('POST', '/api/public/assessment', None, form, headers={'X-Forwarded-For': f'10.9.{n // 250}.{n % 250}, {address}'}).status
    first = [ask('203.0.113.7', n) for n in range(35)]
    checks.note('the website tools stop after 30 answers in a minute, also with invented addresses', first.count(200) == 30 and set(first[30:]) == {429}, first[28:])
    checks.note('another visitor is not affected', ask('203.0.113.8', 1) == 200)
    guess = lambda who, address: side.send('POST', '/api/auth/login', None, dict(identifier=who, password='Wrong-Password-1'), headers={'X-Forwarded-For': address}).status
    seen = [guess(ACTORS['other'], '203.0.113.9') for _ in range(7)]
    checks.note('one account: refused after 5 wrong passwords', seen[:5] == [401] * 5 and set(seen[5:]) == {429}, seen)
    out = []
    many = [threading.Thread(target=spread, args=(stack, n, out)) for n in range(4)]
    [t.start() for t in many]
    [t.join() for t in many]
    checks.note('many accounts from one address: refused after about 60 wrong passwords', out.count(401) <= 64 and out.count(429) >= 4, {s: out.count(s) for s in set(out)})
    checks.note('a person at another address can still sign in', side.send('POST', '/api/auth/login', None, dict(identifier=ACTORS['client'], password=PASSWORD),
                                                                               headers={'X-Forwarded-For': '203.0.113.11'}).status == 200)


def spread(stack, n, out):
    side = contract.Side('guess', stack.spring.locate)
    for k in range(17):
        out.append(side.send('POST', '/api/auth/login', None, dict(identifier=f'person{n}-{k}@example.org', password='Wrong-Password-1'),
                             headers={'X-Forwarded-For': '203.0.113.10'}).status)


def bomb(width, height):
    """A PNG of a few kilobytes that needs gigabytes when it is opened."""
    part = lambda kind, data: struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
    pack = zlib.compressobj(9)
    rows = b''.join(pack.compress(bytes(1 + width // 8)) for _ in range(min(height, 4000))) + pack.flush()
    return b'\x89PNG\r\n\x1a\n' + part(b'IHDR', struct.pack('>IIBBBBB', width, height, 1, 0, 0, 0, 0)) + part(b'IDAT', rows) + part(b'IEND', b'')


def workbook(entity=None, size=0):
    out = io.BytesIO()
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as book:
        head = f'<!DOCTYPE x [<!ENTITY e SYSTEM "{entity}">]>' if entity else ''
        value = '&e;' if entity else ''
        book.writestr('[Content_Types].xml', f'<?xml version="1.0"?>{head}<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" '
                      'ContentType="application/xml"/><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Override PartName="/xl/workbook.xml" '
                      f'ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/></Types>')
        book.writestr('_rels/.rels', f'<?xml version="1.0"?>{head}<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r1" '
                      'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
        book.writestr('xl/workbook.xml', f'<?xml version="1.0"?>{head}<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets>{value}</sheets></workbook>')
        if size:
            with book.open('xl/sharedStrings.xml', 'w', force_zip64=True) as big:
                for _ in range(size):
                    big.write(b' ' * (1 << 20))
    return out.getvalue()


def files(stack, side, checks):
    ident, hits = stack.info['ident'], []

    class Trap(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            hits.append(self.path)
            self.send_response(200)
            self.end_headers()

        def log_message(self, *_):
            pass
    trap = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Trap)
    threading.Thread(target=trap.serve_forever, daemon=True).start()
    before = {n: memory(stack.procs[n].pid) for n in SERVICES}
    project, audit = ident('project', 1, 1, 2026), ident('audit', 1, 1, 2025)
    room, book = f'/api/collaboration/{project}/messages', f'/api/energy/audits/{audit}/workbook'
    page = b'<html><script>alert(1)</script></html>'
    send = lambda path, name, raw, kind, actor='client', **more: side.send('POST', path, actor, more, files={'file': (name, raw, kind)}).status
    avatar, sheet = '/api/workspace/profile/avatar', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    seen = {'page as picture': send(avatar, 'me.png', page, 'image/png'), 'vector picture': send(avatar, 'me.svg', b'<svg onload="alert(1)"/>', 'image/svg+xml'),
            'huge picture': send(avatar, 'me.png', bomb(60000, 60000), 'image/png'),
            'page as document': send(room, 'plan.pdf', page, 'application/pdf', body='x'), 'program': send(room, 'plan.exe', b'MZ', 'application/pdf', body='x'),
            'path in the name': send(room, '../../../../tmp/cw-evil.pdf', b'MZ', 'application/pdf', body='x'),
            'workbook with an outside entity': send(book, 'a.xlsx', workbook(f'http://127.0.0.1:{trap.server_port}/hit'), sheet),
            'workbook with a local file': send(book, 'a.xlsx', workbook('file:///etc/passwd'), sheet), 'workbook of 1 GB': send(book, 'a.xlsx', workbook(size=1024), sheet)}
    checks.note('hostile files are refused', all(400 <= s < 500 for s in seen.values()), seen)
    # Pictures of the website come from administrators and are kept as they are. The service must not open such a file.
    checks.note('a huge website picture does no harm', send('/api/admin/uploads', 'a.png', bomb(60000, 60000), 'image/png', 'root') < 500)
    checks.note('no file makes a service call another address', not hits, hits)
    grown = {n: memory(stack.procs[n].pid) - before[n] for n in SERVICES}
    checks.note('hostile files do not fill the memory, and every service still runs', max(grown.values()) < 200 and all(p.poll() is None for p in stack.procs.values()), grown)
    got = side.send('POST', room, 'client', dict(body='With a file'), files={'file': ('a"b\r\nX-Evil: 1.pdf', pdf('Plan'), 'application/pdf')})
    if got.status == 200:
        got = side.send('GET', f"{room}/{got.data['id']}/file", 'client')
        checks.note('a file is sent as a file, with a fixed type and a clean name', 'x-evil' not in got.headers and got.headers.get('x-content-type-options') == 'nosniff', got.headers)
    trap.shutdown()


def events(stack, side, checks):
    seen = {}
    for path in ('/api/webhooks/razorpay', '/api/webhooks/razorpayx'):
        if 'POST ' + path not in stack.inventory['spring']:
            continue
        for name, head in {'unsigned': {}, 'wrong': {'X-Razorpay-Signature': '0' * 64}}.items():
            seen[f'{path} {name}'] = side.send('POST', path, None, b'{"event":"payment.captured"}', headers={**head, 'X-Razorpay-Event-Id': 'evt_x'}).status
    checks.note('payment events without a valid signature are refused', seen and all(s in (400, 401, 403, 503) for s in seen.values()), seen)


def logs(stack, checks, started):
    """Nothing that opens an account or names a person may stand in a log."""
    secret = {PASSWORD: 'password', 'Wrong-Password-1': 'wrong password', contract.PAYOUT_SECRET: 'webhook secret', contract.SEAL_KEY: 'data key'}
    for jar in stack.spring.jars.values():
        secret.update({value: name for name, value in jar.items() if len(value) > 20})
    found = {}
    for name in SERVICES:
        text = (stack.logs / f'{name}.log').read_text(errors='replace')
        rows = [label for value, label in secret.items() if value in text]
        rows += ['mail address'] if re.search(r'[\w.]+@(example|gmail)[.]\w+', text) else []
        rows += ['stack trace'] if re.search(r'(?m)^\s+at [\w.$]+\(', text) else []
        if rows:
            found[name] = sorted(set(rows))
    checks.note('logs hold no password, token, key or mail address', not found, found)


PARTS = dict(sessions=sessions, injection=injection, bodies=bodies, files=files, events=events, limits=limits)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--parts', default=','.join(PARTS))
    parser.add_argument('--side', choices=('java', 'fastapi'), default='java')
    parser.add_argument('--out', default='/tmp/security.json')
    parser.add_argument('--logs')
    args, checks = parser.parse_args(), Checks()
    # The contract tests switch both limits off, because they send everything from one address.
    with Lab(args.logs, settings=['--cw.limits.public-writes=30', '--cw.identity.address-failures=60']) as stack:
        side = stack.spring if args.side == 'java' else stack.legacy
        for actor in ('client', 'reviewer', 'auditor', 'root'):
            side.login(actor)
        started = time.time()
        for part in args.parts.split(','):
            PARTS[part](stack, side, checks)
        if args.side == 'java':
            logs(stack, checks, started)
    failed = [row for row in checks.rows if not row['passed']]
    json.dump(checks.rows, open(args.out, 'w'), indent=1)
    print(f'{len(checks.rows)} checks, {len(failed)} failed')
    raise SystemExit(1 if failed else 0)


if __name__ == '__main__':
    main()
