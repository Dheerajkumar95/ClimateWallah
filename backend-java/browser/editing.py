"""Edit evidence and energy documents in a real browser. FastAPI has no such feature, so only the Java side plays. See README.md.

Needs a build with REACT_APP_FILE_EDITING=true.
"""
import argparse
import io
import re
import sys
import tempfile
import threading
import time
import traceback
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE.parent / 'contracts')]

from PIL import Image  # noqa: E402
from playwright.sync_api import sync_playwright  # noqa: E402
from pypdf import PdfReader  # noqa: E402

import projects  # noqa: E402
from pair import PHONE, Pair, Report, World  # noqa: E402
from site_pair import PEOPLE, Mailbox, Site, certificate, homes  # noqa: E402
from stack import Stack  # noqa: E402

PHONE_NUMBER = 'Phone 98765 43210'


def plan():
    """Two pages: an invented form with a phone number, and a page that does not belong to it."""
    from reportlab.pdfgen import canvas
    out = io.BytesIO()
    page = canvas.Canvas(out, pagesize=(595, 842), invariant=1)
    for n, rows in enumerate((['Synthetic area statement', PHONE_NUMBER, 'Built-up area 1200 sq m'], ['Page of another file'])):
        page.setFont('Helvetica', 20)
        for row, text in enumerate(rows):
            page.drawString(50, 750 - 80 * row, text)
        page.showPage()
    page.save()
    return out.getvalue()


def check(fact, text):
    if not fact:
        raise AssertionError(text)


class Single(Pair):
    """One side. Every step has to be free of browser errors, refused requests and horizontal overflow."""

    def __init__(self, *args):
        super().__init__(*args, storage=False)
        self.gate = threading.Barrier(1, action=self.meet)
        self.borrowed = True  # Steps of the other journeys only prepare the project. They are compared there.

    def compare(self, step, actor):
        if self.borrowed:
            return
        seen = self.slots[1]
        # A visitor who has not signed in yet is refused before the sign-in form.
        found = [('console', row) for row in seen['console'] if '401 (Unauthorized)' not in row] + [('wide', 'The page is wider than the window')] * bool(seen['wide'])
        found += [('refused', row) for row in seen['reads'] + seen['changes'] if int(row.rsplit(' ', 1)[1]) >= 400 and not re.search(r' /api/auth/(me|refresh-csrf) 401$', row)]
        if self.shots and seen['picture']:
            (self.shots / (re.sub(r'\W+', '-', f'{self.name}-{step}').strip('-').lower() + '.png')).write_bytes(seen['picture'])
        self.report.add(self.name, step, actor, found)

    def run(self, journey):
        started = time.time()
        with sync_playwright() as tool:
            browser = tool.chromium.launch()
            world = World(self, 1, browser)
            try:
                journey(world)
            except Exception as failure:
                traceback.print_exc()
                world.evidence('stopped')
                self.report.add(self.name, 'stopped', 'java', [('stopped', str(failure)[:600])])
                return False
            finally:
                browser.close()
                print(f'{self.name}: {time.time() - started:.0f}s', flush=True)
        return True


class Editor:
    def __init__(self, w, actor, name):
        self.w, self.actor, self.page = w, actor, w.pages[actor]
        w.press(actor, 'Edit ' + name)
        self.box = self.page.get_by_role('dialog', name='Edit ')
        self.ready()

    def ready(self):
        self.w.settle(self.actor)
        self.box.locator('.fe-page:not([data-busy]) img').wait_for()

    def press(self, name, exact=True):
        self.box.get_by_role('button', name=name, exact=exact).click()
        self.ready()

    def drag(self, tool, x, y, to_x, to_y):
        """Drag over the page. The numbers are shares of its width and height."""
        self.press(tool)
        sheet = self.box.locator('.fe-page')
        sheet.scroll_into_view_if_needed()
        area = sheet.bounding_box()
        at = lambda a, b: (area['x'] + a * area['width'], area['y'] + b * area['height'])
        self.page.mouse.move(*at(x, y))
        self.page.mouse.down()
        self.page.mouse.move(*at((x + to_x) / 2, (y + to_y) / 2))
        self.page.mouse.move(*at(to_x, to_y))
        self.page.mouse.up()
        self.ready()
        self.press(tool)

    def note(self, words, x, y):
        self.press('Note')
        self.box.get_by_label('Note', exact=True).fill(words)
        self.box.locator('.fe-page').click(position=self.point(x, y))
        self.ready()
        self.press('Note')

    def point(self, x, y):
        area = self.box.locator('.fe-page').bounding_box()
        return dict(x=x * area['width'], y=y * area['height'])

    def changes(self):
        return self.box.get_by_role('region', name='Changes').locator('li').all_inner_texts()

    def step(self, name):
        self.w.step(name, self.actor, full=False)

    def save(self):
        self.box.get_by_role('button', name='Save as new version').click()
        self.box.wait_for(state='detached')
        self.w.settle(self.actor)


