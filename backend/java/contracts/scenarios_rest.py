"""Successful cases for operations that the longer flows only refuse."""
from datetime import datetime, timedelta, timezone
from pathlib import Path

from fixtures import BACKEND
from flow import Flow
from scenarios import pdf, png

PROJECT = dict(name='Draft Tower', certification_type='IGBC', project_type='Commercial', occupancy_type='owner',
               building_info={'built_up_area': 20000, 'area_unit': 'sq ft'}, location={'city': 'Pune'})


def drafting(stack, results):
    """An assigned reviewer prepares and submits the draft of a client. A team member contributes."""
    f = Flow(stack, results, 'drafting')
    s, ident = f.step, stack.info['ident']
    other, reviewer = ident('user', 'client', 2), ident('user', 'reviewer', 1)
    s('create', 'POST', '/api/client/projects', 'client', PROJECT, save={'pid': 'id'})
    room, base = '/api/collaboration/{pid}', '/api/client/projects/{pid}'
    template = s('template', 'GET', '/api/admin/portal/certification-projects/{pid}', 'root')[0].data['template']
    first = template['categories'][0]
    must, credit = (next(r for r in first['criteria'] if bool(r['mandatory']) is flag) for flag in (True, False))
    version = lambda actor='client': s('version', 'GET', room, actor, save={'version': 'version'})
    # --- older page: one save for the whole checklist
    s('responses', 'PUT', base + '/responses', 'client', dict(responses={credit['id']: {'claimed_points': 1, 'notes': 'As designed'}}))
    s('responses with an unknown requirement', 'PUT', base + '/responses', 'client', dict(responses={'nope': {'met': True}}), expect=422)
    s('responses above the limit', 'PUT', base + '/responses', 'client', dict(responses={credit['id']: {'claimed_points': 99}}), expect=422)
    s('responses of another client', 'PUT', base + '/responses', 'other', dict(responses={}), expect=404)
    # --- team access
    s('invite to the team', 'POST', '/api/team', 'client', dict(name='Kavya Sharma', email='client2@example.com', designation='Architect', level='editor'), expect=None)
    s('join the team', 'POST', '/api/team/invite-1/accept', 'other', False)
    version()
    access = room + '/access'
    grant = dict(uid=other, level='editor')
    s('access with an old version', 'PUT', access, 'client', dict(version='old', assignments=[grant]), expect=409)
    s('access for a stranger', 'PUT', access, 'client', dict(version='{version}', assignments=[dict(uid='nobody', level='viewer')]), expect=409)
    s('access for the owner', 'PUT', access, 'client', dict(version='{version}', assignments=[dict(uid=ident('user', 'client', 1), level='viewer')]), expect=422)
    s('access', 'PUT', access, 'client', dict(version='{version}', assignments=[grant]))
    s('access list', 'GET', access, 'client')
    s('decline', 'POST', room + '/decline', 'other')
    s('declined twice', 'POST', room + '/decline', 'other', expect=409)
    version()
    s('access again', 'PUT', access, 'client', dict(version='{version}', assignments=[grant]))
    s('accept', 'POST', room + '/accept', 'other')
    # --- contributions
    s('contribute', 'PUT', room + '/contribute', 'other', dict(key=credit['id'], response={'claimed_points': 2, 'notes': 'Checked'}))
    s('contribute to an unknown requirement', 'PUT', room + '/contribute', 'other', dict(key='nope', response={'met': True}), expect=403)
    s('owner contributes to an unknown requirement', 'PUT', room + '/contribute', 'client', dict(key='nope', response={'met': True}), expect=403)
    s('contribute above the limit', 'PUT', room + '/contribute', 'client', dict(key=credit['id'], response={'claimed_points': 99}), expect=422)
    s('contribute as reviewer', 'PUT', room + '/contribute', 'reviewer', dict(key=credit['id'], response={}), expect=404)
    s('contribute a file', 'POST', room + '/contribute/file', 'other', dict(key=credit['id']), files={'file': ('plan.pdf', pdf('Plan'), 'application/pdf')})
    s('empty file', 'POST', room + '/contribute/file', 'other', dict(key=credit['id']), files={'file': ('plan.pdf', b'', 'application/pdf')}, expect=422)
    s('unknown document', 'POST', room + '/contribute/file', 'other', dict(key=credit['id'], document='Nope'), files={'file': ('plan.pdf', pdf('Plan'), 'application/pdf')}, expect=422)
    s('evidence', 'GET', base, 'client', save={'file': lambda d: d['evidence'][credit['id']][0]['id'], 'url': lambda d: d['evidence'][credit['id']][0]['url']})
    s('replace own file', 'POST', room + '/contribute/file', 'other', dict(key=credit['id'], replace_id='{file}'), files={'file': ('plan-2.pdf', pdf('Plan 2'), 'application/pdf')})
    s('owner replaces the file of a member', 'POST', room + '/contribute/file', 'client', dict(key=credit['id'], replace_id='{file}'), files={'file': ('plan-3.pdf', pdf('Plan 3'), 'application/pdf')}, expect=403)
    s('evidence after replacement', 'GET', base, 'client', save={'file': lambda d: d['evidence'][credit['id']][0]['id'], 'url': lambda d: d['evidence'][credit['id']][0]['url']})
    for actor, code in (('client', 200), ('other', 200), ('root', 200), ('reviewer', 404), (None, 401)):
        s(f'evidence file as {actor}', 'GET', '{url}', actor, expect=code)
        s(f'evidence preview as {actor}', 'GET', '/api/uploads/evidence/preview/{pid}/evidence/{file}', actor, expect=code)
    # --- reuse in a second project
    s('second project', 'POST', '/api/client/projects', 'client', dict(PROJECT, name='Second Tower'), save={'next': 'id'})
    s('library', 'GET', '/api/collaboration/{next}/library', 'client')
    reuse = '/api/collaboration/{next}/reuse/{pid}/{file}'
    s('member reuses', 'POST', reuse, 'other', expect=404)
    s('reuse', 'POST', reuse, 'client')
    s('reuse twice', 'POST', reuse, 'client', expect=409)
    s('reuse of an unknown file', 'POST', '/api/collaboration/{next}/reuse/{pid}/nope', 'client', expect=404)
    s('second project evidence', 'GET', '/api/client/projects/{next}', 'client')
    # --- external text services are switched off in both applications
    s('explain without consent', 'POST', room + '/copilot', 'client', dict(question='What is missing?', consent=False), expect=403)
    s('explain without a provider', 'POST', room + '/copilot', 'client', dict(question='What is missing?', consent=True), expect=503)
    s('screen without a provider', 'POST', room + '/v1/evidence/{file}/screen', 'client', dict(consent=True), expect=503)
    # --- an assigned reviewer edits with permission and submits
    s('assistance without a reviewer', 'PUT', room + '/assistance?enabled=true', 'other', expect=403)
    s('authorize a draft', 'PUT', room + '/draft-work', 'client', dict(action='authorize', confirmed=True))
    s('assign', 'POST', '/api/admin/portal/assign', 'manage', dict(project_id='{pid}', reviewer_id=reviewer))
    s('claim before permission', 'POST', room + '/reviewer-claim', 'reviewer', dict(key=credit['id'], response='{}', reason='x', confirmed='true'), files={}, expect=409)
    s('assistance with an old assignment', 'PUT', room + '/assistance?enabled=true&assignment_version=9', 'client', expect=409)
    s('assistance', 'PUT', room + '/assistance?enabled=true&assignment_version=1', 'client')
    claim = lambda case, expect=200, **extra: s(case, 'POST', room + '/reviewer-claim', 'reviewer', {**dict(
        key=must['id'], response='{"met": true}', reason='Confirmed with the client', confirmed='true', version='{version}'), **extra}, files=extra.pop('files', {}), expect=expect)
    version('reviewer')
    claim('claim with an old version', 409, version='old')
    claim('claim without confirmation', 422, confirmed='false')
    claim('claim for an unknown requirement', 422, key='nope')
    claim('claim', 200)
    version('reviewer')
    claim('claim without a change', 422)
    s('claim with a file', 'POST', room + '/reviewer-claim', 'reviewer', dict(key=must['id'], response='{"met": true, "notes": "Checked"}', reason='Added the drawing', confirmed='true', version='{version}'),
      files={'file': ('drawing.pdf', pdf('Drawing'), 'application/pdf')})
    section = lambda case, name, expect=200, actor='reviewer': s(case, 'POST', room + '/complete-section/' + name, actor, expect=expect)
    section('owner completes a section', first['id'], 403, 'client')
    section('another section', template['categories'][1]['id'], 409)
    section('section with open prerequisites', first['id'], 400)
    responses = {r['id']: {'met': True} for c in template['categories'] for r in c['criteria'] if r['mandatory']}
    for n, category in enumerate(template['categories']):
        s('finish the prerequisites', 'GET', base, 'client')
        f.set('certification_projects', dict(id='{pid}'), {'$set': {'responses.' + r['id']: {'met': True} for r in category['criteria'] if r['mandatory']} or {'touched': n}})
        section('section completed', category['id'], 200 if n else 200)
    section('section completed twice', template['categories'][-1]['id'], 409)
    send = '/api/reviewer/projects/{pid}/submit-draft'
    s('submit without permission', 'POST', send, 'reviewer', expect=403)
    s('allow submission', 'PUT', room + '/draft-work', 'client', dict(action='allow_submit', assignment_version=1, confirmed=True))
    s('submit as another reviewer', 'POST', send, 'reviewer2', expect=404)
    s('submit without evidence', 'POST', send, 'reviewer', expect=422)
    rows = stack.old['certification_projects'].find_one(f.fill(dict(id='{pid}'), 0))
    proof = dict(rows['evidence'][credit['id']][0], id='proof')
    f.set('certification_projects', dict(id='{pid}'), {'$set': {'evidence.' + r['id']: [dict(proof, id='proof-' + r['id'], document=None, criterion_id=r['id'])]
                                                              for c in template['categories'] for r in c['criteria'] if r['mandatory']}})
    s('submit', 'POST', send, 'reviewer')
    s('submit twice', 'POST', send, 'reviewer', expect=403)
    s('project after submission', 'GET', base, 'client')
    s('delete a submitted project', 'DELETE', base, 'client', dict(confirmation='DELETE'), expect=409)
    s('delete without confirmation', 'DELETE', '/api/client/projects/{next}', 'client', dict(confirmation='no'), expect=422)
    s('delete a draft', 'DELETE', '/api/client/projects/{next}', 'client', dict(confirmation='DELETE'))
    s('deleted project', 'GET', '/api/client/projects/{next}', 'client', expect=404)


