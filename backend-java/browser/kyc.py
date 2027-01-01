"""Verification of reviewers and auditors and the change of a role in a real browser. FastAPI has neither, so only the Java side plays.

Needs a build with REACT_APP_PROFESSIONAL_KYC=true. All people, numbers and documents are invented. See README.md.
"""
import io
import re
import sys

from editing import check, run
from pair import PHONE
from people import CHOSEN, pdf

FULL = '2345 6789 0124'  # Invented. Only its check digit is right.


def card(title, *rows):
    """A picture of an invented document. The number stands at a known place."""
    from PIL import Image, ImageDraw, ImageFont
    sheet = Image.new('RGB', (900, 560), '#f7f3e8')
    pen = ImageDraw.Draw(sheet)
    font = ImageFont.load_default(34)
    pen.rectangle((8, 8, 892, 552), outline='#7a8f86', width=4)
    for n, text in enumerate((title, 'SAMPLE, NOT A REAL DOCUMENT', *rows)):
        pen.text((90, 50 + 70 * n), text, '#1d2b26', font)
    out = io.BytesIO()
    sheet.save(out, 'PNG')
    return out.getvalue()


def watch(page):
    """Remember what leaves the browser. A full Aadhaar number must never be part of it."""
    sent = []
    page.on('request', lambda r: '/api/' in r.url and r.method != 'GET' and sent.append((r.url, r.post_data_buffer or b'')))
    return sent


def register(w, actor, role, email, name):
    page = w.go(actor, f'/portal/{role}-register')
    field = lambda label: page.get_by_label(label, exact=False).first
    if role == 'reviewer':
        w.write(actor, Full_name=name, Email=email, Phone='98765 43210', City='Pune', Password=CHOSEN, Confirm_password=CHOSEN)
        w.press(actor, 'Commercial')
        w.press(actor, 'IGBC')
    else:
        w.write(actor, name=name, email=email, qualification='BE Electrical', credential='BEE-1001', specialization='HVAC', city='Pune')
        field('Mobile number').fill('98765 43211')
    field('Alternate mobile number').fill('98765 43219')
    field('Gender').select_option('female')
    check(field('Citizenship').input_value() == 'Indian', 'The citizenship is not prepared.')
    w.step(f'{role} form with the new questions', actor)
    w.press(actor, 'Send verification code')
    page.locator('input[inputmode=numeric]').fill(w.code(email))
    if role == 'auditor':
        page.locator('input[type=password]').fill(CHOSEN)
    w.press(actor, 'Verify email' if role == 'reviewer' else 'Verify & create application')
    page.wait_for_url(f'**/{role}/account')
    w.step(f'{role} account opens and asks for the verification', actor)
    w.press(actor, 'Continue verification', role='link')
    return page


def upload(w, actor, label, name, raw, kind='application/pdf', numbers=()):
    group = w.pages[actor].get_by_role('group', name=label)
    for field, value in numbers:
        group.get_by_label(field).fill(value)
    w.pick(actor, group.get_by_role('button', name=re.compile('^(Upload|Replace) ')), name, raw, kind)
    w.settle(actor)
    return group


def fill(w, actor, n, name):
    """Everything except the identity document."""
    page = w.pages[actor]
    form = page.get_by_role('form', name='Personal details and address')
    w.write(actor, form, Full_name=name, Date_of_birth='1990-02-03', Mobile_number=f'98765 4321{n}', House=f'{n} Sample Road', City='Pune', PIN='411001')
    form.get_by_label('State', exact=False).fill('Maharashtra')
    w.press(actor, 'Save details and address')
    bank = page.get_by_role('form', name='PAN and bank details')
    w.write(actor, bank, PAN_number=f'ABCPE123{n}F', Bank_account_number=f'12345678{n}', Type_the_account_number_again=f'12345678{n}', IFSC='ABCD0123456', UPI_ID=f'sample{n}@bank')
    w.press(actor, 'Save PAN and bank details')
    upload(w, actor, 'PAN card', 'pan.png', card('PAN CARD', name, f'ABCPE123{n}F'), 'image/png')
    for label in ('Class 10 marksheet or certificate', 'Class 12 or diploma marksheet or certificate', 'Graduation degree or certificate'):
        upload(w, actor, label, f'{label[:8]}.pdf', pdf(f'{label} {name}'))


def declare(w, actor):
    for words in ('My details are true', 'I work independently', 'ClimateWallah may use'):
        w.pages[actor].get_by_label(words, exact=False).check()


