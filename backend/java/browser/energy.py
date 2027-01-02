"""An energy audit from the empty draft to the signed review: client, member, administrator and two auditors."""
from scenarios import pdf, png

MONTHS = [f'2025-{n:02d}' for n in range(1, 13)]
NAMES = 'Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec'.split()


def wizard(w, actor='client'):
    page = w.pages[actor]
    w.step('empty audit form', actor)
    w.press(actor, 'Save & next')
    w.step('required details missing', actor)
    for label, value in (('Project / Building name', 'Browser Energy Tower'), ('Client / Owner', 'Synthetic Owner'), ('Full address', 'Test address'),
                         ('City', 'Bengaluru'), ('Gross built-up area (above ground)', '1200'), ('Conditioned area', '1000')):
        page.get_by_label(label, exact=True).first.fill(value)
    page.get_by_label('Building typology', exact=True).first.select_option('Office')
    page.get_by_label('First month of audit period').fill('2025-01')
    w.press(actor, 'Save & next')
    w.step('project section saved', actor)
    for label, value in (('Operating days per week', '5'), ('Weekday operating hours (start – end)', '09:00-18:00'), ('Design occupancy (peak headcount)', '100'),
                         ('Average daily occupancy', '80')):
        page.get_by_label(label, exact=True).first.fill(value)
    w.press(actor, 'Save & next')
    w.step('operations section saved', actor)
    number = 0
    while page.get_by_label('This section does not apply to this building').count():
        page.get_by_label('This section does not apply to this building').check()
        page.get_by_placeholder('Explain why this section does not apply.').fill('The synthetic building does not have this system.')
        w.press(actor, 'Save & next')
        number += 1
        if number in (1, 8):
            w.step(f'{number} sections marked as not applicable', actor)
    for choice in page.locator('.ea-form-groups select').all():
        choice.select_option('Pending')
    w.press(actor, 'Save & next')
    w.step('document checklist saved', actor)


def bills(w, actor='client'):
    page = w.pages[actor]
    upload = lambda n, raw: page.locator('article.ea-month-card').nth(n).locator('input[type=file]').set_input_files(
        dict(name='bill.pdf', mimeType='application/pdf', buffer=raw))
    upload(0, b'text')
    w.step('bill that is not a PDF', actor)
    for n in range(12):
        upload(n, pdf('Utility ' + MONTHS[n]))
        page.locator('article.ea-month-card').nth(n).get_by_text('Review values').wait_for()
        w.settle(actor)
        if n == 0:
            w.step('bill uploaded', actor)
        editor = page.locator('form.ea-bill-editor')
        if not editor.count() or NAMES[n] not in editor.locator('h3').inner_text():
            page.locator('article.ea-month-card').nth(n).locator('.ea-month-select').click()
        for group in editor.locator('details').all():
            group.evaluate('d => { d.open = true; }')
        fields = {'Electricity provider': 'BESCOM', 'Consumer / account number': 'A-100', 'Meter number': 'M-1', 'Tariff category': 'HT-2A',
                  'contract demand': '2000', 'recorded demand': '800', 'Energy (kWh)': '1000', 'Total payable (₹)': '5000'}
        for label, value in fields.items():
            editor.get_by_label(label).first.fill(value)
        editor.get_by_label('Comparable demand unit').select_option('kVA')
        w.press(actor, 'Confirm bill values', editor)
        page.locator('article.ea-month-card').nth(n).get_by_text('Confirmed', exact=True).wait_for()
        if n in (0, 11):
            w.step(f'{n + 1} bills confirmed', actor)