def workbooks(stack, results):
    """Older energy audits use a workbook. Their bills can be replaced."""
    f = Flow(stack, results, 'workbooks')
    s, ident = f.step, stack.info['ident']
    s('audit', 'POST', '/api/energy/audits', 'client', dict(name='Workbook audit', city='Pune', start='2025-04', area=900), save={'id': 'id'})
    base = '/api/energy/audits/{id}'
    book = base + '/workbook'
    raw = (Path(BACKEND) / 'app/energy/template.xlsx').read_bytes()
    kind = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    s('text instead of a workbook', 'POST', book, 'client', {}, files={'file': ('book.xlsx', b'text', kind)}, expect=400)
    s('workbook of another client', 'POST', book, 'other', {}, files={'file': ('book.xlsx', raw, kind)}, expect=404)
    s('workbook', 'POST', book, 'client', {}, files={'file': ('book.xlsx', raw, kind)})
    audit = s('audit with the workbook', 'GET', base, 'client')[0].data
    sheets = audit.get('workbook') or stack.old['energy_audits'].find_one(f.fill(dict(id='{id}'), 0))['workbook']
    sheet, cell = next((name, c['cell']) for name, rows in sheets.items() for row in rows for c in row if c.get('input'))
    fixed = next((name, c['cell']) for name, rows in sheets.items() for row in rows for c in row if not c.get('input'))
    s('cell', 'PATCH', book, 'client', dict(sheet=sheet, cell=cell, value='Synthetic value'))
    s('cell with a formula text', 'PATCH', book, 'client', dict(sheet=sheet, cell=cell, value='=1+1'))
    s('fixed cell', 'PATCH', book, 'client', dict(sheet=fixed[0], cell=fixed[1], value='x'), expect=400)
    s('unknown sheet', 'PATCH', book, 'client', dict(sheet='Nope', cell='A1', value='x'), expect=404)
    s('long value', 'PATCH', book, 'client', dict(sheet=sheet, cell=cell, value='x' * 2001), expect=400)
    s('audit after the edit', 'GET', base, 'client')
    upload = lambda name: {'file': ('bill.pdf', pdf(name), 'application/pdf')}
    s('bill', 'POST', base + '/bills', 'client', dict(month='2025-04', consent='false'), files=upload('April'), save={'bill': 'id'})
    s('second bill', 'POST', base + '/bills', 'client', dict(month='2025-05', consent='false'), files=upload('May'))
    file = base + '/bills/{bill}/file'
    s('same bill again', 'PUT', file, 'client', dict(consent='false'), files=upload('April'), expect=409)
    s('bill of another month', 'PUT', file, 'client', dict(consent='false'), files=upload('May'), expect=409)
    s('text instead of a bill', 'PUT', file, 'client', dict(consent='false'), files={'file': ('bill.pdf', b'text', 'application/pdf')}, expect=400)
    s('bill replaced by another client', 'PUT', file, 'other', dict(consent='false'), files=upload('New'), expect=404)
    s('bill replaced', 'PUT', file, 'client', dict(consent='false'), files=upload('New April'))
    s('new bill file', 'GET', file, 'client')
    s('submit', 'POST', base + '/submit', 'client')
    s('assign', 'POST', base + '/assign', 'manage', dict(auditor_id=ident('user', 'auditor', 1)))
    slot = (datetime.now(timezone.utc) + timedelta(days=2)).replace(microsecond=0).isoformat()
    s('visit', 'POST', base + '/visits', 'auditor', dict(slots=[slot], purpose='Site check'), save={'visit': 'id'})
    s('visit list', 'GET', base, 'client', save={'visit': 'visits.0.id'})
    s('visit accepted', 'POST', base + '/visits/{visit}/accept', 'client', dict(slot=slot))
    past = (datetime.now(timezone.utc) - timedelta(hours=2)).isoformat()
    f.set('energy_visits', dict(id='{visit}'), {'$set': dict(selected=past, slots=[past])})
    s('visit completed by the client', 'POST', base + '/visits/{visit}/complete', 'client', dict(reason='Checked'), expect=403)
    s('visit completed', 'POST', base + '/visits/{visit}/complete', 'auditor', dict(reason='Checked'))
    s('visit completed twice', 'POST', base + '/visits/{visit}/complete', 'auditor', dict(reason='Checked'), expect=409)
    s('message with a file', 'POST', base + '/room/messages', 'client', dict(body='Drawing'), files=upload('Drawing'), save={'mid': 'id'})
    s('message file', 'GET', base + '/room/messages/{mid}/file', 'auditor')
    s('message file of another client', 'GET', base + '/room/messages/{mid}/file', 'other', expect=404)
    s('service settings', 'GET', '/api/energy/admin/ai-settings', 'root', save={'revision': 'revision'})


