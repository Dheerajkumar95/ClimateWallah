"""Drive the same browser journey against both backends in step, and compare what a person and an operator can see."""
import base64
import faulthandler
import html
import io
import os
import re
import sys
import threading
import time
import traceback
from collections import Counter

from PIL import Image, ImageChops
from playwright.sync_api import sync_playwright

import reviewed
from compare import mask
from fixtures import PASSWORD
from flow import Flow, changes, written
from stack import ACTORS

SIDES = ('fastapi', 'java')
LONGEST = 900  # Seconds for one journey. The longest one takes about five minutes on the test machines.
WIDE, PHONE = dict(width=1366, height=900), dict(width=390, height=844)
CLOCK = re.compile(r'\b(\d{1,2}):(\d\d)(:\d\d)?( ?[AaPp][Mm])?\b')
SERIAL = [(re.compile(r'\b(CLI|REV|AUD|CW|ADM)-[0-9A-F-]{6,}\b'), r'\1-<id>'), (re.compile(r'https://cw[.]localhost:\d+'), '<site>'),
          (re.compile(r'\b(order|pay|rfnd)_\w+'), r'\1_<id>'), (re.compile(r'Resend in \d+s'), 'Resend in <n>s'),
          (re.compile(r'rzp_(li|te)(?=•)'), 'rzp_<mode>')]
# Runs in the page before the application. Short-lived messages are recorded when they appear, not when a picture is taken.
WATCH = """
// The home page changes its first slide every six seconds. The slides are part of the page, so the first one is enough.
const timer = window.setInterval.bind(window);
window.setInterval = (work, time, ...rest) => time === 6000 ? 0 : timer(work, time, ...rest);
new MutationObserver(rows => { for (const row of rows) for (const node of row.addedNodes) {
  if (node.nodeType !== 1) continue;
  for (const item of [node, ...node.querySelectorAll('[data-sonner-toast]')])
    if (item.matches('[data-sonner-toast]')) window.cwToast(item.dataset.type + ' · ' + item.innerText.trim());
} }).observe(document, {childList: true, subtree: true});
"""
# The provider's own script is never loaded. This stand-in keeps its interface and asks the test what the customer does.
CHECKOUT = """
window.Razorpay = function (options) { const on = {}; this.on = (name, fn) => { on[name] = fn; };
  this.open = async () => { const done = await window.cwPay(options.order_id, options.amount);
    if (done.closed) options.modal.ondismiss(); else if (done.failed) on['payment.failed']({error: {description: done.failed}}); else options.handler(done); }; };
"""
# Java receipt numbers are longer than the FastAPI ones, a reviewed difference. Pictures show both with eight characters.
STEADY = """() => {
  const walk = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT), found = [];
  while (walk.nextNode()) if (/CW-\\d{6}-[0-9A-F]{8,}/.test(walk.currentNode.nodeValue)) found.push([walk.currentNode, walk.currentNode.nodeValue]);
  found.forEach(([node, text]) => { node.nodeValue = text.replace(/(CW-\\d{6}-)[0-9A-F]{8,}/g, '$1RECEIPTS'); });
  // How far a click scrolls a dialog depends on timing. A scrolled part is shown at its nearer end.
  const moved = [...document.querySelectorAll('body *')].filter(n => n.scrollTop > 0).map(n => [n, n.scrollTop]);
  moved.forEach(([n, top]) => n.scrollTo({top: top * 2 > n.scrollHeight - n.clientHeight ? n.scrollHeight : 0, behavior: 'instant'}));
  window.cwBack = () => { found.forEach(([node, text]) => { node.nodeValue = text; }); moved.forEach(([n, top]) => { n.scrollTop = top; }); };
}"""
READ = """() => {
  // Short messages have their own record. How long one stays visible depends on the clock.
  const notices = [...document.querySelectorAll('[data-sonner-toaster]')];
  notices.forEach(n => { n.style.display = 'none'; });
  const seen = n => n.getClientRects().length > 0 && getComputedStyle(n).visibility !== 'hidden';
  const forms = [...document.querySelectorAll('input,select,textarea,button')].filter(seen).filter(n => !n.closest('[data-sonner-toaster]')).map(n => {
    const name = n.getAttribute('aria-label') || n.dataset.testid || n.name || n.placeholder || (n.labels?.[0]?.innerText || n.innerText || '').trim().split('\\n')[0];
    const value = n.type === 'checkbox' || n.type === 'radio' ? String(n.checked) : n.type === 'password' ? '' : n.tagName === 'BUTTON' ? (n.getAttribute('aria-pressed') || '') : n.value;
    return [n.tagName.toLowerCase(), name, value, n.disabled ? 'off' : 'on'].join(' | '); });
  const wide = document.documentElement.scrollWidth > innerWidth + 2;
  const text = document.body.innerText;
  notices.forEach(n => { n.style.display = ''; });
  return {text, forms, wide, title: document.title, path: location.pathname + location.search};
}"""


