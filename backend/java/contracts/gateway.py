"""Synthetic payment provider on loopback. Both implementations use it, so no scenario can reach a real gateway."""
import base64
import hashlib
import hmac
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# FastAPI only accepts the live key prefix and Java only accepts the fixture prefix. Neither value is a real key.
KEYS = [dict(key_id=prefix + '_contract_0001', key_secret='contract-secret-0001', payment_webhook_secret='contract-hook-0001')
        for prefix in ('rzp_live_fixture', 'rzp_test_fixture')]
PAYOUT_SECRET = 'contract-payout-hook-0001'


def sign(secret, text):
    return hmac.new(secret.encode(), text if isinstance(text, bytes) else text.encode(), hashlib.sha256).hexdigest()


class Gateway:
    def __init__(self):
        self.payments, self.made, self.down = {}, {}, False
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def answer(self, status, body):
                raw = json.dumps(body).encode()
                self.send_response(status)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def side(self):
                """Each implementation is a separate customer of the provider, so both receive the same sequence of identifiers."""
                key = base64.b64decode(self.headers['Authorization'].split()[1]).decode()
                return next(n for n, row in enumerate(KEYS) if key == f"{row['key_id']}:{row['key_secret']}")

            def do_GET(self):
                name = self.path.split('?')[0].rsplit('/', 1)[-1]
                if outer.down:
                    return self.answer(503, {})
                if name == 'orders':
                    return self.answer(200, dict(items=[]))
                found = outer.payments.get((self.side(), name))
                self.answer(200 if found else 404, found or dict(error=dict(description='No such payment')))

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers.get('Content-Length') or 0)) or b'{}')
                if outer.down:
                    return self.answer(503, {})
                n = self.side()
                outer.made[n] = made = outer.made.get(n, 0) + 1
                kind = self.path.rsplit('/', 1)[-1]
                self.answer(200, dict(body, id=f'{kind[:-1]}_F{made:04d}'))
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()