def files(stack, results):
    """Website files, the company profile and private notices."""
    f = Flow(stack, results, 'files')
    s = f.step
    s('image', 'POST', '/api/admin/uploads', 'root', {}, files={'file': ('site.png', png(), 'image/png')}, save={'image': 'filename', 'mid': 'id'})
    s('image as client', 'POST', '/api/admin/uploads', 'client', {}, files={'file': ('site.png', png(), 'image/png')}, expect=401)
    s('wrong image type', 'POST', '/api/admin/uploads', 'root', {}, files={'file': ('site.gif', b'GIF89a', 'image/gif')}, expect=400)
    s('public image', 'GET', '/api/uploads/images/{image}')
    s('image list', 'GET', '/api/admin/uploads', 'root')
    s('document', 'POST', '/api/admin/uploads/document', 'root', {}, files={'file': ('guide.pdf', pdf('Guide'), 'application/pdf')}, save={'document': 'filename'})
    s('public document', 'GET', '/api/uploads/documents/{document}')
    s('image deleted', 'DELETE', '/api/admin/uploads/{mid}', 'root')
    s('deleted image', 'GET', '/api/uploads/images/{image}', expect=404)
    profile = '/api/admin/capability-profile'
    s('profile that is not a pdf', 'POST', profile, 'root', {}, files={'file': ('profile.txt', b'text', 'text/plain')}, expect=400)
    s('profile', 'POST', profile, 'root', {}, files={'file': ('profile.pdf', pdf('Profile'), 'application/pdf')}, save={'profile': 'filename'})
    s('profile saved', 'GET', profile, 'root')
    s('profile replaced', 'POST', profile, 'root', {}, files={'file': ('profile-2.pdf', pdf('Profile 2'), 'application/pdf')}, save={'later': 'filename'})
    s('old profile file', 'GET', '/api/uploads/documents/{profile}', expect=404)
    s('new profile file', 'GET', '/api/uploads/documents/{later}')
    f.put('notifications', dict(id='notice-rest', user_id=stack.info['ident']('user', 'client', 1), key='k', title='Hello', message='Text', level='info', read=False, created_at='2026-12-01T00:00:00+00:00'))
    read = '/api/workspace/notifications/notice-rest/read'
    s('notice of another account', 'POST', read, 'other', expect=404)
    s('notice read', 'POST', read, 'client')
    s('notice read twice', 'POST', read, 'client')
    checklist = '/api/admin/portal/checklists/Commercial'
    now = s('checklist', 'GET', checklist, 'root')[0].data
    template = now.get('template', now)
    s('checklist saved', 'PUT', checklist, 'root', dict(template=template))
    s('checklist saved by a viewer', 'PUT', checklist, 'view', dict(template=template), expect=403)
    s('session token', 'GET', '/api/auth/refresh-csrf', 'client')


SCENARIOS = [drafting, workbooks, files]
