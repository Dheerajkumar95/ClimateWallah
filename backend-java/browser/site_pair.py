"""Two private web sites on loopback, one per backend, that serve the same production build of the React application."""
import base64
import datetime
import http.client
import ipaddress
import json
import mimetypes
import re
import socketserver
import ssl
import subprocess
import threading
from email import message_from_bytes, policy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HOST = 'cw.localhost'
# Java sends codes only to a fixed list of addresses, so the people who register in a journey are named here.
PEOPLE = [f'{who}@example.com' for who in ('client1', 'client2', 'new.client', 'late.client', 'invited', 'new.member', 'new.reviewer', 'new.auditor', 'reviewer1', 'reviewer2', 'auditor1', 'auditor2')]
# Headers that belong to one connection and must not be copied.
HOP = {'connection', 'keep-alive', 'transfer-encoding', 'content-length', 'date', 'server', 'upgrade', 'te', 'trailer'}


def certificate(folder):
    """A throwaway certificate for loopback names. The session cookies are Secure, so the sites need HTTPS."""
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.x509.oid import NameOID
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'ClimateWallah browser test')])
    now = datetime.datetime.now(datetime.timezone.utc)
    names = [x509.DNSName('localhost'), x509.DNSName(HOST), x509.IPAddress(ipaddress.ip_address('127.0.0.1'))]
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(hours=1)).not_valid_after(now + datetime.timedelta(days=2))
            .add_extension(x509.SubjectAlternativeName(names), False).add_extension(x509.BasicConstraints(True, None), True)
            .sign(key, hashes.SHA256()))
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    public, private = folder / 'site.crt', folder / 'site.key'
    public.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    private.touch(0o600)
    private.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(public, private)
    return public, context


AREAS = json.loads((Path(__file__).resolve().parents[2] / 'frontend/src/apps/areas.json').read_text())


def homes(build):
    """The folder with index.html of every application. The single build has one folder for all of them."""
    if not (Path(build) / '_apps').is_dir():
        return dict.fromkeys(AREAS, Path(build).resolve())
    found = {app: [page.parent for page in Path(build).resolve().glob(f'_apps/{app}/*/index.html')] for app in AREAS}
    if wrong := [app for app, folders in found.items() if len(folders) != 1]:
        raise SystemExit(f'{build} must hold exactly one release of {wrong}.')
    return {app: folders[0] for app, folders in found.items()}


class Site:
    """Serves the build and passes /api to the service that owns the operation. Nothing else is reachable."""

    def __init__(self, build, tls):
        self.build, self.homes = Path(build).resolve(), homes(build)
        self.locate = None
        self.down = False
        outer = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.1'

            def log_message(self, *_):
                pass

            def reply(self, status, headers, raw):
                self.send_response(status)
                for key, value in headers:
                    self.send_header(key, value)
                self.send_header('Content-Length', str(len(raw)))
                self.end_headers()
                if self.command != 'HEAD':
                    self.wfile.write(raw)

            def api(self):
                length = int(self.headers.get('Content-Length') or 0)
                body = self.rfile.read(length) if length else None
                head = {}
                for key, value in self.headers.items():
                    if key.lower() not in HOP:
                        head[key] = value
                if body is not None:
                    head['Content-Length'] = str(length)
                if outer.down:
                    return self.reply(503, [('Content-Type', 'application/json')], b'{"detail":"Service unavailable"}')
                link = http.client.HTTPConnection('127.0.0.1', outer.locate(self.command, self.path), timeout=90)
                try:
                    link.request(self.command, self.path, body, head)
                    got = link.getresponse()
                    self.reply(got.status, [(k, v) for k, v in got.getheaders() if k.lower() not in HOP], got.read())
                finally:
                    link.close()

            def page(self):
                # The same choice as in deploy/nginx-frontends.conf.
                path = self.path.split('?')[0]
                app = next((name for name, parts in AREAS.items() if path.split('/')[1].lower() in parts), 'site')
                file = ((outer.homes['site'] if path.startswith('/images/') else outer.build) / path.lstrip('/')).resolve()
                if not file.is_relative_to(outer.build) or not file.is_file():
                    file = outer.homes[app] / 'index.html'
                kind = mimetypes.guess_type(file.name)[0] or 'application/octet-stream'
                self.reply(200, [('Content-Type', kind)], file.read_bytes())

            def handle_any(self):
                try:
                    self.api() if self.path.startswith('/api/') else self.page()
                except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
                    self.close_connection = True

            do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = do_HEAD = handle_any

        class Server(ThreadingHTTPServer):
            daemon_threads = True
            request_queue_size = 128

            def handle_error(self, *_):
                pass  # The browser closes idle and cancelled connections at any time.
        self.server = Server(('127.0.0.1', 0), Handler)
        self.server.socket = tls.wrap_socket(self.server.socket, server_side=True, do_handshake_on_connect=False)
        self.origin = f'https://{HOST}:{self.server.server_address[1]}'
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