def verification(w):
    w.pair.borrowed = False
    root = w.enter('root')
    w.go('root', '/admin/certification/verifications?tab=form')
    w.step('fields of the form', 'root')
    w.press('root', 'Add a field')
    box = root.get_by_role('dialog', name='Add a field')
    box.get_by_label('Name').fill('LEED AP certificate')
    box.get_by_label('Auditor').uncheck()
    box.get_by_label('Mandatory').check()
    w.step('new certification for reviewers', 'root', full=False)
    w.press('root', 'Save', box)
    root.get_by_role('button', name='Edit LEED AP certificate').wait_for()
    w.press('root', 'Mobile verification')
    w.step('codes by SMS are off', 'root')

    page = register(w, 'expert', 'reviewer', 'new.reviewer@example.com', 'Asha Sample')
    sent = watch(page)
    page.get_by_text('Still missing').wait_for()
    check(not page.get_by_role('button', name='Verify', exact=True).count(), 'The mobile number has a Verify button while codes are switched off.')
    w.step('empty verification form', 'expert')
    fill(w, 'expert', 1, 'Asha Sample')
    identity = page.get_by_role('group', name='Proof of identity')
    number = identity.get_by_label('Aadhaar number, all 12 digits')
    number.fill('234567890123')
    identity.get_by_text('This number has a typing mistake.').wait_for()
    number.fill(FULL.replace(' ', ''))
    check(number.input_value() == FULL, 'The person does not see all twelve digits.')
    w.pick('expert', identity.get_by_role('button', name='Upload Proof of identity'), 'aadhaar.png', card('AADHAAR', 'Asha Sample', '03/02/1990', '', FULL), 'image/png')
    photo = page.get_by_test_id('mask-photo')
    photo.wait_for()
    use = page.get_by_role('button', name='Use this photo')
    check(use.is_disabled(), 'The photo can be sent with all digits.')
    area = photo.bounding_box()
    at = lambda x, y: (area['x'] + x * area['width'], area['y'] + y * area['height'])
    page.mouse.move(*at(.08, .69))
    page.mouse.down()
    page.mouse.move(*at(.2, .75))
    page.mouse.move(*at(.295, .8))
    page.mouse.up()
    w.step('first eight digits covered', 'expert', full=False)
    use.click()
    w.settle('expert')
    identity.get_by_text('XXXX XXXX 0124').wait_for()
    upload(w, 'expert', 'LEED AP certificate', 'leed.pdf', pdf('LEED AP'), numbers=(('Certificate number', 'LEED-77'), ('Valid until', '2090-01-01')))
    declare(w, 'expert')
    w.step('complete verification form', 'expert')
    w.press('expert', 'Send for verification')
    page.get_by_text('Your details are being checked.').wait_for()
    w.step('under review', 'expert')
    digits = FULL.replace(' ', '').encode()
    check(sent and not [url for url, raw in sent if digits in raw or FULL.encode() in raw], 'The full Aadhaar number left the browser.')

    desk = w.enter('manage')
    w.go('manage', '/admin/certification/verifications')
    check(not desk.get_by_role('button', name='Form fields').count(), 'A delegated administrator can change the form.')
    w.step('people waiting for a check', 'manage')
    w.press('manage', 'Check Asha Sample', role='link')
    part = desk.get_by_role('region', name='Proof of identity')
    part.locator('img').wait_for()
    check('XXXX XXXX 0124' in part.inner_text() and FULL not in desk.content(), 'The administrator does not see exactly the last four digits.')
    for picture in desk.locator('.kyc-zoom').all():
        picture.scroll_into_view_if_needed()
    w.settle('manage')
    w.step('values beside the documents', 'manage')
    w.press('manage', 'Show full numbers')
    desk.get_by_text('123456781').first.wait_for()
    for label in ('Proof of identity', 'Class 10 marksheet or certificate', 'Class 12 or diploma marksheet or certificate', 'Graduation degree or certificate', 'LEED AP certificate'):
        w.press('manage', f'Correct: {label}')
    w.press('manage', 'Ask again for PAN card')  # The helper of the journeys answers the question.
    desk.get_by_text('New copy needed: Checked by the desk').wait_for()
    check(desk.get_by_role('button', name='Approve').is_disabled(), 'A person with a wrong document can be approved.')
    w.press('manage', 'Ask for changes')
    w.step('asking for one new copy', 'manage', full=False)
    w.tap('manage', 'decide')

    page.set_viewport_size(PHONE)
    w.go('expert', '/reviewer/account')
    w.step('request on a phone', 'expert')
    w.go('expert', '/reviewer/kyc')
    w.step('only one document is open on a phone', 'expert')
    check(not page.get_by_role('button', name='Replace Proof of identity').count(), 'An accepted document can be changed.')
    upload(w, 'expert', 'PAN card', 'pan new.png', card('PAN CARD', 'Asha Sample', 'ABCPE1231F', 'clear copy'), 'image/png')
    declare(w, 'expert')
    w.press('expert', 'Send for verification')
    page.get_by_text('Your details are being checked.').wait_for()

    desk.set_viewport_size(PHONE)
    w.go('manage', '/admin/certification/verifications')
    w.press('manage', 'Check Asha Sample', role='link')
    w.press('manage', 'Correct: PAN card')
    w.step('check on a phone', 'manage')
    w.press('manage', 'Approve')
    w.tap('manage', 'decide')
    desk.get_by_text('Approved', exact=True).first.wait_for()
    w.go('expert', '/reviewer/kyc')
    page.get_by_text('Your identity and documents are verified.').wait_for()
    w.step('verified on a phone', 'expert')