def raw(w, actor, href):
    """A stored file, read with the session of this person."""
    import base64
    status, data = w.pages[actor].evaluate("""async href => { const got = await fetch(href, {credentials: 'include'});
        const bytes = new Uint8Array(await got.arrayBuffer()); let text = ''; bytes.forEach(n => { text += String.fromCharCode(n); });
        return [got.status, btoa(text)]; }""", href)
    check(status == 200, f'{href} answered {status}')
    return base64.b64decode(data)


def words(data):
    return [' '.join(page.extract_text().split()) for page in PdfReader(io.BytesIO(data)).pages]


def evidence(w):
    page = w.enter('client')
    projects.create(w)
    credits = projects.fill(w)
    w.pair.borrowed = False
    slug, key, _ = credits[0]
    address = '/portal/projects/{project}/assessment/' + slug

    def show():
        w.go('client', address)
        row = page.get_by_test_id('criterion-' + key)
        row.locator('summary').first.click()
        row.locator('details.cw-evidence summary', has_text='evidence').first.click()
        return row
    row = show()
    button = page.get_by_test_id('evidence-upload-' + key)
    for name, data, kind in (('area statement.pdf', plan(), 'application/pdf'), ('site photo.jpg', projects.photo(), 'image/jpeg')):
        w.pick('client', button, name, data, kind)
        button.click()
        row.get_by_role('button', name='Edit ' + name).wait_for()
        w.settle('client')
    w.step('files can be edited', 'client')

    editor = Editor(w, 'client', 'area statement.pdf')
    editor.step('editor opened')
    box = editor.box
    ask = box.get_by_role('button', name='Suggest changes')
    box.get_by_label('Describe the change').fill('phone number hide karo aur area 1800 kar do')
    check(ask.is_disabled(), 'The AI can be asked without consent.')
    box.get_by_text('Send this file to Google Gemini').click()
    ask.click()
    box.get_by_text('Phone number hide kar diya. Some suggestions were not allowed and were left out.').wait_for()
    editor.ready()
    check(len(editor.changes()) == 1, f'Only one suggestion is allowed: {editor.changes()}')
    editor.step('suggestion of the AI')
    editor.press('Undo last change')
    check(not editor.changes() and not box.get_by_text('hide kar diya').count(), 'The suggestion is still there.')

    editor.drag('Hide', .06, .185, .45, .215)
    editor.note('Area checked on site', .1, .4)
    editor.drag('Box', .07, .27, .6, .32)
    editor.drag('Highlight', .07, .09, .55, .125)
    editor.press('Next')
    editor.press('Remove page')
    check(len(editor.changes()) == 5, f'Five changes expected: {editor.changes()}')
    editor.step('five changes before saving')
    editor.save()
    row.get_by_text('Edited by').first.wait_for()
    row.get_by_text('Edited by').first.click()
    w.step('edited file with its history', 'client')
    original = row.get_by_role('link', name='Open the original file').get_attribute('href')
    stored = w.pages['client'].evaluate("""async () => (await (await fetch('/api/collaboration/' + location.pathname.split('/projects/')[1].split('/')[0],
        {credentials: 'include'})).json())""")
    check(w.vars['project'] in str(stored), 'The project cannot be read.')
    check(words(raw(w, 'client', original)) == words(plan()), 'The original file changed.')
    current = [link.get_attribute('href') for link in row.locator('a[href*="/files/"], a[href*="/uploads/"]').all()]
    texts = [words(data) for data in (raw(w, 'client', href) for href in current if href != original) if data[:5] == b'%PDF-']
    edited = [t for t in texts if len(t) == 1 and 'Area checked on site' in t[0]]
    check(edited, f'The new version is not offered: {current} {texts}')
    check('98765' not in edited[0][0], 'The hidden number is still in the file.')

    photo = Editor(w, 'client', 'site photo.jpg')
    photo.press('Light')
    slider = photo.box.get_by_label('Brightness')
    slider.fill('30')
    photo.press('Apply')
    photo.press('Light')
    photo.press('Right')
    photo.drag('Crop', .1, .1, .9, .9)
    photo.step('photo with three changes')
    photo.save()
    row.get_by_text('Edited by').nth(1).wait_for()

    # The phone size, and going back to the original.
    page.set_viewport_size(PHONE)
    row = show()
    photo = Editor(w, 'client', 'site photo (edited).jpg')
    photo.step('editor on a phone')
    photo.box.get_by_role('button', name='Restore the original').click()
    page.get_by_test_id('ask-confirm').click()
    photo.box.wait_for(state='detached')
    w.settle('client')
    w.step('original photo restored on a phone', 'client')
    page.set_viewport_size(dict(width=1366, height=900))

    # The reviewer sees the mark and the original, and has no editor.
    w.go('client', '/portal/projects/{project}')
    page.get_by_test_id('overview-submit-btn').click()
    w.settle('client')
    first, desk = w.ident('user', 'reviewer', 1), w.enter('manage')
    w.go('manage', '/admin/certification/projects')
    w.tap('manage', w.fill('assign-open-{project}'))
    w.tap('manage', 'assign-reviewer-' + first)
    desk.get_by_test_id('assign-due').fill('2027-03-01')
    w.tap('manage', 'assign-confirm-btn')
    sheet = w.enter('reviewer')
    w.go('reviewer', '/reviewer/projects/{project}?credit=' + key)
    part = sheet.get_by_test_id('review-crit-' + key)
    part.get_by_text('Edited by').first.click()
    w.step('reviewer sees who edited the file', 'reviewer')
    check(words(raw(w, 'reviewer', part.get_by_role('link', name='Open the original file').first.get_attribute('href'))) == words(plan()),
          'The reviewer cannot read the original.')
    check(not sheet.get_by_role('button', name=re.compile('^Edit ')).count(), 'The reviewer can edit.')


