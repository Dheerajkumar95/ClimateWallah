"""Payment, plan and payout flows against the loopback provider. No scenario can reach a real gateway."""
import json

from flow import Flow
from gateway import KEYS, PAYOUT_SECRET, sign

SETTINGS = '/api/admin/portal/payment-settings'


def event(kind, secret=None, **entities):
    """A provider callback, signed over the exact bytes."""
    def raw(saved, n):
        fill = lambda v: saved.get(v[1:], v) if isinstance(v, str) and v[:1] == '$' else v
        payload = {name: dict(entity={k: fill(v) for k, v in entity.items()}) for name, entity in entities.items()}
        data = json.dumps(dict(event=kind, payload=payload)).encode()
        return data, {'X-Razorpay-Signature': sign(secret or KEYS[n]['payment_webhook_secret'], data)}
    return raw


def paid_mode(f):
    save = lambda **extra: lambda saved, n: (json.dumps({**KEYS[n], 'mode': 'live', 'revision': 0, 'confirm_live': True, **extra}).encode(), {})
    s = f.step
    s('settings', 'GET', SETTINGS, 'root', save={'revision': 'revision'})
    s('settings of a viewer', 'GET', SETTINGS, 'view')
    s('settings with blocked action', 'GET', SETTINGS, 'blocked')
    s('test connection without keys', 'POST', SETTINGS + '/test-razorpay', 'root', expect=400)
    s('stale settings', 'PUT', SETTINGS, 'root', raw=save(revision=9), expect=409)
    s('live without confirmation', 'PUT', SETTINGS, 'root', raw=save(confirm_live=False), expect=400)
    s('live without a webhook secret', 'PUT', SETTINGS, 'root', raw=save(payment_webhook_secret=''), expect=400)
    s('wrong key prefix', 'PUT', SETTINGS, 'root', raw=save(key_id='rzp_other_1234567890'), expect=400)
    s('unknown field', 'PUT', SETTINGS, 'root', raw=save(surprise=1), expect=422)
    f.stack.gateway.down = True
    s('provider refuses the keys', 'PUT', SETTINGS, 'root', raw=save(), expect=502)
    f.stack.gateway.down = False
    s('blocked administrator', 'PUT', SETTINGS, 'blocked', raw=save(), expect=403)
    s('client reads settings', 'GET', SETTINGS, 'client', expect=403)
    s('checkout state before', 'GET', '/api/payments/methods')
    # The seeded history uses synthetic orders. An open checkout must be settled before the keys can change in Java.
    f.set('payment_orders', dict(id='order-2'), {'$set': dict(status='cancelled')})
    s('live mode', 'PUT', SETTINGS, 'root', raw=save())
    s('settings after', 'GET', SETTINGS, 'manage')
    s('checkout state after', 'GET', '/api/payments/methods')
    s('test connection', 'POST', SETTINGS + '/test-razorpay', 'manage')
    s('test connection by viewer', 'POST', SETTINGS + '/test-razorpay', 'view', expect=403)
    s('mode through prices', 'PUT', '/api/admin/portal/billing-settings', 'root', dict(paid_mode=False), expect=400)
    s('prices', 'PUT', '/api/admin/portal/billing-settings', 'root', dict(energy_standard_paise=500000, energy_expert_paise=900000,
      auditor_monthly_plan_paise=49900, reviewer_monthly_plan_paise=29900, reviewer_project_earning_paise=29900, auditor_project_earning_paise=50000,
      reviewer_monthly_limit=5, auditor_monthly_limit=5, gst_rate=18,
      area_tiers=[dict(id='small', label='Small', max_sqft=50000, base_paise=1000000, expert_paise=1500000),
                  dict(id='large', label='Large', max_sqft=100000000, base_paise=3000000, expert_paise=4500000)]))


