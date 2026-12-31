"""Energy audit flows."""
from datetime import datetime, timedelta, timezone

from flow import Flow
from scenarios import pdf, png

FORM = 'form-schema'
PROJECT = {'D6': 'Contract Energy Tower', 'D7': 'Synthetic Owner', 'D8': 'Test address', 'D9': 'Office', 'D15': 'Bengaluru',
           'D39': 1200, 'D42': 1000}


def later(days):
    return (datetime.now(timezone.utc) + timedelta(days=days)).replace(microsecond=0).isoformat()


def bill(month, **extra):
    return dict(month=month, provider='BESCOM', account='A-100', meter='M-1', tariff='HT-2A', contract_demand=2000,
                recorded_demand=800, demand_unit='kVA', kwh=1000, payable=5000, **extra)


def energy(stack, results):
    f = Flow(stack, results, 'energy')
    s, ident = f.step, stack.info['ident']
    auditor, second = ident('user', 'auditor', 1), ident('user', 'auditor', 2)
    s('building name too short', 'POST', '/api/energy/buildings', 'client', dict(name='x', city='Pune'), expect=422)
    s('building', 'POST', '/api/energy/buildings', 'client', dict(name='Contract Building', city='Pune', area=1200), save={'building': 'id'})
    s('buildings', 'GET', '/api/energy/buildings', 'client')
    s('reviewer cannot start', 'POST', '/api/energy/drafts', 'reviewer', {}, expect=403)
    s('unknown field', 'POST', '/api/energy/drafts', 'client', dict(surprise=1), expect=422)
    s('draft', 'POST', '/api/energy/drafts', 'client', {}, save={'id': 'id'})
    base = '/api/energy/audits/{id}'
    s('empty form', 'GET', base + '/form', 'client')
    s('pdf before analysis', 'GET', base + '/analysis/pdf', 'client', expect=409)
    s('report before analysis', 'GET', base + '/report', 'client', expect=409)
    s('submit too early', 'POST', base + '/submit', 'client', expect=400)
    form = base + '/form/'
    s('negative area', 'PUT', form + '1_Project_Site', 'client', dict(revision=0, cells={'D6': 'Draft', 'D39': -1}), expect=400)
    s('unknown section', 'PUT', form + 'nope', 'client', dict(revision=0, cells={}), expect=404)
    s('project section', 'PUT', form + '1_Project_Site', 'client', dict(revision=0, cells=PROJECT, start='2025-01', complete=True, current_section='2_Operations'))
    s('stale section', 'PUT', form + '1_Project_Site', 'client', dict(revision=0, cells=PROJECT), expect=409)
    s('form resumes', 'GET', base + '/form', 'client')
    s('other client reads', 'GET', base, 'other', expect=404)
    s('other client edits', 'PUT', form + '1_Project_Site', 'other', dict(revision=1, cells=PROJECT), expect=404)
    s('administrator edits', 'PUT', form + '1_Project_Site', 'root', dict(revision=1, cells=PROJECT), expect=403)
    s('assign before authorization', 'POST', base + '/assign', 'manage', dict(auditor_id=auditor), expect=409)
    schema = s('form schema', 'GET', '/api/energy/form-schema', 'client')[0].data
    work = base + '/draft-work'
    s('expert without confirmation', 'PUT', work, 'client', dict(action='request_expert'), expect=422)
    s('expert request', 'PUT', work, 'client', dict(action='request_expert', confirmed=True, note='Prepare all sections'))
    s('expert request twice', 'PUT', work, 'client', dict(action='request_expert', confirmed=True, note='Prepare all sections'), expect=409)
    s('submit while waiting', 'POST', base + '/submit', 'client', expect=409)
    s('delegated without permission assigns', 'POST', base + '/assign', 'none', dict(auditor_id=auditor), expect=403)
    s('blocked action assigns', 'POST', base + '/assign', 'blocked', dict(auditor_id=auditor), expect=403)
    s('unknown auditor', 'POST', base + '/assign', 'manage', dict(auditor_id='nobody'), expect=400)
    s('assign', 'POST', base + '/assign', 'manage', dict(auditor_id=auditor, instructions='Prepare the draft'))
    s('auditor sees draft', 'GET', base, 'auditor')
    s('auditor starts review of draft', 'POST', base + '/review/start', 'auditor', expect=409)
    s('auditor submits without permission', 'POST', base + '/submit', 'auditor', expect=403)
    s('auditor asks for details', 'PUT', work, 'auditor', dict(action='awaiting_information', note='Confirm the address'))
    s('draft state', 'GET', work, 'client')
    s('empty reply', 'PUT', work, 'client', dict(action='reply', note='  '), expect=422)
    s('reply', 'PUT', work, 'client', dict(action='reply', note='Address confirmed'))
    s('allow submission', 'PUT', work, 'client', dict(action='allow_submit', assignment_version=1))
    s('in progress', 'PUT', work, 'auditor', dict(action='in_progress'))
    revision = 1
    for section in schema['sections'][1:-1]:
        body = dict(revision=revision, cells={}, complete=True)
        if section['id'] == '2_Operations':
            body['cells'] = {'D6': 5, 'D7': '09:00-18:00', 'D16': 100, 'D17': 80}
        elif section['id'] == '12_Document_Checklist':
            body['cells'] = {cell: 'Pending' for cell, field in section['cells'].items() if field.get('required')}
        else:
            body.update(not_applicable=True, notes='The synthetic building does not have this system.')
        s('complete section', 'PUT', form + section['id'], 'client', body)
        revision += 1
    s('bills section too early', 'PUT', form + '11_Energy_Bills', 'client', dict(revision=revision, cells={}, complete=True), expect=409)
    upload = lambda month, raw=None, name='bill.pdf': dict(body=dict(month=month, consent='false'), files={'file': (name, raw or pdf('Utility ' + month), 'application/pdf')})
    s('bill outside the period', 'POST', base + '/bills', 'client', **upload('2023-01'), expect=400)
    s('bill that is not a pdf', 'POST', base + '/bills', 'client', **upload('2025-01', b'text'), expect=400)
    for n in range(1, 13):
        month = f'2025-{n:02d}'
        s('bill upload', 'POST', base + '/bills', 'client', **upload(month), save={'bill': 'id', 'sha': 'sha256'})
        if n == 1:
            s('duplicate bill', 'POST', base + '/bills', 'client', **upload(month), expect=409)
            s('confirm without hash', 'PUT', base + '/bills/{bill}', 'client', dict(data=bill(month)), expect=409)
            s('confirm without energy', 'PUT', base + '/bills/{bill}', 'client', dict(data=dict(month=month, provider='BESCOM'), sha256='{sha}', revision=0), expect=400)
            s('confirm with wrong month', 'PUT', base + '/bills/{bill}', 'client', dict(data=bill('2025-02'), sha256='{sha}', revision=0), expect=400)
            s('bill file', 'GET', base + '/bills/{bill}/file', 'client')
            s('bill file as other client', 'GET', base + '/bills/{bill}/file', 'other', expect=404)
        s('confirm bill', 'PUT', base + '/bills/{bill}', 'client', dict(data=bill(month), sha256='{sha}', revision=0))
        if n == 1:
            s('stale confirmation', 'PUT', base + '/bills/{bill}', 'client', dict(data=bill(month), sha256='{sha}', revision=0), expect=409)
    s('period locked by bills', 'PUT', form + '1_Project_Site', 'client', dict(revision=revision, cells=PROJECT, start='2024-01'), expect=409)
    s('bills section', 'PUT', form + '11_Energy_Bills', 'client', dict(revision=revision, cells={}, complete=True))
    revision += 1
    s('document', 'POST', base + '/documents', 'client', dict(label='Floor plan'), files={'file': ('drawing.pdf', pdf('Drawing'), 'application/pdf')}, save={'doc': 'id'})
    s('documents', 'GET', base + '/documents', 'client')
    s('document file', 'GET', base + '/documents/{doc}/file', 'client')
    s('document as other client', 'GET', base + '/documents/{doc}/file', 'other', expect=404)
    s('document delete', 'DELETE', base + '/documents/{doc}', 'client')
    s('analysis status', 'GET', base + '/analysis', 'client')
    s('analysis', 'POST', base + '/analysis/generate', 'client', dict(consent=False))
    s('analysis result', 'GET', base + '/analysis', 'client')
    s('analysis pdf', 'GET', base + '/analysis/pdf', 'client')
    s('changed input', 'PUT', form + '1_Project_Site', 'client', dict(revision=revision, cells=dict(PROJECT, D39=1300), complete=True))
    s('stale analysis', 'GET', base + '/analysis', 'client')
    s('stale pdf', 'GET', base + '/analysis/pdf', 'client', expect=409)
    s('auditor submits', 'POST', base + '/submit', 'auditor')
    s('submit twice', 'POST', base + '/submit', 'client', expect=409)
    s('unassigned auditor', 'GET', base, 'auditor2', expect=404)
    s('start review', 'POST', base + '/review/start', 'auditor')
    s('start review twice', 'POST', base + '/review/start', 'auditor', expect=409)
    s('request without a reason', 'POST', base + '/requests', 'auditor', dict(months=[], reason=' '), expect=400)
    s('request', 'POST', base + '/requests', 'auditor', dict(months=['2024-12'], reason='Add the previous month.'), save={'rid': 'id'})
    s('client cannot resolve', 'POST', base + '/requests/{rid}/resolve', 'client', dict(message='Done here'), expect=403)
    s('respond', 'POST', base + '/requests/{rid}/respond', 'client', dict(message='The bill is attached.'))
    s('bill for a request', 'POST', base + '/bills', 'client', **upload('2024-12'), save={'bill': 'id', 'sha': 'sha256'})
    s('resolve', 'POST', base + '/requests/{rid}/resolve', 'auditor', dict(message='Verified the bill.'))
    s('resolve twice', 'POST', base + '/requests/{rid}/resolve', 'auditor', dict(message='Verified the bill.'), expect=409)
    slot = later(3)
    s('visit in the past', 'POST', base + '/visits', 'auditor', dict(slots=[later(-1)], purpose='Site check'), expect=400)
    s('visit', 'POST', base + '/visits', 'auditor', dict(slots=[slot], purpose='Site check'))
    s('audit detail', 'GET', base, 'client', save={'visit': 'visits.0.id', 'slot': 'visits.0.slots.0'})
    s('visit with unknown slot', 'POST', base + '/visits/{visit}/accept', 'client', dict(slot=later(4)), expect=409)
    s('visit accepted', 'POST', base + '/visits/{visit}/accept', 'client', dict(slot='{slot}'))
    s('visit completed too early', 'POST', base + '/visits/{visit}/complete', 'auditor', dict(reason='Checked'), expect=409)
    s('visit cancelled', 'POST', base + '/visits/{visit}/cancel', 'client', dict(reason='Rescheduled'))
    s('visit cancelled twice', 'POST', base + '/visits/{visit}/cancel', 'client', dict(reason='Rescheduled'), expect=409)
    s('asset', 'POST', base + '/assets', 'client', dict(tag='AC-1', equipment='Chiller', quantity=2, stars=4))
    s('duplicate asset', 'POST', base + '/assets', 'client', dict(tag='AC-1', equipment='Chiller'), expect=409)
    s('assets', 'GET', base + '/assets', 'client')
    s('scan without consent', 'POST', base + '/assets/scan', 'client', {}, files={'file': ('label.png', png(), 'image/png')}, expect=400)
    s('scan without provider', 'POST', base + '/assets/scan', 'client', dict(consent='true'), files={'file': ('label.png', png(), 'image/png')}, expect=503)
    s('action', 'POST', base + '/actions', 'auditor', dict(title='Replace old pumps', priority='high', annual_saving_inr=12000, investment_inr=50000), save={'action': 'id'})
    s('action status', 'PATCH', base + '/actions/{action}', 'client', dict(status='in_progress'))
    s('actions', 'GET', base + '/actions', 'client')
    s('time of day scenario', 'POST', base + '/scenarios', 'client', dict(kind='tod', title='Shift load', inputs=dict(source_units=1000, shift_units=200, source_rate=9, target_rate=6)))
    s('equipment scenario', 'POST', base + '/scenarios', 'client', dict(kind='equipment', title='New pumps', inputs=dict(quantity=2, old_annual_kwh=5000, new_annual_kwh=3000, marginal_rate=8, investment=40000)))
    s('open access scenario', 'POST', base + '/scenarios', 'client', dict(kind='open_access', title='Open access', inputs=dict(delivered_kwh=1000, avoided_grid_rate=8, supplier_cost=4000, network_cost=500, cross_subsidy_cost=300, other_cost=100)))
    s('demand scenario', 'POST', base + '/scenarios', 'client', dict(kind='demand', title='Lower contract', inputs=dict(month='2025-03', proposed_contract=1000)))
    s('demand below peak', 'POST', base + '/scenarios', 'client', dict(kind='demand', title='Lower contract', inputs=dict(month='2025-03', proposed_contract=500)), expect=400)
    s('scenarios', 'GET', base + '/scenarios', 'client')
    room = base + '/room'
    s('room message', 'POST', room + '/messages', 'client', dict(body='Drawing attached'), files={'file': ('plan.pdf', pdf('Plan'), 'application/pdf')}, save={'mid': 'id'})
    s('room action', 'POST', room + '/messages', 'auditor', dict(body='Send the meter photo', kind='Action', due=later(2)), files={}, save={'task': 'id'})
    s('empty message', 'POST', room + '/messages', 'client', dict(body=' '), files={}, expect=422)
    s('receipt', 'PUT', room + '/receipts', 'auditor', dict(ids=['{mid}'], seen=True))
    s('task done', 'PUT', room + '/tasks/{task}?done=true', 'client')
    s('feed', 'GET', room + '/feed', 'client')
    s('activity', 'GET', room + '/activity', 'client')
    s('message preview', 'GET', room + '/messages/{mid}/preview?page=1', 'client')
    s('message file', 'GET', room + '/files/{mid}', 'client') if any('room/files' in k for k in stack.inventory['fastapi']) else None
    note = dict(observations='The confirmed bills and the plant were inspected.', scope='Twelve months of bills', limitations='No metering campaign', attested=True)
    s('review without attestation', 'POST', base + '/professional-review', 'auditor', dict(note, attested=False), expect=400)
    s('professional review', 'POST', base + '/professional-review', 'auditor', note, save={'review': 'id'})
    s('review twice', 'POST', base + '/professional-review', 'auditor', note, expect=409)
    s('reviews', 'GET', base + '/professional-reviews', 'client')
    s('review pdf', 'GET', base + '/professional-reviews/{review}/pdf', 'client')
    s('review pdf as other client', 'GET', base + '/professional-reviews/{review}/pdf', 'other', expect=404)
    art = {'signature': ('sign.png', png(), 'image/png'), 'seal': ('seal.png', png(9), 'image/png')}
    s('sign without attestation', 'POST', base + '/professional-reviews/{review}/sign', 'auditor', {}, files=art, expect=400)
    s('sign', 'POST', base + '/professional-reviews/{review}/sign', 'auditor', dict(attested='true'), files=art, save={'token': 'token'})
    s('signed pdf', 'GET', base + '/professional-reviews/{review}/pdf', 'client')
    s('client revokes', 'POST', base + '/professional-reviews/{review}/revoke', 'client', dict(reason='Not valid'), expect=403)
    s('revoke', 'POST', base + '/professional-reviews/{review}/revoke', 'manage', dict(reason='New evidence received'))
    s('revoked pdf', 'GET', base + '/professional-reviews/{review}/pdf', 'client', expect=410)
    s('notices', 'GET', '/api/energy/auditor/notifications', 'auditor')
    # Reassignment, access and removal on another audit
    s('create audit', 'POST', '/api/energy/audits', 'client', dict(name='Second audit', city='Pune', start='2025-04', area=900), save={'id2': 'id'})
    two = '/api/energy/audits/{id2}'
    s('invalid month', 'POST', '/api/energy/audits', 'client', dict(name='Second audit', city='Pune', start='2025-13'), expect=400)
    s('v1 submit', 'POST', two + '/submit', 'client')
    s('v1 assign', 'POST', two + '/assign', 'manage', dict(auditor_id=auditor))
    move = dict(auditor_id=second, previous_id=auditor, assignment_version=1, reason='Leave', confirmed=True)
    s('replace without confirmation', 'POST', two + '/assign', 'manage', dict(move, confirmed=False), expect=422)
    s('replace auditor', 'POST', two + '/assign', 'manage', move)
    s('previous auditor lost access', 'GET', two, 'auditor', expect=404)
    s('message', 'POST', two + '/messages', 'client', dict(text='Hello'))
    s('timeline', 'GET', two, 'root')
    s('third audit', 'POST', '/api/energy/audits', 'client', dict(name='Third audit', city='Pune', start='2025-04'), save={'id3': 'id'})
    s('delete without confirmation', 'DELETE', '/api/energy/audits/{id3}', 'client', dict(confirmation='x'), expect=422)
    s('delete draft', 'DELETE', '/api/energy/audits/{id3}', 'client', dict(confirmation='DELETE'))
    s('deleted audit', 'GET', '/api/energy/audits/{id3}', 'client', expect=404)
    s('delete submitted audit', 'DELETE', two, 'client', dict(confirmation='DELETE'), expect=409)
    s('audits', 'GET', '/api/energy/audits', 'client')
    rule = dict(provider='Synthetic DISCOM', tariff='HT-1', unit='kVA', start='2026-01', end='2026-12', rate=280, floor=.8, source='Synthetic order 1')
    s('tariff as client', 'POST', '/api/energy/tariffs', 'client', rule, expect=403)
    s('tariff', 'POST', '/api/energy/tariffs', 'manage', rule)
    s('overlapping tariff', 'POST', '/api/energy/tariffs', 'manage', dict(rule, start='2026-06', end='2027-05', provider='synthetic discom'), expect=409)
    s('reversed tariff period', 'POST', '/api/energy/tariffs', 'manage', dict(rule, start='2027-06', end='2027-01'), expect=400)
    s('tariffs', 'GET', '/api/energy/tariffs', 'auditor')
    s('client notices', 'GET', '/api/workspace/notifications', 'client')