def role_change(w):
    w.pair.borrowed = False
    page = register(w, 'expert', 'auditor', 'new.auditor@example.com', 'Ravi Sample')
    w.press('expert', 'Ask for a role change', role='link')
    w.step('empty request', 'expert')
    page.get_by_label('Why is the present role wrong?', exact=False).fill('I review green buildings and chose the wrong role by mistake.')
    page.get_by_label('Experience in years', exact=False).fill('6')
    page.get_by_label('Commercial').check()
    page.get_by_label('IGBC').check()
    w.pick('expert', page.get_by_role('button', name='Attach a document'), 'letter.pdf', pdf('Letter of the employer'))
    w.settle('expert')
    page.get_by_role('link', name='letter.pdf').wait_for()
    w.step('request with a document', 'expert')
    w.press('expert', 'Send request')
    page.get_by_role('button', name='Send request').wait_for(state='detached')
    w.step('request sent', 'expert')

    desk, root = w.enter('manage'), w.enter('root')
    for actor, screen in (('manage', desk), ('root', root)):
        w.go(actor, '/admin/certification/verifications?tab=roles')
        w.press(actor, 'Open the request of Ravi Sample')
        box = screen.get_by_role('dialog', name='Role change')
        box.locator('.kyc-zoom img').wait_for()
        if actor == 'manage':
            check(not box.get_by_role('button', name='Approve the change').count(), 'A delegated administrator can decide.')
            box.get_by_label('Your advice for the Super Admin').fill('The letter fits.')
            w.step('first check', actor, full=False)
            w.press(actor, 'Recommend', box)
        else:
            box.get_by_text('The letter fits.').first.wait_for()
            w.press(actor, 'Approve the change', box)
            w.step('decision of the Super Admin', actor, full=False)

    page.set_viewport_size(PHONE)
    w.go('expert', '/auditor/role-change')
    finish = page.get_by_role('button', name='Agree and change my role to Reviewer')
    check(finish.is_disabled(), 'The role changes without the agreement.')
    page.get_by_label('I have read this and I agree.').check()
    w.step('declaration on a phone', 'expert')
    finish.click()
    done = page.get_by_role('dialog', name='Your role has changed')
    done.get_by_text(re.compile(r'REV-\d{6}')).wait_for()
    w.step('role changed', 'expert', full=False)
    done.get_by_role('button', name='Sign in again').last.click()
    page.wait_for_url('**/portal/login')
    page.set_viewport_size(dict(width=1366, height=900))
    w.enter('expert', 'new.auditor@example.com', CHOSEN)
    w.go('expert', '/reviewer/kyc')
    page.get_by_text('Reviewer account').first.wait_for()
    check(page.get_by_role('group', name='Proof of identity').count() == 1, 'The form of the new role is missing.')
    w.step('verification for the new role', 'expert')
    w.go('root', '/admin/certification/verifications?tab=roles')
    w.press('root', 'Open the request of Ravi Sample')
    root.get_by_role('dialog', name='Role change').get_by_text('Agreed by the applicant').wait_for()
    w.step('complete history for the Super Admin', 'root', full=False)


if __name__ == '__main__':
    sys.exit(run({'reviewer verification': verification, 'role change': role_change}, 'REACT_APP_PROFESSIONAL_KYC'))