class Mailbox:
    """A mail server on loopback that keeps every message and forwards none. Each backend signs in with its own name."""
    PASSWORD = 'browser-mail-only'

    def __init__(self, folder, public, tls, people):
        self.people, self.letters, self.certificate = people, [], str(public)
        outer = self

        class Session(socketserver.StreamRequestHandler):
            def handle(self):
                say = lambda text: self.wfile.write(text.encode() + b'\r\n')
                user, to = None, []
                say('220 localhost ready')
                while line := self.rfile.readline():
                    verb = line.strip().decode(errors='replace')
                    upper = verb.upper()
                    if upper.startswith('EHLO'):
                        say('250-localhost')
                        say('250 AUTH PLAIN LOGIN')
                    elif upper.startswith('AUTH PLAIN'):
                        token = verb[10:].strip()
                        if not token:
                            say('334 ')
                            token = self.rfile.readline().strip().decode()
                        user, password = base64.b64decode(token).decode().split('\0')[-2:]
                        say('235 ok' if password == outer.PASSWORD else '535 no')
                    elif upper.startswith('AUTH LOGIN'):
                        first = verb[10:].strip()
                        if not first:
                            say('334 VXNlcm5hbWU6')
                            first = self.rfile.readline().strip().decode()
                        user = base64.b64decode(first).decode()
                        say('334 UGFzc3dvcmQ6')
                        password = base64.b64decode(self.rfile.readline().strip()).decode()
                        say('235 ok' if password == outer.PASSWORD else '535 no')
                    elif upper.startswith('RCPT TO:'):
                        to.append(verb[8:].split('>')[0].strip(' <').lower())
                        say('250 ok')
                    elif upper == 'DATA':
                        say('354 go')
                        rows = []
                        while (row := self.rfile.readline()) not in (b'.\r\n', b''):
                            rows.append(row[1:] if row.startswith(b'..') else row)
                        letter = message_from_bytes(b''.join(rows), policy=policy.default)
                        text = letter.get_body(('plain', 'html')).get_content()
                        outer.letters.append(dict(sender=user, to=to, subject=str(letter['Subject']), text=text,
                                                  files=[(part.get_filename(), part.get_content_type(), len(part.get_payload(decode=True))) for part in letter.iter_attachments()]))
                        to = []
                        say('250 kept')
                    elif upper == 'QUIT':
                        say('221 bye')
                        return
                    else:
                        say('250 ok')

        class Server(socketserver.ThreadingTCPServer):
            daemon_threads = True

            def handle_error(self, *_):
                pass
        self.server = Server(('127.0.0.1', 0), Session)
        self.server.socket = tls.wrap_socket(self.server.socket, server_side=True, do_handshake_on_connect=False)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        store = Path(folder) / 'trust.p12'
        store.unlink(missing_ok=True)
        subprocess.run(['keytool', '-importcert', '-noprompt', '-alias', 'site', '-file', str(public), '-keystore', str(store), '-storetype', 'PKCS12',
                        '-storepass', 'loopback'], check=True, capture_output=True)
        self.trust = (f'-Djavax.net.ssl.trustStore={store}', '-Djavax.net.ssl.trustStoreType=PKCS12', '-Djavax.net.ssl.trustStorePassword=loopback')

    def settings(self, side):
        return dict(SMTP_HOST='localhost', SMTP_PORT=str(self.server.server_address[1]), SMTP_USERNAME=side + '@example.org', SMTP_PASSWORD=self.PASSWORD,
                    SMTP_USE_SSL='true', SMTP_USE_TLS='false', SMTP_FROM_EMAIL='desk@example.org')

    def code(self, side, address):
        """The newest code that one backend sent to one address."""
        for row in reversed(self.letters):
            found = re.search(r'\b\d{6}\b', row['text'])
            if row['sender'] == side + '@example.org' and address in row['to'] and found:
                return found[0]
        raise LookupError(f'no code for {address} from {side}')

    def close(self):
        self.server.shutdown()
        self.server.server_close()

