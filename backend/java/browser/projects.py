"""A certification project from the first form to the certificate: client, member, administrators, two reviewers and the super administrator."""
from scenarios import pdf

REPLY = 'The drawing now shows the revised area'


def create(w, name='Browser Tower', actor='client', area='1800'):
    page = w.go(actor, '/portal/projects/new/IGBC')
    page.get_by_test_id('cp-name').fill(name)
    page.get_by_test_id('cp-next').click()
    page.get_by_test_id('cp-area').fill(area)
    page.get_by_test_id('cp-next').click()
    page.get_by_test_id('cp-city').fill('Pune')
    page.get_by_test_id('cp-submit').click()
    page.wait_for_url(lambda url: '/projects/new' not in url)
    w.settle(actor)
    w.vars['project'] = page.url.split('/projects/')[1].split('/')[0].split('?')[0]
    return page


def lifecycle(w):
    first, second = w.ident('user', 'reviewer', 1), w.ident('user', 'reviewer', 2)
    page = w.enter('client')
    w.go('client', '/portal/projects/new/IGBC')
    page.get_by_test_id('cp-next').click()
    w.step('project without a name', 'client')
    create(w)
    w.step('project created', 'client')
    credits = fill(w)
    page.get_by_test_id('overview-submit-btn').click()
    w.step('project submitted', 'client')
    slug = credits[0][0]
    w.go('client', '/portal/projects/{project}/assessment/' + slug)
    w.step('answers locked after submission', 'client')

    # The administrator hands the project to a reviewer, and later to another one.
    desk = w.enter('manage')
    w.go('manage', '/admin/certification/projects')
    w.step('submitted project in the administrator list', 'manage')
    w.tap('manage', w.fill('assign-open-{project}'))
    w.step('choose a reviewer', 'manage')
    w.tap('manage', 'assign-reviewer-' + first)
    desk.get_by_test_id('assign-due').fill('2027-03-01')
    desk.get_by_test_id('assign-priority').select_option('high')
    desk.get_by_test_id('assign-instructions').fill('Check the drawings')
    w.tap('manage', 'assign-confirm-btn')
    w.step('reviewer assigned', 'manage')
    w.enter('reviewer')
    w.go('reviewer', '/reviewer/projects/{project}')
    w.step('reviewer opens the project', 'reviewer')
    w.go('manage', '/admin/certification/projects')
    w.tap('manage', w.fill('assign-open-{project}'))
    w.tap('manage', 'assign-reviewer-' + second)
    w.step('reassignment needs a reason', 'manage')
    desk.get_by_label('Reason for reassignment').fill('Schedule conflict')
    desk.get_by_role('checkbox', name='End the current professional').check()
    w.tap('manage', 'assign-confirm-btn')
    w.step('reviewer changed', 'manage')
    w.go('reviewer', '/reviewer/projects/{project}')
    w.step('previous reviewer lost access', 'reviewer')
    w.go('reviewer', '/reviewer/assignments')
    w.step('previous reviewer list', 'reviewer')
    sheet = w.enter('reviewer2')
    w.go('reviewer2', '/reviewer/assignments')
    w.step('new reviewer list', 'reviewer2')
    sheet.get_by_test_id(w.fill('assignment-{project}')).click()
    w.settle('reviewer2')
    w.step('new reviewer opens the project', 'reviewer2')

    review(w, credits)
    finalize(w)


def fill(w, actor='client'):
    """Answer all sections in order and attach evidence for every answer. Returns (section, criterion, points)."""
    page, done, points = w.pages[actor], [], 0
    w.tap(actor, 'overview-continue-btn')
    for number in range(20):
        slug = page.url.split('/assessment/')[1]
        rows = page.locator('details.cw-requirement')
        ids = rows.evaluate_all("rows => rows.map(r => [r.dataset.testid.slice(10), !!r.querySelector('[data-testid^=met-]'), "
                                "Math.max(0, ...[...r.querySelectorAll('label')].filter(l => l.textContent.trim().startsWith('Points claimed'))"
                                ".flatMap(l => [...l.querySelectorAll('option')].map(o => Number(o.value))))])")
        if number == 0:
            w.tap(actor, 'section-continue')
            w.step('section without its requirements', actor)
        for key, mandatory, most in ids:
            if not mandatory and points >= 62 and number:
                continue
            row = page.get_by_test_id('criterion-' + key)
            row.locator('summary').first.click()
            # The page saves an answer after a short delay. The file follows once the answer is stored.
            with page.expect_response(lambda r: r.request.method == 'PUT' and '/assessment/' in r.url):
                if mandatory:
                    page.get_by_test_id('met-' + key).check()
                else:
                    row.get_by_label('Points claimed').select_option(str(most))
                    points += most
            row.locator('details.cw-evidence summary', has_text='Supporting evidence').click()
            button = page.get_by_test_id('evidence-upload-' + key)
            w.pick(actor, button, f'proof-{len(done)}.pdf', pdf(key))
            if len(done) == 0:
                w.step('evidence chosen but not sent', actor)
            button.click()
            button.get_by_text('Upload', exact=True).wait_for()
            if len(done) == 0:
                w.step('evidence uploaded', actor)
            row.locator('summary').first.click()
            done.append((slug, key, 0 if mandatory else most))
        w.tap(actor, 'section-continue')
        page.wait_for_url(lambda url: '/assessment/' + slug not in url)
        w.step(f'section {number + 1} completed', actor)
        if '/assessment/' not in page.url:
            return done
    raise RuntimeError('The assessment has no end.')