def auditors(stack, results):
    f = Flow(stack, results, 'auditors')
    s = f.step
    person = dict(name='Test Auditor', email='new.auditor@example.com', qualification='Certified energy auditor', credential='EA-900',
                  specialization='Buildings', city='Pune')
    s('add auditor', 'POST', '/api/energy/auditors', 'manage', {k: person[k] for k in ('name', 'email', 'qualification', 'credential')}, save={'aid': 'id'})
    s('duplicate email', 'POST', '/api/energy/auditors', 'manage', dict(name='Again', email=person['email'], qualification='Degree'), expect=409)
    s('view only admin', 'POST', '/api/energy/auditors', 'view', dict(name='Again', email='x@example.com', qualification='Degree'), expect=403)
    s('directory', 'GET', '/api/energy/auditors', 'root')
    s('application', 'POST', '/api/energy/auditor/apply', None, dict(person, email='self.auditor@example.com'), expect=503)
    s('application again', 'POST', '/api/energy/auditor/apply', None, dict(person, email='self.auditor@example.com'), expect=429)
    import bcrypt
    f.put('energy_auditor_applications', dict(person, email='self.auditor@example.com', attempts=0, state='pending', nonce='n1',
                                              expires_at=later(1), otp_hash=bcrypt.hashpw(b'246810', bcrypt.gensalt(4)).decode()))
    code = dict(email='self.auditor@example.com', otp='246810', password='Synthetic-Pass-42')
    s('weak password', 'POST', '/api/energy/auditor/verify', None, dict(code, password='alllowercase12'), expect=400)
    s('wrong code', 'POST', '/api/energy/auditor/verify', None, dict(code, otp='111111'), expect=400)
    s('verify', 'POST', '/api/energy/auditor/verify', 'fresh', code, save={'aid': 'id'})
    s('code used twice', 'POST', '/api/energy/auditor/verify', None, code, expect=400)
    s('pending auditor has no audits', 'GET', '/api/energy/audits', 'fresh')
    s('approve without documents', 'POST', '/api/energy/auditors/{aid}/approve', 'manage', expect=400)
    s('credential that is not a pdf', 'POST', '/api/energy/auditor/credentials', 'fresh', dict(kind='qualification'), files={'file': ('a.pdf', b'x', 'application/pdf')}, expect=400)
    s('credential', 'POST', '/api/energy/auditor/credentials', 'fresh', dict(kind='qualification'), files={'file': ('a.pdf', pdf(), 'application/pdf')}, save={'doc': 'id'})
    s('own credentials', 'GET', '/api/energy/auditor/credentials', 'fresh')
    s('admin credentials', 'GET', '/api/energy/auditors/{aid}/credentials', 'manage')
    s('credential file', 'GET', '/api/energy/auditors/{aid}/credentials/{doc}', 'manage')
    s('credential file as another auditor', 'GET', '/api/energy/auditors/{aid}/credentials/{doc}', 'auditor', expect=403)
    s('ask for changes', 'POST', '/api/energy/auditors/{aid}/decision', 'manage', dict(status='changes_requested', reason='Add accreditation'))
    s('approve as blocked admin', 'POST', '/api/energy/auditors/{aid}/approve', 'view', expect=403)
    s('approve', 'POST', '/api/energy/auditors/{aid}/approve', 'manage')
    s('locked credentials', 'POST', '/api/energy/auditor/credentials', 'fresh', dict(kind='experience'), files={'file': ('a.pdf', pdf(), 'application/pdf')}, expect=409)
    s('suspend', 'POST', '/api/energy/auditors/{aid}/decision', 'manage', dict(status='suspended', reason='Expired credential'))
    s('suspended auditor', 'GET', '/api/energy/audits', 'fresh')


SCENARIOS = [energy, auditors]