def documents(w):
    page = w.enter('client')
    w.go('client', '/portal/energy')
    w.press('client', 'Create AI Energy Audit')
    page.wait_for_url('**audit=**')
    w.settle('client')
    w.pair.borrowed = False
    # An unfinished form goes back to its first open step after every upload.
    show = lambda: w.press('client', 'Documents & drawings', exact=False)
    show()
    panel = page.locator('.ea-document-panel')
    panel.get_by_label('Document name').fill('Floor plan')
    panel.get_by_label('PDF or image').set_input_files(dict(name='floor plan.pdf', mimeType='application/pdf', buffer=plan()))
    w.press('client', 'Attach document', panel)
    show()
    editor = Editor(w, 'client', 'Floor plan')
    editor.press('Right')
    editor.drag('Hide', .1, .05, .9, .3)
    editor.step('energy document in the editor')
    editor.save()
    show()
    panel.get_by_text('Edited by').click()
    w.step('energy document with its history', 'client')
    link = panel.get_by_role('link', name='Open the original file').get_attribute('href')
    check(words(raw(w, 'client', link)) == words(plan()), 'The original document changed.')


PLAN = {'evidence editing': evidence, 'energy document editing': documents}


def run(plan, flag, provider=None):
    """Play journeys that only the Java side knows. Returns whether something went wrong."""
    parser = argparse.ArgumentParser()
    parser.add_argument('part', nargs='?', help='one journey instead of both')
    parser.add_argument('--build', default=str(HERE.parent.parent / 'frontend/build'))
    parser.add_argument('--shots')
    parser.add_argument('--logs')
    args = parser.parse_args()
    if not all((home / 'index.html').is_file() for home in homes(args.build).values()):
        parser.error(f'Build the frontend with {flag}=true first.')
    shots = Path(args.shots) if args.shots else None
    shots and shots.mkdir(parents=True, exist_ok=True)
    report, chosen, done = Report(), [args.part] if args.part else list(plan), 0
    with tempfile.TemporaryDirectory() as folder:
        public, tls = certificate(folder)
        sites, mail = [Site(args.build, tls) for _ in range(2)], Mailbox(folder, public, tls, PEOPLE)
        try:
            with Stack(args.logs, origins=[site.origin for site in sites], mail=mail, provider=provider) as stack:
                sites[1].locate = stack.spring.locate
                for name in chosen:
                    done += Single(stack, report, name, sites, mail, shots).run(plan[name])
        finally:
            for item in (*sites, mail):
                item.close()
    bad = [s for s in report.steps if s['differences']]
    print(f'{done} of {len(chosen)} journeys finished. {len(report.steps)} steps, {len(bad)} with problems.')
    return bool(bad) or done != len(chosen)


if __name__ == '__main__':
    sys.exit(run(PLAN, 'REACT_APP_FILE_EDITING', HERE / 'planner.py'))
