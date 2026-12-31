"""Live mode against the synthetic provider on loopback: settings, checkout, refund, professional plans and payouts. No money can move."""
import projects
from gateway import KEYS
from people import ago


def live(w):
    """The super administrator turns payments on in the settings page."""
    # The seeded history has one open checkout. Java does not change the keys while one is open.
    w.set('payment_orders', {'id': 'order-2'}, {'$set': {'status': 'cancelled'}})
    page = w.enter('root')
    w.go('root', '/admin/certification/billing')
    page.get_by_role('radio', name='Live Mode').check()
    keys = KEYS[w.n]
    for label, name in (('Live Key ID', 'key_id'), ('Key secret', 'key_secret'), ('Webhook secret', 'payment_webhook_secret')):
        page.get_by_label(label).fill(keys[name])
    page.get_by_label('I confirm that Live Mode').check()
    w.press('root', 'Save payment settings')
    return page


def prices(w):
    page = w.pages['root']
    page.get_by_label('Standard review (₹)').first.fill('5000')
    page.get_by_label('Expert assistance (₹)').first.fill('9000')
    page.get_by_label('Auditor earning per audit (₹)').fill('500')
    w.press('root', 'Save pricing')


def checkout(w):
    live(w)
    w.step('live mode saved', 'root')
    prices(w)
    w.step('prices saved', 'root')
    w.enter('manage')
    w.go('manage', '/admin/certification/billing')
    w.step('delegated administrator reads the settings', 'manage')
    page = w.enter('client')
    projects.create(w, 'Paid Tower')
    projects.fill(w)
    w.tap('client', 'overview-submit-btn')
    w.step('payment required', 'client')
    panel = page.get_by_role('dialog')
    w.press('client', 'Cancel', panel)
    w.step('payment not started', 'client')

    def pay(result):
        w.pay = result
        w.tap('client', 'overview-submit-btn')
        w.press('client', 'Pay via Razorpay', panel)
    pay('close')
    w.step('payment window closed', 'client')
    pay('fail')
    w.step('payment declined', 'client')
    w.go('client', '/portal/invoices')
    page.locator('details summary').first.click()
    w.step('open payment in the history', 'client')
    w.go('client', '/portal/projects/{project}')
    pay('capture')
    w.step('paid and submitted', 'client')
    w.go('client', '/portal/invoices')
    w.step('receipt in the list', 'client')
    with page.expect_download() as file:
        page.locator('[data-testid="portal-invoices"] button').first.click()
    w.settle('client')
    assert file.value.suggested_filename.endswith('.pdf')
    w.step('receipt downloaded', 'client')
    w.go('root', '/admin/certification/billing')
    w.step('payment in the finance report', 'root')
    refund(w)


def refund(w):
    """The provider reports refunds. The application has no refund button."""
    w.together(lambda: [w.pair.flow.vars[n].update(payment=w.pair.paid[n]['id'], amount=w.pair.paid[n]['amount']) for n in (0, 1)])
    total = w.vars['amount']
    part = dict(id='rfnd_PART', payment_id='$payment', amount=100000, currency='INR', status='processed')
    w.webhook('refund.processed', refund=part)
    w.go('client', '/portal/invoices')
    w.step('client after a partial refund', 'client')
    w.go('root', '/admin/certification/billing')
    w.step('finance report after a partial refund', 'root')
    w.webhook('refund.processed', refund=part)
    w.go('root', '/admin/certification/billing')
    w.step('the same refund again changes nothing', 'root')
    w.webhook('refund.processed', refund=dict(part, id='rfnd_REST', amount=total - 100000))
    w.go('client', '/portal/invoices')
    w.step('client after the full refund', 'client')
    w.go('client', '/portal/projects/{project}')
    w.step('project after the full refund', 'client')
    w.go('root', '/admin/certification/billing')
    w.step('finance report after the full refund', 'root')