def audit(w):
    first, second = 'auditor', 'auditor2'
    page = w.enter('client')
    w.go('client', '/portal/energy')
    w.press('client', 'Create AI Energy Audit')
    page.wait_for_url('**audit=**')
    w.settle('client')
    w.vars['audit'] = page.url.split('audit=')[1].split('&')[0]
    wizard(w)
    bills(w)
    w.press('client', 'Save & finish')
    w.step('audit form finished', 'client')
    w.press('client', 'Generate analysis & report')
    w.step('analysis generated', 'client')
    with page.expect_download():
        page.get_by_role('button', name='Download report').click()
    w.settle('client')
    w.press('client', 'Submit for professional review')
    w.step('audit submitted', 'client')

    desk = w.enter('manage')
    w.go('manage', '/admin/energy?audit={audit}')
    w.step('administrator opens the audit', 'manage')

    def assign(title, name, reason=None):
        w.press('manage', title)
        panel = desk.get_by_role('dialog')
        panel.get_by_role('button', name=name).click()
        panel.get_by_label('Instructions').fill('Check the bills')
        if reason:
            panel.get_by_label('Reason for reassignment').fill(reason)
            panel.get_by_role('checkbox').check()
        w.press('manage', 'Confirm assignment', panel, exact=False)
    people = w.together(lambda: [w.pair.stack.old['users'].find_one({'id': w.ident('user', 'auditor', n)})['name'] for n in (1, 2)])
    assign('Assign auditor', people[0])
    w.step('auditor assigned', 'manage')
    w.enter(first)
    w.go(first, '/auditor/energy?audit={audit}')
    w.step('first auditor opens the audit', first)
    assign('Reassign auditor', people[1], 'Schedule conflict')
    w.step('auditor changed', 'manage')
    w.go(first, '/auditor/energy?audit={audit}')
    w.step('first auditor lost access', first)
    expert = w.enter(second)
    w.go(second, '/auditor/energy?audit={audit}')
    w.press(second, 'Start review')
    w.step('review started', second)

    # Correction: the auditor asks, the client answers, the auditor closes the request.
    w.go(second, '/auditor/energy?audit={audit}&tab=requests')
    expert.get_by_text('Request more information').click()
    expert.get_by_label('What information do you need?').fill('Confirm the conditioned area')
    w.press(second, 'Send request')
    w.step('information requested', second)
    w.go('client', '/portal/energy?audit={audit}&tab=requests')
    w.step('client sees the request', 'client')
    page.get_by_label('Your response').fill('The area is confirmed')
    w.press('client', 'Submit response')
    w.step('client answered', 'client')
    w.go(second, '/auditor/energy?audit={audit}&tab=requests')
    expert.get_by_label('Resolution note').fill('Checked with the drawing')
    w.press(second, 'Resolve request')
    w.step('request resolved', second)

    w.go(second, '/auditor/energy?audit={audit}&tab=visits')
    expert.get_by_label('Proposed time 1').fill('2027-03-05T11:00')
    expert.get_by_label('Visit purpose').fill('Site check')
    w.press(second, 'Propose visit')
    w.step('visit proposed', second)
    w.go('client', '/portal/energy?audit={audit}&tab=visits')
    w.step('client sees the visit', 'client')
    page.get_by_role('button', name='2027').or_(page.get_by_role('button', name='Mar')).first.click()
    w.step('visit accepted', 'client')

    # Finalization: a review record, signature images, public verification and revocation.
    w.go(second, '/auditor/energy?audit={audit}&tab=professional')
    for label, value in dict(scope='Twelve months of bills', observations='The confirmed bills and the plant were inspected.', limitations='No metering campaign').items():
        expert.get_by_role('textbox', name=label, exact=True).fill(value)
    expert.get_by_role('checkbox').first.check()
    w.press(second, 'Issue professional review record')
    w.step('review record issued', second)
    w.press(second, 'Sign & seal')
    for n, name in enumerate(('Signature image', 'Professional seal image')):
        expert.get_by_label(name).set_input_files(dict(name=f'image-{n}.png', mimeType='image/png', buffer=png(8 + n)))
    expert.get_by_label('I authorize these images').check()
    w.press(second, 'Approve signature & seal')
    w.step('review record signed', second)
    w.go('client', '/portal/energy?audit={audit}&tab=professional')
    w.step('client sees the review record', 'client')
    link = page.get_by_role('link', name='Verify record').get_attribute('href')
    w.go('visitor', link)
    w.step('public verification', 'visitor')
    w.go('client', '/portal/energy?audit={audit}')
    w.step('finished audit', 'client')
    w.go('manage', '/admin/energy?audit={audit}&tab=professional')
    w.press('manage', 'Revoke')
    w.step('review record revoked', 'manage')
    w.go('visitor', link)
    w.step('public verification after revocation', 'visitor')


def drafts(w):
    page = w.enter('client')
    w.go('client', '/portal/energy')
    w.press('client', 'Create AI Energy Audit')
    page.wait_for_url('**audit=**')
    w.settle('client')
    w.press('client', 'Request Expert Assistance')
    w.step('expert request form', 'client')
    page.get_by_label('Project brief').fill('Prepare all sections')
    w.press('client', 'Confirm request')
    w.step('expert requested', 'client')
    w.go('client', '/portal/energy')
    w.press('client', 'Create AI Energy Audit')
    page.wait_for_url('**audit=**')
    w.go('client', '/portal/energy')
    w.step('two drafts in the portfolio', 'client')
    page.get_by_title('Delete draft').first.click()
    page.get_by_label('Type DELETE to confirm').fill('DELETE')
    page.get_by_role('dialog').get_by_role('button', name='Delete draft').click()
    w.step('audit draft deleted', 'client')


PLAN = {'energy audit': (audit, {}), 'energy drafts': (drafts, {})}