class Halt(Exception):
    pass


class Report:
    def __init__(self):
        self.steps, self.lock, self.last = [], threading.Lock(), time.time()

    def add(self, journey, step, actor, found, notes=(), writes=(), ops=()):
        open_, known = [], []
        for kind, detail in found:
            why = reviewed.reason(f'{journey}: {step}', kind, detail, ops)
            (known if why else open_).append([kind, detail] + ([why] if why else []))
        with self.lock:
            took, self.last = round(time.time() - self.last, 1), time.time()
            if took > 40:
                print(f'  slow: {journey}: {step} [{actor}] {took:.0f}s', flush=True)
            self.steps.append(dict(seconds=took, journey=journey, step=step, actor=actor, differences=open_, reviewed=known, both=sorted(set(notes)), writes=sorted(writes)))
        if open_:
            print(f'  ! {journey}: {step} [{actor}]', *(f'\n      {k}: {d[:260]}' for k, d in open_[:6]), flush=True)


class Pair:
    """Two threads run one journey. They meet at every step, so stored times are close and differences belong to one step."""

    def __init__(self, stack, report, name, sites, mail, shots=None, storage=True):
        self.stack, self.report, self.name, self.sites, self.mail, self.shots = stack, report, name, sites, mail, shots
        self.flow = Flow(stack, None, name)
        self.storage, self.slots, self.job, self.failed = storage, [None, None], None, []
        self.gate = threading.Barrier(2, action=self.meet, timeout=120)
        self.trouble, self.codes, self.paid, self.read = None, set(), {}, len(mail.letters)

    def meet(self):
        try:
            self.answer = self.job()
        except Exception as failure:  # A broken barrier would hide the reason.
            self.trouble = failure
            raise

    def run(self, journey, *args):
        started = time.time()
        self.flow.shot = self.flow.snapshot() if self.storage else None

        def side(n):
            try:
                with sync_playwright() as tool:
                    browser = tool.chromium.launch(**LAUNCH)
                    world = World(self, n, browser)
                    try:
                        journey(world, *args)
                    except Exception as failure:
                        self.failed.append((SIDES[n], failure, traceback.format_exc()))
                        self.gate.abort()
                        world.evidence('stopped')
                    finally:
                        browser.close()
            except Exception as failure:
                self.failed.append((SIDES[n], failure, traceback.format_exc()))
                self.gate.abort()
        threads = [threading.Thread(target=side, args=(n,)) for n in (0, 1)]
        [t.start() for t in threads]
        [t.join(max(1, started + LONGEST - time.time())) for t in threads]
        if any(t.is_alive() for t in threads):
            # A call into the browser has no time limit of its own. Say where it waits instead of using up the time of the whole job.
            step = self.report.steps[-1]['step'] if self.report.steps else 'start'
            print(f'{self.name}: no end after {LONGEST} seconds, last finished step: {step}', flush=True)
            faulthandler.dump_traceback(sys.stderr, all_threads=True)
            sys.stderr.flush()
            os._exit(3)
        if not self.failed:
            self.report.add(self.name, 'letters after the last step', 'mail', self.letters()[0])
        real = [row for row in self.failed if not isinstance(row[1], threading.BrokenBarrierError)] or self.failed
        if self.trouble:
            real.append(('meeting', self.trouble, repr(self.trouble)))
        for where, failure, trace in real:
            at = [row.strip() for row in trace.splitlines() if re.search(r'browser/(people|projects|energy|finance|tour)[.]py', row)][-1:]
            self.report.add(self.name, 'stopped', where, [('stopped', ' '.join([*at, str(failure)])[:600])])
        print(f'{self.name}: {time.time() - started:.0f}s', flush=True)
        return not real

    def letters(self):
        """Differences between the letters that both backends sent since the last step. Codes are random and have their own steps."""
        limit = time.time() + 8
        while True:
            rows, sent = self.mail.letters[self.read:], ([], [])
            for row in rows:
                words = re.sub(r' (?=[.,])', '', re.sub(r'\s+', ' ', html.unescape(re.sub(r'<[^>]+>', ' ', row['text']))).strip())
                if not re.search(r'\b\d{6}\b', words.split('Expires')[0]) or 'code' not in words.lower():
                    n = SIDES.index(row['sender'].split('@')[0])
                    sent[n].append(' · '.join(map(str, [', '.join(row['to']), row['subject'], self.clean(CLOCK.sub('<clock>', words)), row['files'] or 'no file'])))
            if sorted(sent[0]) == sorted(sent[1]) or time.time() > limit:
                break
            time.sleep(.1)
        self.read += len(rows)
        x, y = map(Counter, sent)
        found = [('letters', f'only FastAPI || {row}') for row in (x - y).elements()] + [('letters', f'only Java || {row}') for row in (y - x).elements()]
        return found, [f'letter to {row.split(" · ")[0]}: {row.split(" · ")[1]}' for row in (x & y)]

    def compare(self, step, actor):
        a, b = self.slots
        known = self.stack.known
        clean = lambda text: self.clean(text)
        found, notes = [], []
        if a['title'][:3].isdigit() and a['title'] != b['title'] or not a['text'].strip():
            found.append(('answer', f"{a['title']} || {b['title']}"))
        for kind in ('text', 'forms'):
            found += [(kind, row) for row in lines(clean(a[kind]), clean(b[kind]))]
        for key in ('path', 'title', 'wide'):
            if clean(str(a[key])) != clean(str(b[key])):
                found.append((key, f'{clean(str(a[key]))} || {clean(str(b[key]))}'))
        if a['wide'] and b['wide']:
            notes.append('page is wider than the window')
        for kind in ('toasts', 'console', 'reads', 'changes', 'left out'):
            x, y = ([clean(row) for row in side.get(kind, [])] for side in (a, b))
            if kind in ('console', 'reads', 'left out'):
                x, y = sorted(set(x)), sorted(set(y))
            if x != y:
                left, right = Counter(x) - Counter(y), Counter(y) - Counter(x)
                found += [(kind, f'only FastAPI || {row}') for row in left] + [(kind, f'only Java || {row}') for row in right]
                if not left and not right:
                    found.append((kind, f'order || {x} || {y}'))
            if kind == 'console':
                notes += [f'console: {row}' for row in set(x) & set(y)]
            if kind in ('reads', 'changes'):
                notes += [f'refused: {row}' for row in set(x) & set(y) if int(row.rsplit(' ', 1)[1]) >= 400]
        if a['picture'] and b['picture']:
            share, box = pictures(a['picture'], b['picture'])
            if share > .004:
                found.append(('picture', f'{share:.2%} of the pixels differ in {box}'))
            if self.shots:
                name = re.sub(r'\W+', '-', f'{self.name}-{step}').strip('-').lower()
                for n in (0, 1):
                    (self.shots / f'{name}.{SIDES[n]}.png').write_bytes(self.slots[n]['picture'])
        gap, same = self.letters()
        found += gap
        notes += same
        writes = {}
        if self.storage:
            after = self.flow.snapshot()
            writes = changes(self.flow.shot[0], after[0])
            for row in written(self.flow.shot, after, known):
                key = tuple(re.sub(r'\d{4}-\d\d-\d\dT[^\']+', '<time>', str(part)) for part in row)
                if key not in self.flow.seen:
                    self.flow.seen.add(key)
                    found.append(('storage', ' | '.join(map(str, row))))
            self.flow.shot = after
        ops = {self.flow.op(*row.split(' ')[:2]) for side in (a, b) for row in side.get('changes', [])}
        self.report.add(self.name, step, actor, found, notes, writes, ops)

    def clean(self, text):
        if isinstance(text, list):
            return [self.clean(row) for row in text]
        for code in self.codes:
            text = re.sub(rf'\b{code}\b', '<code>', text)
        for pattern, mark in SERIAL:
            text = pattern.sub(mark, text)
        return mask(text, self.stack.known)