def plans(w):
    live(w)
    for actor, role in (('auditor', 'auditor'), ('reviewer', 'reviewer')):
        uid = w.ident('user', role, 1)
        w.set('users', {'id': uid}, {'$set': {'requires_subscription': True, 'complimentary': False}})
        page = w.enter(actor)
        w.go(actor, f'/{role}/account')
        w.step(f'{role} without a plan', actor)
        w.pay = 'close'
        w.press(actor, 'Activate plan')
        w.step(f'{role} plan payment closed', actor)
        w.pay = 'capture'
        w.press(actor, 'Activate plan')
        w.step(f'{role} plan active', actor)
        w.press(actor, 'Extend plan')
        w.step(f'{role} plan extended', actor)
        w.go(actor, f'/{role}/invoices')
        w.step(f'{role} plan receipts', actor)
        w.set('users', {'id': uid}, {'$set': {'subscription.ends_at': ago(60)}})
        w.go(actor, f'/{role}/account')
        w.step(f'{role} plan expired', actor)
        assert page


def payouts(w):
    page, reviewer = live(w), w.ident('user', 'reviewer', 1)
    # The seeded earnings belong to projects that are still open, so no payout can include them.
    w.set('reviewer_earnings', {'reviewer_id': reviewer}, {'$set': {'status': 'cancelled'}})
    for n in (1, 2):
        w.put('certification_projects', dict(id=f'done-{n}', client_id=w.ident('user', 'client', 1), reviewer_id=reviewer, status='certified', name=f'Done {n}',
                                             assignment_version=0, forwarded_by=reviewer))
        w.put('reviewer_earnings', dict(id=f'done-earning-{n}', project_id=f'done-{n}', project_name=f'Done {n}', status='pending', currency='INR', payment_mode='live',
                                        professional_role='reviewer', reviewer_id=reviewer, assignment_version=0, base_paise=29900, gst_rate=18, gst_paise=5382,
                                        gross_paise=35282, kind='project_review', created_at=f'2026-12-0{n}T00:00:00+00:00'))
    person = w.enter('reviewer')
    w.go('reviewer', '/reviewer/account')
    w.write('reviewer', Account_holder_name='Synthetic Holder', Bank_account_number='1234567890', Confirm_account_number='999', IFSC='abcd0123456', PAN='abcde1234f')
    w.press('reviewer', 'Save payout details')
    w.step('account numbers differ', 'reviewer')
    person.get_by_label('Confirm account number').fill('1234567890')
    w.press('reviewer', 'Save payout details')
    w.step('payout account saved', 'reviewer')
    w.go('root', '/admin/certification/billing')
    w.step('pending earnings', 'root')
    row = page.locator('div.border-b').filter(has_text='Done 1')
    w.press('root', 'Review earning', row)
    dialog = page.get_by_role('dialog')
    dialog.get_by_label('Base earning').fill('200')
    dialog.get_by_label('Reason for adjustment').fill('Partial scope')
    w.step('adjusted earning', 'root', full=False)
    w.press('root', 'Approve earning', dialog)
    w.step('earning approved', 'root')
    w.press('root', 'Review earning', page.locator('div.border-b').filter(has_text='Done 2'))
    w.press('root', 'Approve earning', dialog)
    w.press('root', 'Create payout', page.get_by_role('row').filter(has_text='Nandita').filter(has=page.get_by_role('button', name='Create payout')).first)
    w.step('confirm payout', 'root', full=False)
    w.press('root', 'Create payout', dialog)
    w.step('payout created', 'root')
    w.go('reviewer', '/reviewer/account')
    w.step('reviewer sees the transfer', 'reviewer')
    w.press('root', 'Mark paid')
    dialog.get_by_role('textbox').fill('UTR-0001')
    w.press('root', 'Confirm payment', dialog)
    w.step('payout recorded', 'root')
    w.go('reviewer', '/reviewer/account')
    w.step('reviewer is paid', 'reviewer')
    w.enter('blocked')
    w.go('blocked', '/admin/certification/billing')
    w.step('administrator without payout rights', 'blocked')


PLAN = {'payment and refund': (checkout, {}), 'professional plans': (plans, {}), 'payouts': (payouts, {})}