def verify(case, f, path, actor, order, payment, expect=200, secret=None):
    def raw(saved, n):
        body = dict(razorpay_order_id=saved[order], razorpay_payment_id=payment,
                    razorpay_signature=sign(secret or KEYS[n]['key_secret'], f'{saved[order]}|{payment}'))
        return json.dumps(body).encode(), {}
    return f.step(case, 'POST', path, actor, raw=raw, expect=expect)


def money(stack, results):
    f = Flow(stack, results, 'money')
    s, ident, pay = f.step, stack.info['ident'], stack.gateway.payments
    paid_mode(f)
    # --- certification review fee
    code = s('types', 'GET', '/api/public/certification-types')[0].data[0]['code']
    s('project', 'POST', '/api/client/projects', 'client', dict(certification_type=code, name='Paid project', project_type='Commercial', location={'city': 'Pune'}, building_info=dict(
        built_up_area='1000', built_up_unit='sq.m')), save={'project': 'id'})
    order, quote = '/api/client/projects/{project}/payment-order', '/api/client/projects/{project}/review-quote'
    s('quote', 'GET', quote, 'client', save={'due': 'total_paise'})
    s('quote for another client', 'GET', quote, 'other', expect=404)
    s('order before evidence', 'POST', order, 'client', dict(expected_paise='$due'), expect=409)
    f.set('certification_projects', dict(id='{project}'), {'$set': dict(status='changes_requested', reviewer_id=ident('user', 'reviewer', 1))})
    s('wrong amount', 'POST', order, 'client', dict(expected_paise=1), expect=409)
    s('missing amount', 'POST', order, 'client', {}, expect=409)
    s('other method', 'POST', order, 'client', dict(expected_paise='$due', method='cash'), expect=422)
    s('order of another client', 'POST', order, 'other', dict(expected_paise='$due'), expect=404)
    s('order by reviewer', 'POST', order, 'reviewer', dict(expected_paise='$due'), expect=403)
    saved = dict(order='order_id', local='internal_id')
    s('order', 'POST', order, 'client', dict(expected_paise='$due'), save=saved)
    s('same order again', 'POST', order, 'client', dict(expected_paise='$due'))
    s('history', 'GET', '/api/client/payment-history', 'client')
    state = '/api/payments/orders/{local}/status'
    s('order state', 'GET', state, 'client')
    s('order state for another client', 'GET', state, 'other', expect=404)
    total = f.vars[0]['due']
    entity = dict(currency='INR', status='captured', order_id='$order', amount=total)
    s('unsigned callback', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', 'wrong', payment=dict(entity, id='pay_A')), expect=400)
    s('failed payment', 'POST', '/api/webhooks/razorpay', raw=event('payment.failed', payment=dict(entity, id='pay_A', status='failed')))
    s('state after failure', 'GET', state, 'client')
    s('captured with another amount', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_A', amount=1)), expect=409)
    s('captured in another currency', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_A', currency='USD')), expect=409)
    s('unknown order', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_A', order_id='order_none')))
    verify('verify with a wrong signature', f, '/api/payments/verify', 'client', 'order', 'pay_missing', 400, 'wrong')
    verify('verify an unknown payment', f, '/api/payments/verify', 'client', 'order', 'pay_missing', 502)
    verify('verify for another client', f, '/api/payments/verify', 'other', 'order', 'pay_missing', 404)
    s('captured', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_CERT')))
    s('captured again', 'POST', '/api/webhooks/razorpay', raw=event('order.paid', payment=dict(entity, id='pay_CERT')))
    s('state after capture', 'GET', state, 'client')
    s('project after capture', 'GET', '/api/client/projects/{project}', 'client')
    s('order after capture', 'POST', order, 'client', dict(expected_paise='$due'), expect=409)
    s('invoices', 'GET', '/api/client/invoices', 'client')
    s('invoice file', 'GET', '/api/client/invoices/{local}/pdf', 'client')
    s('invoice of another client', 'GET', '/api/client/invoices/{local}/pdf', 'other', expect=404)
    refund = dict(id='rfnd_ONE', payment_id='pay_CERT', amount=1000, currency='INR', status='processed')
    s('refund', 'POST', '/api/webhooks/razorpay', raw=event('refund.processed', refund=refund))
    s('refund again', 'POST', '/api/webhooks/razorpay', raw=event('refund.processed', refund=refund))
    s('same refund with another amount', 'POST', '/api/webhooks/razorpay', raw=event('refund.processed', refund=dict(refund, amount=2)), expect=409)
    s('refund above the balance', 'POST', '/api/webhooks/razorpay', raw=event('refund.processed', refund=dict(refund, id='rfnd_BIG', amount=total)), expect=409)
    s('refund in another currency', 'POST', '/api/webhooks/razorpay', raw=event('refund.processed', refund=dict(refund, id='rfnd_USD', currency='USD')), expect=400)
    s('remaining refund', 'POST', '/api/webhooks/razorpay', raw=event('refund.processed', refund=dict(refund, id='rfnd_TWO', amount=total - 1000)))
    s('invoices after refund', 'GET', '/api/client/invoices', 'client')
    # --- expert assistance
    s('expert project', 'POST', '/api/client/projects', 'client', dict(certification_type=code, name='Expert project', project_type='Commercial', location={'city': 'Pune'}, building_info=dict(
        built_up_area='90000', built_up_unit='sq.ft')), save={'expert': 'id'})
    s('expert order with wrong price', 'POST', '/api/client/projects/{expert}/payment-order', 'client', dict(service='expert', expected_paise=1), expect=409)
    s('unknown service', 'POST', '/api/client/projects/{expert}/payment-order', 'client', dict(service='premium', expected_paise=1), expect=422)
    s('expert order', 'POST', '/api/client/projects/{expert}/payment-order', 'client', dict(service='expert', expected_paise=5310000),
      save=dict(order2='order_id', local2='internal_id'))
    # --- energy expert assistance
    s('energy draft', 'POST', '/api/energy/drafts', 'client', {}, save={'audit': 'id'})
    s('energy order before the form is ready', 'POST', '/api/client/audits/{audit}/payment-order', 'client', dict(expected_paise=590000), expect=400)
    s('energy expert order', 'POST', '/api/client/audits/{audit}/payment-order', 'client', dict(service='expert', expected_paise=1062000),
      save=dict(order3='order_id', local3='internal_id'))
    for n in (0, 1):
        pay[n, 'pay_ENERGY'] = dict(id='pay_ENERGY', order_id=f.vars[n]['order3'], currency='INR', amount=1062000, status='authorized')

    def confirm(case, expect):
        def raw(saved, n):
            payment = 'pay_ENERGY'
            return json.dumps(dict(razorpay_order_id=saved['order3'], razorpay_payment_id=payment,
                                   razorpay_signature=sign(KEYS[n]['key_secret'], f"{saved['order3']}|{payment}"))).encode(), {}
        s(case, 'POST', '/api/payments/verify', 'client', raw=raw, expect=expect)
    confirm('verify before capture', 409)
    for n in (0, 1):
        pay[n, 'pay_ENERGY']['status'] = 'captured'
    confirm('verify after capture', 200)
    confirm('verify again', 200)
    s('audit after payment', 'GET', '/api/energy/audits/{audit}', 'client')
    s('invoices of the client', 'GET', '/api/client/invoices', 'client')
    # --- professional plans
    s('auditor plan', 'GET', '/api/professional/plan', 'auditor')
    s('reviewer plan', 'GET', '/api/professional/plan', 'reviewer')
    s('reviewer quote', 'GET', '/api/reviewer/plan-quote', 'reviewer')
    s('auditor quote', 'GET', '/api/reviewer/plan-quote', 'auditor')
    plan = dict(expected_paise=58882, expected_days=30, expected_limit=5, previous_order=None)
    s('plan order with old terms', 'POST', '/api/professional/auditor-order', 'auditor', dict(plan, expected_days=31), expect=409)
    s('plan order of a complimentary reviewer', 'POST', '/api/reviewer/plan-order', 'reviewer', dict(plan, expected_paise=35282), expect=409)
    s('plan order', 'POST', '/api/professional/auditor-order', 'auditor', plan, save=dict(order4='order_id', local4='internal_id'))
    s('plan state', 'GET', '/api/reviewer/payments/orders/{local4}/status', 'auditor')
    s('plan captured', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_PLAN', order_id='$order4', amount=58882)))
    s('plan captured again', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_PLAN', order_id='$order4', amount=58882)))
    s('plan after payment', 'GET', '/api/professional/plan', 'auditor')
    s('plan invoices', 'GET', '/api/reviewer/invoices', 'auditor')
    s('plan invoice file', 'GET', '/api/reviewer/invoices/{local4}/pdf', 'auditor')
    s('renewal without the previous order', 'POST', '/api/professional/auditor-order', 'auditor', plan, expect=409)
    s('renewal', 'POST', '/api/professional/auditor-order', 'auditor', dict(plan, previous_order='$order4'), save=dict(order5='order_id'))
    s('renewal captured', 'POST', '/api/webhooks/razorpay', raw=event('payment.captured', payment=dict(entity, id='pay_NEXT', order_id='$order5', amount=58882)))
    s('plan after renewal', 'GET', '/api/professional/plan', 'auditor')
    f.set('users', dict(id=ident('user', 'reviewer', 1)), {'$set': dict(requires_subscription=True)})
    s('reviewer without a plan', 'GET', '/api/professional/plan', 'reviewer')
    s('reviewer account without a plan', 'GET', '/api/reviewer/account', 'reviewer')
    mine = dict(plan, expected_paise=35282)
    s('reviewer plan order with an old price', 'POST', '/api/reviewer/plan-order', 'reviewer', plan, expect=409)
    s('reviewer plan order of an auditor', 'POST', '/api/reviewer/plan-order', 'auditor', mine, expect=403)
    s('reviewer plan order', 'POST', '/api/reviewer/plan-order', 'reviewer', mine, save=dict(order6='order_id', local6='internal_id'))
    for side in range(2):
        pay[(side, 'pay_MINE')] = dict(pay[(side, 'pay_ENERGY')], id='pay_MINE', order_id=f.vars[side]['order6'], amount=35282)
    path = '/api/reviewer/payments/verify'
    verify('reviewer payment with a wrong signature', f, path, 'reviewer', 'order6', 'pay_MINE', 400, 'other')
    verify('reviewer payment of another account', f, path, 'auditor', 'order6', 'pay_MINE', 404)
    verify('reviewer payment', f, path, 'reviewer', 'order6', 'pay_MINE')
    verify('reviewer payment again', f, path, 'reviewer', 'order6', 'pay_MINE')
    s('reviewer plan after payment', 'GET', '/api/professional/plan', 'reviewer')
    f.set('users', dict(id=ident('user', 'reviewer', 1)), {'$set': dict(requires_subscription=False)})
    s('transactions', 'GET', '/api/admin/portal/transactions', 'root')
    report = '/api/admin/portal/billing-report'
    for case, query in dict(all='', role='?role=auditor', service='?service=energy', refunded='?state=refunded', text='?q=order_AA', page='?page=2').items():
        s('report ' + case, 'GET', report + query, 'view')
    s('report with a wrong range', 'GET', report + '?start=2026-05-02&end=2026-05-01', 'view', expect=422)
    s('balances', 'GET', report + '/balances', 'view')
    s('export', 'GET', report + '/export', 'manage')
    s('export by viewer', 'GET', report + '/export', 'view', expect=403)


def payouts(stack, results):
    f = Flow(stack, results, 'payouts')
    s, ident = f.step, stack.info['ident']
    reviewer = ident('user', 'reviewer', 1)
    profile = '/api/reviewer/payout-profile'
    bank = dict(account_holder_name='Synthetic Holder', account_number='1234567890', confirm_account_number='1234567890', ifsc='abcd0123456',
                pan='abcde1234f')
    base = '/api/admin/portal/payouts'
    f.set('marketplace_settings', dict(id='billing'), {'$set': dict(paid_mode=False)})
    s('approval while payments are off', 'POST', base + '/earnings/earning-1/approve', 'root', dict(base_paise=29900), expect=409)
    f.set('marketplace_settings', dict(id='billing'), {'$set': dict(paid_mode=True)})
    for case, change, code in (('short name', dict(account_holder_name='x'), 400), ('no destination', dict(account_number='', confirm_account_number='', ifsc=''), 400),
                               ('different account numbers', dict(confirm_account_number='1'), 400), ('short account', dict(account_number='12', confirm_account_number='12'), 400),
                               ('wrong ifsc', dict(ifsc='AB1'), 400), ('wrong pan', dict(pan='AB'), 400), ('wrong upi', dict(upi_id='x'), 400),
                               ('registration without number', dict(gst_registered=True), 400), ('wrong gstin', dict(gstin='12'), 400)):
        s(case, 'PUT', profile, 'reviewer', dict(bank, **change), expect=code)
    s('client profile', 'PUT', profile, 'client', bank, expect=403)
    s('bank profile', 'PUT', profile, 'reviewer', bank)
    s('upi profile', 'PUT', profile, 'reviewer', dict(account_holder_name='Synthetic Holder', upi_id='Sample.User@bank'))
    s('account', 'GET', '/api/reviewer/account', 'reviewer')
    approve = base + '/earnings/{0}/approve'
    s('viewer approves', 'POST', approve.format('earning-1'), 'view', dict(base_paise=29900), expect=403)
    s('blocked administrator approves', 'POST', approve.format('earning-1'), 'blocked', dict(base_paise=29900), expect=403)
    s('unfinished project', 'POST', approve.format('earning-1'), 'root', dict(base_paise=29900), expect=409)
    for n in (1, 2, 3):
        f.put('certification_projects', dict(id=f'done-{n}', client_id=ident('user', 'client', 1), reviewer_id=reviewer, status='certified',
                                             name=f'Done {n}', assignment_version=0, forwarded_by=reviewer))
        f.put('reviewer_earnings', dict(id=f'done-earning-{n}', project_id=f'done-{n}', project_name=f'Done {n}', status='pending', currency='INR',
                                        payment_mode='live', professional_role='reviewer', reviewer_id=reviewer, assignment_version=0,
                                        base_paise=29900, gst_rate=18, gst_paise=5382, gross_paise=35282, kind='project_review', created_at='2026-12-01T00:00:00+00:00'))
    s('zero amount', 'POST', approve.format('done-earning-1'), 'root', dict(base_paise=0), expect=422)
    s('changed amount without a reason', 'POST', approve.format('done-earning-1'), 'root', dict(base_paise=20000), expect=422)
    s('changed amount', 'POST', approve.format('done-earning-1'), 'root', dict(base_paise=20000, reason='Partial scope'))
    s('approved again', 'POST', approve.format('done-earning-1'), 'root', dict(base_paise=20000, reason='Partial scope'), expect=409)
    s('approved by delegated administrator', 'POST', approve.format('done-earning-2'), 'manage', dict(base_paise=29900))
    s('earnings', 'GET', '/api/admin/portal/earnings', 'view')
    f.set('certification_projects', dict(id='done-2'), {'$set': dict(assignment_version=2)})
    pay = dict(reviewer_id=reviewer, earning_ids=['done-earning-1', 'done-earning-2'], notes='December')
    s('assignment changed after approval', 'POST', base, 'root', pay, expect=409)
    f.set('certification_projects', dict(id='done-2'), {'$set': dict(assignment_version=0)})
    s('unknown professional', 'POST', base, 'root', dict(pay, reviewer_id='nobody'), expect=404)
    s('earning that is not approved', 'POST', base, 'root', dict(pay, earning_ids=['done-earning-3']), expect=409)
    s('part of the selection', 'POST', base, 'root', dict(pay, earning_ids=['done-earning-1', 'done-earning-3']), expect=409)
    s('viewer pays', 'POST', base, 'view', pay, expect=403)
    s('blocked administrator pays', 'POST', base, 'blocked', pay, expect=403)
    s('payout', 'POST', base, 'manage', pay, save={'payout': 'id'})
    s('same payout again', 'POST', base, 'manage', pay, expect=409)
    s('payouts', 'GET', base, 'view')
    s('account while processing', 'GET', '/api/reviewer/account', 'reviewer')
    mark = base + '/{payout}/mark-paid'
    s('short reference', 'POST', mark, 'root', dict(utr='12'), expect=422)
    s('viewer marks', 'POST', mark, 'view', dict(utr='UTR-0001'), expect=403)
    s('unknown payout', 'POST', base + '/none/mark-paid', 'root', dict(utr='UTR-0001'), expect=409)
    s('marked paid', 'POST', mark, 'root', dict(utr='utr-0001', notes='Bank transfer'))
    s('marked again', 'POST', mark, 'root', dict(utr='UTR-0001'))
    s('marked with another reference', 'POST', mark, 'root', dict(utr='UTR-0002'), expect=409)
    s('account after payout', 'GET', '/api/reviewer/account', 'reviewer')
    s('third earning', 'POST', approve.format('done-earning-3'), 'root', dict(base_paise=29900))
    s('next payout', 'POST', base, 'root', dict(reviewer_id=reviewer, earning_ids=[]), expect=409)
    s('next payout with a selection', 'POST', base, 'root', dict(reviewer_id=reviewer, earning_ids=['done-earning-3']), save={'payout2': 'id'})
    s('reference used twice', 'POST', base + '/{payout2}/mark-paid', 'root', dict(utr='UTR-0001'), expect=409)
    # --- provider callbacks for an automatic transfer
    f.put('payouts', dict(id='auto-1', reviewer_id=reviewer, earning_ids=['auto-earning'], amount_paise=1000, status='creating', provider='razorpayx',
                          created_at='2026-12-01T00:00:00+00:00', updated_at='2026-12-01T00:00:00+00:00'))
    f.put('reviewer_earnings', dict(id='auto-earning', project_id='done-9', project_name='Done 9', status='processing', payout_id='auto-1', reviewer_id=reviewer,
                                    currency='INR', payment_mode='live', base_paise=1000, gross_paise=1000, kind='project_review', created_at='2026-12-01T00:00:00+00:00'))
    hook, entity = '/api/webhooks/razorpayx', dict(id='pout_1', reference_id='auto-1', amount=1000, currency='INR', status='queued')
    send = lambda case, expect=200, secret=PAYOUT_SECRET, **extra: s(case, 'POST', hook, raw=event('payout.updated', secret, payout=dict(entity, **extra)), expect=expect)
    send('unsigned transfer event', 400, 'wrong')
    send('queued')
    send('event with another amount', 409, amount=5)
    send('unknown state', 409, status='strange')
    send('unknown payout event', reference_id='none')
    send('processed', status='processed', utr='UTR-9')
    send('processed again', status='processed', utr='UTR-9')
    send('late queued event')
    send('reversed', status='reversed')
    send('processed after reversal', status='processed')
    s('account after reversal', 'GET', '/api/reviewer/account', 'reviewer')
    s('notices', 'GET', '/api/reviewer/notifications', 'reviewer')


SCENARIOS = [money, payouts]