def lines(a, b):
    """Differing rows. Clock times may differ by the seconds between both runs, but not by a time zone."""
    import difflib
    x, y = ([re.sub(r'\s+', ' ', row).strip() for row in (side if isinstance(side, list) else side.splitlines())] for side in (a, b))
    x, y = [r for r in x if r], [r for r in y if r]
    plain = [[CLOCK.sub('<clock>', row) for row in side] for side in (x, y)]
    out = []
    for tag, i, j, k, m in difflib.SequenceMatcher(None, *plain, autojunk=False).get_opcodes():
        if tag == 'equal':
            for p, q in zip(x[i:j], y[k:m]):
                for one, two in zip(CLOCK.finditer(p), CLOCK.finditer(q)):
                    gap = abs(minutes(one) - minutes(two))
                    if min(gap, 1440 - gap) > 3:
                        out.append(f'clock || {p[:200]} || {q[:200]}')
        else:
            out.append(f"{' / '.join(x[i:j])[:400]} || {' / '.join(y[k:m])[:400]}")
    return out


def minutes(found):
    hour = int(found[1]) % 12 + (12 if (found[4] or '').strip().lower() == 'pm' else 0) if found[4] else int(found[1])
    return hour * 60 + int(found[2])


def pictures(a, b):
    one, two = (Image.open(io.BytesIO(raw)).convert('RGB') for raw in (a, b))
    size = max(one.width, two.width), max(one.height, two.height)
    sheets = [Image.new('RGB', size, 'magenta') for _ in 'ab']
    for sheet, image in zip(sheets, (one, two)):
        sheet.paste(image)
    gap = ImageChops.difference(*sheets).convert('L').point(lambda v: 255 if v > 24 else 0)
    return gap.histogram()[255] / (size[0] * size[1]), gap.getbbox()