def review(w, credits, reviewer='reviewer2'):
    sheet, page = w.pages[reviewer], w.pages['client']
    asked = next(row for row in credits if row[2] > 1)
    for number, (slug, key, points) in enumerate(credits):
        w.go(reviewer, '/reviewer/projects/{project}?credit=' + key)
        desk = sheet.get_by_test_id('review-crit-' + key)
        if number == 0:
            desk.get_by_role('button', name='View', exact=True).first.click()
            w.step('evidence preview', reviewer)
            w.press(reviewer, 'Close preview')
            desk.locator('[data-testid^="ev-approve-"]').first.click()
            w.settle(reviewer)
            w.step('evidence approved', reviewer)
        if key == asked[1]:
            w.press(reviewer, 'Ask changes', desk)
            w.step('change request needs an explanation', reviewer)
            desk.locator('textarea').fill('Confirm the revised area')
            w.press(reviewer, 'Send correction request', desk)
            w.step('correction requested', reviewer)
            sheet.get_by_test_id('review-forward-btn').scroll_into_view_if_needed()
            w.go('client', '/portal/projects/{project}')
            w.step('client sees the correction request', 'client')
            w.press('client', '1 changes requested →')
            panel = page.get_by_role('dialog')
            w.step('correction form', 'client')
            panel.get_by_label('Evidence and notes').fill('Revised drawing attached')
            panel.get_by_label('Reply').fill(REPLY)
            w.press('client', 'Resubmit correction', panel)
            w.step('correction sent', 'client')
            w.go(reviewer, '/reviewer/projects/{project}?credit=' + key)
            w.step('reviewer sees the correction', reviewer)
            w.press(reviewer, 'Partial', desk)
            desk.locator('textarea').fill('One point is not proven')
            w.press(reviewer, 'Confirm partial approval', desk)
            w.step('partial approval', reviewer)
            continue
        w.press(reviewer, 'Approve', desk)
        w.press(reviewer, 'Confirm approval', desk)
        if number in (0, len(credits) - 1):
            w.step('requirement approved' if number == 0 else 'all requirements decided', reviewer)
    sheet.get_by_test_id('review-comment').fill('Ready for the final decision')
    w.tap(reviewer, 'review-save-btn')
    w.step('review saved', reviewer)
    w.tap(reviewer, 'review-forward-btn')
    w.step('review forwarded', reviewer)


def finalize(w):
    row = w.fill('review-open-{project}')
    held = w.enter('blocked')
    w.go('blocked', '/admin/certification/projects')
    held.get_by_test_id(row).click()
    w.settle('blocked')
    held.get_by_test_id('cert-number').fill('CW-BROWSER-1')
    w.tap('blocked', 'finalize-submit-btn')
    w.step('administrator without this right', 'blocked')
    desk = w.enter('root')
    w.go('root', '/admin/certification/projects')
    w.tap('root', row)
    w.step('final decision form', 'root')
    w.tap('root', 'finalize-submit-btn')
    w.step('certificate number missing', 'root')
    desk.get_by_test_id('cert-number').fill('CW-BROWSER-1')
    w.tap('root', 'finalize-submit-btn')
    w.step('project certified', 'root')
    w.tap('root', w.fill('project-view-{project}'))
    w.step('finished project with its history', 'root')
    page = w.go('client', '/portal/projects/{project}')
    w.step('client sees the certificate', 'client')
    report = page.get_by_test_id('download-review-report').get_attribute('href')
    text = ' '.join(w.download('client', report)[1].split())
    for fact in ('Browser Tower', 'Aarav Mehta', 'Rohan Kapoor', 'IGBC', 'Silver', '65', 'Ready for the final decision', 'Access to Amenities and Transport', '1 of 2' if w.n else '1/2'):
        assert fact in text, f'{fact} is missing in the review report: {text[:600]}'
    w.document('client', report, 'review report')
    if w.n:  # FastAPI has no certificate for the current checklist, a reviewed difference. The Java files are checked on their own.
        for name in ('download-certificate', 'download-docket'):
            title, text = w.download('client', page.get_by_test_id(name).get_attribute('href'))
            assert title.startswith('200 application/pdf') and 'Browser Tower' in text and 'CW-BROWSER-1' in text, (name, title, text[:300])
    w.step('files read', 'client', picture=False)
    w.go('client', '/portal/dashboard')
    w.step('client dashboard after certification', 'client')
    w.go('reviewer2', '/reviewer/account')
    w.step('reviewer account after certification', 'reviewer2')


def drafts(w):
    """Evidence can be replaced and removed, and a draft can be deleted."""
    page = w.enter('client')
    create(w, 'Draft Tower')
    w.tap('client', 'overview-continue-btn')
    row = page.locator('details.cw-requirement').first
    key = row.get_attribute('data-testid')[10:]
    row.locator('summary').first.click()
    page.get_by_test_id('met-' + key).check()
    page.wait_for_timeout(1500)
    w.step('answer saved automatically', 'client')
    row.locator('details.cw-evidence summary', has_text='Supporting evidence').click()
    button = page.get_by_test_id('evidence-upload-' + key)
    w.pick('client', button, 'program.exe', b'MZ', 'application/octet-stream')
    button.click()
    w.step('wrong file type', 'client')
    page.reload()
    w.settle('client')
    row.locator('summary').first.click()
    row.locator('details.cw-evidence summary', has_text='Supporting evidence').click()
    w.pick('client', button, 'plan.pdf', pdf('First'))
    button.click()
    w.pick('client', row.get_by_role('button', name='Replace', exact=True), 'plan-2.pdf', pdf('Second'))
    button.click()
    row.get_by_text('plan-2.pdf').wait_for()
    w.step('evidence replaced', 'client')
    w.press('client', 'Remove plan-2.pdf', row)
    w.step('evidence removed', 'client')
    w.go('client', '/portal/projects/{project}')
    w.press('client', 'Delete draft')
    w.step('delete asks for confirmation', 'client')
    page.get_by_role('dialog').get_by_role('textbox').fill('DELETE')
    page.get_by_role('dialog').get_by_role('button', name='Delete', exact=True).click()
    w.step('draft deleted', 'client')


def photo():
    """A picture as a phone stores it: the sensor lies on its side and a note tells how to turn it."""
    import io
    from PIL import Image, ImageDraw
    image = Image.new('RGB', (900, 600), 'white')
    ImageDraw.Draw(image).rectangle((0, 0, 300, 600), fill=(20, 120, 80))
    note, out = Image.Exif(), io.BytesIO()
    note[0x0112] = 6
    image.save(out, 'JPEG', exif=note, quality=95)
    return out.getvalue()


def guideline(w):
    """The guideline of the administrator reaches the right requirement, and files in the project chat open as a preview."""
    guide = pdf('Guideline of the authority')
    desk = w.enter('manage')
    w.go('manage', '/admin/certification/checklists')
    desk.locator('select', has=desk.locator('option', has_text='Commercial')).select_option('Commercial')
    w.settle('manage')
    title = desk.locator('article summary', has_text='Guideline PDF').first
    title.click()
    desk.locator('article').first.locator('input[type=file]').set_input_files(dict(name='मार्गदर्शिका.PDF', mimeType='application/pdf', buffer=guide))
    desk.get_by_role('link', name='View PDF').wait_for()
    w.step('guideline attached', 'manage')
    w.press('manage', 'Save draft')
    w.step('checklist saved', 'manage')
    page = w.enter('client')
    create(w, 'Before Publication')
    w.tap('client', 'overview-continue-btn')
    assert not page.locator('a[href*="/checklist-guides/"]').count(), 'A draft checklist must not reach a client.'
    w.press('manage', 'Publish')
    w.step('checklist published', 'manage')
    w.go('client', '/portal/projects')
    create(w, 'किर्लोस्कर भवन')
    w.step('project with a Hindi name', 'client')
    w.tap('client', 'overview-continue-btn')
    row = page.locator('details.cw-requirement', has=page.locator('a[href*="/checklist-guides/"]'))
    assert row.count() == 1, f'{row.count()} requirements show the guideline'
    row.locator('summary').first.click()
    w.step('requirement with its guideline', 'client')
    link = row.locator('a[href*="/checklist-guides/"]').get_attribute('href')
    assert 'Guideline of the authority' in w.download('client', link)[1]
    for name, raw, kind in (('साइट फोटो.jpg', photo(), 'image/jpeg'), ('Drawing.PDF', pdf('Shared drawing'), 'application/pdf')):
        w.go('client', '/portal/projects/{project}')
        w.press('client', 'Project chat')
        room = page.locator('.cw-room')
        room.locator('input[type=file]').set_input_files(dict(name=name, mimeType=kind, buffer=raw))
        room.get_by_placeholder('Write a message…').fill('Please check ' + name)
        w.press('client', 'Send', room)
        w.step(f'{kind} sent', 'client')
        w.press('client', name, room)
        page.get_by_alt_text('Page 1').wait_for()
        w.step(f'{kind} preview', 'client')


PLAN = {'certification project': (lifecycle, {}), 'draft project': (drafts, {}), 'guideline and chat files': (guideline, {})}