LAUNCH = {}


class World:
    """One backend as seen through the browser."""

    def __init__(self, pair, n, browser):
        self.pair, self.n, self.browser, self.pages, self.side = pair, n, browser, {}, SIDES[n]
        self.origin, self.vars = pair.sites[n].origin, pair.flow.vars[n]
        self.log, self.busy, self.moved, self.pay = {}, {}, {}, 'pay'
        self.ident = pair.stack.info['ident']

    # --- people and pages
    def page(self, actor, size=WIDE):
        if actor in self.pages:
            return self.pages[actor]
        context = self.browser.new_context(viewport=size, ignore_https_errors=True, reduced_motion='reduce', locale='en-IN', timezone_id='Asia/Kolkata',
                                           accept_downloads=True)
        context.set_default_timeout(15000)
        log = self.log[actor] = dict(toasts=[], console=[], reads=[], changes=[], **{'left out': []})
        self.busy[actor], self.moved[actor] = {}, time.time()
        answers = {}
        context.expose_function('cwToast', lambda text: log['toasts'].append(text))
        context.expose_function('cwPay', lambda order, amount: self.customer(order, amount))
        context.add_init_script(WATCH)

        def outside(route):
            url = route.request.url
            if url.startswith('https://checkout.razorpay.com/v1/checkout.js'):
                return route.fulfill(content_type='application/javascript', body=CHECKOUT)
            log['left out'].append(url.split('?')[0][:120])
            route.abort()
        context.route(lambda url: not url.startswith((self.origin, 'blob:', 'data:', 'about:')), outside)

        loading = {}  # Page and the time when a new document was requested for it.

        def left(page):
            """A new document has replaced the old one. The browser reports no end for some requests of the old one."""
            since = loading.pop(page, None)
            if since is None:  # The router of the application changed the address inside the same document.
                return
            for request, (began, origin) in list(self.busy[actor].items()):
                if origin is page and began < since:
                    self.busy[actor].pop(request, None)

        def attach(page):
            page.on('framenavigated', lambda frame: frame.parent_frame is None and left(page))
            page.on('console', lambda m: m.type == 'error' and 'ERR_FAILED' not in m.text and log['console'].append(m.text[:300]))
            page.on('pageerror', lambda e: log['console'].append('uncaught ' + str(e)[:300]))
            page.on('dialog', lambda d: d.accept('Checked by the desk') if d.type == 'prompt' else d.accept())
        context.on('page', attach)

        def owner(request):
            try:
                return request.frame.page
            except Exception:  # A request of a page that is still opening.
                return None

        def begin(request):
            if request.is_navigation_request():
                page = owner(request)
                if page and request.frame.parent_frame is None:
                    loading[page] = time.time()
            if '/api/' in request.url:
                self.busy[actor][request] = time.time(), owner(request)
                self.moved[actor] = time.time()

        def end(request):
            answer = answers.pop(request, None)
            if '/api/' in request.url:
                self.busy[actor].pop(request, None)
                self.moved[actor] = time.time()
                # The page renews its session and looks for new notices on a timer. Both depend on the clock.
                if answer and '/api/auth/refresh?' not in request.url and not (answer.ok and request.url.endswith('/api/workspace/notifications')):
                    path = re.sub(r'(revision|before|cursor|year)=[^&]*', r'\1=…', request.url[len(self.origin):])
                    log['reads' if request.method == 'GET' else 'changes'].append(f'{request.method} {path} {answer.status}')
        context.on('request', begin)
        context.on('response', lambda r: '/api/' in r.url and answers.__setitem__(r.request, r))
        context.on('requestfinished', end)
        context.on('requestfailed', lambda r: self.busy[actor].pop(r, None))
        page = self.pages[actor] = context.new_page()
        return page

    @staticmethod
    def confirm(page):
        """Answer a question of the application, as the handler of the browser's own dialogs does."""
        question = page.locator('dialog.cw-ask[open]')
        if not question.count():
            return
        field = question.locator('input, textarea')
        if field.count():
            field.first.fill('Checked by the desk')
        question.get_by_test_id('ask-confirm').click()
        question.wait_for(state='detached')
        page.wait_for_timeout(120)

    def settle(self, actor):
        page, limit = self.pages[actor], time.time() + 25
        page.wait_for_timeout(120)
        self.confirm(page)
        while time.time() < limit and (self.busy[actor] or time.time() - self.moved[actor] < .35):
            page.wait_for_timeout(80)
            self.confirm(page)
        for request, (began, _) in list(self.busy[actor].items()) if time.time() >= limit else ():
            # Waiting for it again at every later step would only make the whole journey slow.
            print(f'  open: {self.pair.name} [{actor}, {self.side}] {request.method} {request.url[len(self.origin):][:120]} since {time.time() - began:.0f}s', flush=True)
            self.busy[actor].pop(request, None)

    def go(self, actor, path):
        page = self.page(actor)
        page.goto(self.origin + self.fill(path))
        self.settle(actor)
        return page

    def fill(self, value):
        return self.pair.flow.fill(value, self.n)

    def enter(self, actor, name=None, password=PASSWORD, admin=None):
        """Sign in through the form that this kind of account uses."""
        admin = actor in ('root', 'manage', 'view', 'none', 'blocked') if admin is None else admin
        page = self.go(actor, '/admin/login' if admin else '/portal/login')
        page.get_by_test_id('login-identifier' if admin else 'login-email-input').fill(name or ACTORS[actor])
        page.get_by_test_id('login-password' if admin else 'login-password-input').fill(password)
        page.get_by_test_id('login-submit' if admin else 'login-submit-btn').click()
        page.wait_for_url(lambda url: '/login' not in url)
        self.settle(actor)
        return page

    # --- meeting points
    def together(self, job):
        """Run a job once for both sides."""
        self.pair.job = job
        self.pair.gate.wait()
        return self.pair.answer

    def set(self, collection, query, change):
        """Prepare the same state on both sides, for example a code that has run out."""
        def write():
            stack = self.pair.stack
            if collection == 'invitations':  # FastAPI keeps them with the website team. In Java they belong to the identity service.
                tables = stack.old['team_members'], stack.base('identity')['team_members']
            else:
                tables = stack.old[collection], stack.target(collection)
            for n, table in enumerate(tables):
                if not table.update_many(self.pair.flow.fill(query, n), self.pair.flow.fill(change, n)).matched_count:
                    raise LookupError(f'{SIDES[n]} has no {collection} for {query}')
        self.together(write)
        self.together(self.reset)

    def webhook(self, kind, **entities):
        """A signed event from the synthetic payment provider."""
        from scenarios_money import event

        def deliver():
            for n, side in enumerate(self.pair.flow.sides):
                raw, head = event(kind, **entities)(self.pair.flow.vars[n], n)
                got = side.send('POST', '/api/webhooks/razorpay', None, raw, headers=head)
                if got.status != 200:
                    raise RuntimeError(f'{SIDES[n]} answered {got.status} to {kind}: {got.raw[:200]}')
        self.together(deliver)

    def end_sessions(self, uid):
        import datetime
        self.set('auth_sessions', {'uid': uid}, {'$set': {'expires': datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=1)}})

    def put(self, collection, row):
        self.together(lambda: self.pair.flow.put(collection, row))
        self.together(self.reset)

    def reset(self):
        self.pair.flow.shot = self.pair.flow.snapshot() if self.pair.storage else None

    def step(self, name, actor, picture=True, full=True):
        """Compare the page, its messages, its requests and the stored records since the last step."""
        self.settle(actor)
        page = self.pages[actor]
        seen = page.evaluate(READ)
        raw = None
        if picture:
            page.evaluate('() => document.fonts.ready')
            page.evaluate(STEADY)
            # The checklist of a complete project is a very long page. A busy machine needs time to draw it.
            raw = page.screenshot(full_page=full, timeout=60000, animations='disabled', caret='hide', style='[data-sonner-toaster]{visibility:hidden!important}')
            page.evaluate('() => window.cwBack()')
        log = self.log[actor]
        self.pair.slots[self.n] = dict(seen, picture=raw, **{k: list(v) for k, v in log.items()})
        for rows in log.values():
            rows.clear()
        self.together(lambda: self.pair.compare(name, actor))
        return seen

    def evidence(self, name):
        for actor, page in self.pages.items():
            try:
                if self.pair.shots:
                    page.screenshot(path=self.pair.shots / f'{name}-{self.pair.name}-{actor}.{self.side}.png'.replace(' ', '-'))
            except Exception:
                pass

    def code(self, address):
        code = self.pair.mail.code(self.side, address)
        self.pair.codes.add(code)
        return code

    def download(self, actor, href):
        """Read a file inside the page, with the session of this person."""
        from pypdf import PdfReader
        status, kind, data = self.pages[actor].evaluate("""async href => { const got = await fetch(href, {credentials: 'include'});
            const raw = new Uint8Array(await got.arrayBuffer()); let text = ''; raw.forEach(n => { text += String.fromCharCode(n); });
            return [got.status, got.headers.get('content-type'), btoa(text)]; }""", href)
        raw = base64.b64decode(data)
        self.settle(actor)
        return f'{status} {kind}', '\n'.join(sheet.extract_text() for sheet in PdfReader(io.BytesIO(raw)).pages) if raw[:5] == b'%PDF-' else repr(raw[:200])

    def document(self, actor, href, name):
        """Compare the type and the readable text of a downloaded file."""
        title, text = self.download(actor, href)
        self.pair.slots[self.n] = dict(text=text, forms=[], path='', title=title, wide=False, picture=None)
        self.together(lambda: self.pair.compare(name, actor))

    # --- short forms for what people do most
    def press(self, actor, name, inside=None, exact=True, nth=0, role='button'):
        (inside or self.pages[actor]).get_by_role(role, name=name, exact=exact).nth(nth).click()
        self.settle(actor)

    def write(self, actor, inside=None, **fields):
        for label, value in fields.items():
            (inside or self.pages[actor]).get_by_label(label.replace('_', ' ')).first.fill(value)

    def tap(self, actor, testid):
        self.pages[actor].get_by_test_id(testid).click()
        self.settle(actor)

    def pick(self, actor, button, name, raw, kind='application/pdf'):
        """Choose a file through a button that opens the file window."""
        with self.pages[actor].expect_file_chooser() as window:
            button.click()
        window.value.set_files(dict(name=name, mimeType=kind, buffer=raw))

    def attach(self, actor, name, raw, kind='application/pdf', selector='input[type=file]', nth=0):
        self.pages[actor].locator(selector).nth(nth).set_input_files(dict(name=name, mimeType=kind, buffer=raw))

    def customer(self, order, amount):
        """What the person does in the payment window. The synthetic provider then holds the matching payment."""
        from gateway import KEYS, sign
        if self.pay == 'close':
            return dict(closed=True)
        if self.pay == 'fail':
            return dict(failed='The bank declined this payment.')
        payment = 'pay_' + order.split('_', 1)[1]
        self.pair.paid[self.n] = self.pair.stack.gateway.payments[self.n, payment] = dict(id=payment, order_id=order, currency='INR', amount=amount, status='captured')
        return dict(razorpay_order_id=order, razorpay_payment_id=payment, razorpay_signature=sign(KEYS[self.n]['key_secret'], f'{order}|{payment}'))
