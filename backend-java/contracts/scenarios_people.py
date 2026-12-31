"""Accounts, sessions, administrator access, team and project collaboration flows."""
from datetime import datetime, timedelta, timezone

import bcrypt

from fixtures import PASSWORD
from flow import Flow
from scenarios import pdf, png

OTP = '246810'
NEW = 'Synthetic-Changed-43'


def when(minutes=0):
    return (datetime.now(timezone.utc) + timedelta(minutes=minutes)).isoformat()


def code(**extra):
    return dict(dict(otp_hash=bcrypt.hashpw(OTP.encode(), bcrypt.gensalt(4)).decode(), expires_at=when(5), attempts=0,
                     resend_count=0, last_sent=when(-10), created_at=when(-10)), **extra)


def sessions(stack, results):
    f = Flow(stack, results, 'sessions')
    s, ident = f.step, stack.info['ident']
    client, reviewer = ident('user', 'client', 1), ident('user', 'reviewer', 2)
    login = '/api/auth/login'
    s('wrong password', 'POST', login, None, dict(identifier='client1@example.com', password='Wrong-Password-1'), expect=401)
    s('unknown account', 'POST', login, None, dict(identifier='nobody@example.com', password=PASSWORD), expect=401)
    s('missing field', 'POST', login, None, dict(identifier='client1@example.com'), expect=422)
    s('portal login', 'POST', login, 'tab', dict(identifier='Client1@Example.com', password=PASSWORD))
    s('login by public id', 'POST', login, 'tab2', dict(identifier=lambda v: 'desk-view', password=PASSWORD))
    s('me', 'GET', '/api/auth/me', 'tab')
    s('no session', 'GET', '/api/auth/me', None, expect=401)
    s('write without csrf', 'PUT', '/api/workspace/profile', 'tab', dict(name='Aarav Mehta'), csrf=False, expect=403)
    s('refresh', 'POST', '/api/auth/refresh?active=true', 'tab')
    s('refresh without session', 'POST', '/api/auth/refresh', None, expect=401)
    s('client at admin', 'GET', '/api/admin/auth/me', 'tab', expect=401)
    s('admin login page rejects client', 'POST', '/api/admin/auth/login', None, dict(identifier='client1@example.com', password=PASSWORD), expect=401)
    s('admin login', 'POST', '/api/admin/auth/login', 'admintab', dict(identifier='desk-manage', password=PASSWORD))
    s('admin me', 'GET', '/api/admin/auth/me', 'admintab')
    change = '/api/admin/auth/change-password'
    s('client changes password at admin route', 'POST', change, 'client', dict(current_password=PASSWORD, new_password=NEW, confirm_password=NEW), expect=401)
    s('mismatch', 'POST', change, 'admintab', dict(current_password=PASSWORD, new_password=NEW, confirm_password=NEW + 'x'), expect=400)
    s('wrong current', 'POST', change, 'admintab', dict(current_password='nope', new_password=NEW, confirm_password=NEW), expect=400)
    s('weak', 'POST', change, 'admintab', dict(current_password=PASSWORD, new_password='short', confirm_password='short'), expect=422)
    s('change password', 'POST', change, 'admintab', dict(current_password=PASSWORD, new_password=NEW, confirm_password=NEW))
    s('old password', 'POST', '/api/admin/auth/login', None, dict(identifier='desk-manage', password=PASSWORD), expect=401)
    s('new password', 'POST', '/api/admin/auth/login', 'admintab', dict(identifier='desk-manage', password=NEW))
    s('admin logout', 'POST', '/api/admin/auth/logout', 'admintab')
    s('after admin logout', 'GET', '/api/admin/auth/me', 'admintab', expect=401)
    s('client is still signed in', 'GET', '/api/auth/me', 'tab')
    s('logout', 'POST', '/api/auth/logout', 'tab')
    s('after logout', 'GET', '/api/auth/me', 'tab', expect=401)
    s('refresh after logout', 'POST', '/api/auth/refresh', 'tab', expect=401)
    s('reviewer session', 'POST', login, 'gone', dict(identifier='reviewer2@example.com', password=PASSWORD))
    f.set('users', {'id': reviewer}, {'$set': {'active': False}})
    s('blocked account loses access', 'GET', '/api/auth/me', 'gone', expect=401)
    s('blocked account cannot refresh', 'POST', '/api/auth/refresh', 'gone', expect=401)
    s('blocked account cannot sign in', 'POST', login, None, dict(identifier='reviewer2@example.com', password=PASSWORD), expect=401)
    f.set('users', {'id': reviewer}, {'$set': {'active': True}})
    s('forgot unknown', 'POST', '/api/auth/password/forgot', None, dict(identifier='nobody@example.com'))
    f.put('pending_password_resets', code(user_id=client, email='client1@example.com'))
    reset = dict(identifier='client1@example.com', otp=OTP, new_password=NEW, confirm_password=NEW)
    path = '/api/auth/password/reset'
    s('reset mismatch', 'POST', path, None, dict(reset, confirm_password='other-Password-9'), expect=400)
    s('reset wrong code', 'POST', path, None, dict(reset, otp='111111'), expect=400)
    s('reset unknown account', 'POST', path, None, dict(reset, identifier='nobody@example.com'), expect=400)
    s('reset', 'POST', path, None, reset)
    s('reset code used twice', 'POST', path, None, reset, expect=400)
    s('login after reset', 'POST', login, 'tab', dict(identifier='client1@example.com', password=NEW))
    f.put('pending_password_resets', code(user_id=client, email='client1@example.com', expires_at=when(-1)))
    s('expired reset', 'POST', path, None, reset, expect=410)


def register(stack, results):
    f = Flow(stack, results, 'registration')
    s = f.step
    person = dict(name='New Client', email='new.client@example.com', phone='9876543210', organization='New Works', password='Synthetic-Pass-42')
    s('existing address', 'POST', '/api/auth/client/register', None, dict(person, email='client1@example.com'), expect=409)
    s('weak password', 'POST', '/api/auth/client/register', None, dict(person, password='short'), expect=422)
    s('bad address', 'POST', '/api/auth/client/register', None, dict(person, email='nope'), expect=422)
    s('mail is off', 'POST', '/api/auth/client/register', None, person, expect=503)
    verify, resend = '/api/auth/client/verify-otp', '/api/auth/client/resend-otp'
    s('nothing pending', 'POST', verify, None, dict(email=person['email'], otp=OTP), expect=404)
    s('resend nothing pending', 'POST', resend, None, dict(email=person['email']), expect=404)
    row = {k: v for k, v in person.items() if k != 'password'}
    row['password_hash'] = bcrypt.hashpw(person['password'].encode(), bcrypt.gensalt(12)).decode()
    f.put('pending_registrations', dict(code(**row), last_sent=when()))
    s('resend too early', 'POST', resend, None, dict(email=person['email']), expect=429)
    s('wrong code', 'POST', verify, None, dict(email=person['email'], otp='111111'), expect=400)
    s('verify', 'POST', verify, 'joined', dict(email=person['email'], otp=OTP), save={'uid': 'id'})
    s('new client', 'GET', '/api/auth/me', 'joined')
    s('new client projects', 'GET', '/api/client/projects', 'joined')
    s('verify twice', 'POST', verify, None, dict(email=person['email'], otp=OTP), expect=404)
    f.put('pending_registrations', dict(code(**dict(row, email='late@example.com')), expires_at=when(-1)))
    s('expired', 'POST', verify, None, dict(email='late@example.com', otp=OTP), expect=410)
    f.put('pending_registrations', dict(code(**dict(row, email='tries@example.com')), attempts=5))
    s('too many attempts', 'POST', verify, None, dict(email='tries@example.com', otp=OTP), expect=429)
    # Reviewer: registration, evidence and the administrator's decision.
    expert = dict(name='New Reviewer', email='new.reviewer@example.com', phone='9876543210', city='Pune', organization='Studio',
                  specialisation='Energy', experience_years=6, project_types=['Commercial'], rating_systems=['IGBC'])
    start = '/api/auth/reviewer/register'
    s('reviewer unknown system', 'POST', start, None, dict(expert, password='Synthetic-Pass-42', rating_systems=['NOPE']), expect=400)
    s('reviewer mail is off', 'POST', start, None, dict(expert, password='Synthetic-Pass-42'), expect=503)
    f.put('pending_reviewer_registrations', code(**expert, password_hash=row['password_hash']))
    verify = '/api/auth/reviewer/verify-otp'
    s('reviewer wrong code', 'POST', verify, None, dict(email=expert['email'], otp='111111'), expect=400)
    s('reviewer verify', 'POST', verify, 'expert', dict(email=expert['email'], otp=OTP), save={'rid': 'id'})
    s('reviewer account', 'GET', '/api/reviewer/account', 'expert')
    s('reviewer not approved yet', 'GET', '/api/reviewer/assignments', 'expert')
    docs, submit = '/api/reviewer/onboarding/documents', '/api/reviewer/onboarding/submit'
    s('submit without documents', 'POST', submit, 'expert', dict(guidelines_accepted=True, declaration_accepted=True), expect=400)
    s('unknown document', 'POST', docs, 'expert', dict(document_type='selfie'), files={'file': ('a.pdf', pdf(), 'application/pdf')}, expect=400)
    s('wrong extension', 'POST', docs, 'expert', dict(document_type='identity'), files={'file': ('a.exe', b'x', 'application/octet-stream')}, expect=400)
    s('identity document', 'POST', docs, 'expert', dict(document_type='identity'), files={'file': ('id.pdf', pdf(), 'application/pdf')}, save={'old': 'id'})
    s('replace identity document', 'POST', docs, 'expert', dict(document_type='identity'), files={'file': ('id.png', png(), 'image/png')}, save={'doc': 'id'})
    s('replaced document is gone', 'GET', '/api/reviewer/documents/{old}', 'expert', expect=404)
    s('own document', 'GET', '/api/reviewer/documents/{doc}', 'expert')
    s('document as another reviewer', 'GET', '/api/reviewer/documents/{doc}', 'reviewer', expect=404)
    s('qualification', 'POST', docs, 'expert', dict(document_type='qualification'), files={'file': ('degree.pdf', pdf(), 'application/pdf')})
    s('declaration required', 'POST', submit, 'expert', dict(guidelines_accepted=True, declaration_accepted=False), expect=400)
    s('submit onboarding', 'POST', submit, 'expert', dict(guidelines_accepted=True, declaration_accepted=True))
    s('admin document', 'GET', '/api/admin/portal/reviewer-documents/{doc}', 'manage')
    s('admin document without permission', 'GET', '/api/admin/portal/reviewer-documents/{doc}', 'none', expect=403)
    s('applications', 'GET', '/api/admin/portal/reviewer-applications', 'manage')
    decide = '/api/admin/portal/reviewer-applications/{rid}/decision'
    s('unknown decision', 'POST', decide, 'manage', dict(decision='maybe'), expect=422)
    s('view only decision', 'POST', decide, 'view', dict(decision='approved'), expect=403)
    s('welcome pdf', 'POST', '/api/admin/portal/reviewer-welcome-pdf', 'manage', {}, files={'file': ('welcome.pdf', pdf(), 'application/pdf')}, save={'welcome': 'id'})
    s('welcome pdf type', 'POST', '/api/admin/portal/reviewer-welcome-pdf', 'manage', {}, files={'file': ('welcome.docx', b'x', 'application/pdf')}, expect=400)
    s('ask for changes', 'POST', decide, 'manage', dict(decision='changes_requested', comment='Add a clearer scan'))
    s('reviewer after changes', 'GET', '/api/reviewer/account', 'expert')
    s('submit again', 'POST', submit, 'expert', dict(guidelines_accepted=True, declaration_accepted=True))
    s('approve', 'POST', decide, 'manage', dict(decision='approved', comment='Welcome', welcome_message='Welcome to the panel', welcome_pdf_id='{welcome}'))
    s('approved reviewer', 'GET', '/api/auth/me', 'expert')
    s('approved reviewer projects', 'GET', '/api/reviewer/assignments', 'expert')
    s('reviewer notifications', 'GET', '/api/reviewer/notifications', 'expert')
    # Administrator-created reviewer.
    made = dict(name='Desk Reviewer', email='desk.reviewer@example.com', password='Synthetic-Pass-42', specialisation='Water',
                project_types=['Commercial'], rating_systems=['IGBC'], max_workload=4)
    base = '/api/admin/portal/reviewers'
    s('add reviewer', 'POST', base, 'manage', made, save={'desk': 'id'})
    s('add reviewer twice', 'POST', base, 'manage', made, expect=409)
    s('add reviewer view only', 'POST', base, 'view', dict(made, email='x@example.com'), expect=403)
    s('reviewer list', 'GET', base, 'manage')
    s('reviewer password mismatch', 'PATCH', base + '/{desk}/password', 'manage', dict(new_password=NEW, confirm_password='Different-Pass-44'), expect=400)
    s('reviewer password', 'PATCH', base + '/{desk}/password', 'manage', dict(new_password=NEW, confirm_password=NEW))
    s('reviewer signs in', 'POST', '/api/auth/login', 'desk', dict(identifier='desk.reviewer@example.com', password=NEW))
    s('disable reviewer', 'DELETE', base + '/{desk}', 'manage')
    s('disabled reviewer', 'GET', '/api/auth/me', 'desk', expect=401)


def administrators(stack, results):
    f = Flow(stack, results, 'administrators')
    s = f.step
    base = '/api/access/admins'
    grant = dict(energy='manage', certification='view', people='view')
    person = dict(name='Operations Desk', email='ops@example.org', password='Synthetic-Pass-42', permissions=grant, blocked_actions=['assign'])
    s('list', 'GET', base, 'root')
    s('delegated list', 'GET', base, 'manage', expect=403)
    s('delegated create', 'POST', base, 'manage', person, expect=403)
    s('client create', 'POST', base, 'client', person, expect=403)
    s('unknown permission', 'POST', base, 'root', dict(person, permissions=dict(space='manage')), expect=422)
    s('unknown action', 'POST', base, 'root', dict(person, blocked_actions=['fly']), expect=422)
    s('weak password', 'POST', base, 'root', dict(person, password='short'), expect=422)
    s('create', 'POST', base, 'root', person, save={'key': 'id'})
    s('duplicate', 'POST', base, 'root', person, expect=409)
    s('first sign in', 'POST', '/api/admin/auth/login', 'ops', dict(identifier='ops@example.org', password=person['password']))
    s('grants', 'GET', '/api/admin/auth/me', 'ops')
    s('allowed page', 'GET', '/api/energy/auditors', 'ops')
    s('page outside the grant', 'GET', '/api/admin/portal/billing-settings', 'ops', expect=403)
    s('update', 'PUT', base + '/{key}', 'root', dict(permissions=dict(billing='view'), blocked_actions=[]))
    s('new grant works at once', 'GET', '/api/admin/portal/billing-settings', 'ops')
    s('old grant ends at once', 'POST', '/api/energy/auditors', 'ops', dict(name='X Y', email='xy@example.com', qualification='Degree'), expect=403)
    s('update unknown', 'PUT', base + '/nobody', 'root', dict(permissions=grant), expect=404)
    s('update main administrator', 'PUT', base + '/' + stack.info['root'], 'root', dict(permissions=grant), expect=404)
    s('deactivate', 'PUT', base + '/{key}', 'root', dict(permissions=grant, active=False))
    s('deactivated', 'GET', '/api/admin/auth/me', 'ops', expect=401)
    s('final list', 'GET', base, 'root')
    s('timeline', 'GET', '/api/admin/audit-timeline', 'root', stored=False) if 'GET /api/admin/audit-timeline' in stack.inventory['fastapi'] else None


def workspace(stack, results):
    f = Flow(stack, results, 'workspace')
    s = f.step
    profile, avatar = '/api/workspace/profile', '/api/workspace/profile/avatar'
    for actor in ('client', 'reviewer', 'auditor', 'manage'):
        s('profile', 'GET', profile, actor)
        s('save profile', 'PUT', profile, actor, dict(name=' Updated Name ', phone='', city='Pune', bio='About'))
        s('no avatar', 'GET', avatar, actor, expect=404)
        s('avatar', 'POST', avatar, actor, {}, files={'file': ('me.png', png(), 'image/png')})
        s('avatar image', 'GET', avatar, actor)
        s('avatar is not an image', 'POST', avatar, actor, {}, files={'file': ('me.png', b'x', 'image/png')}, expect=400)
        s('remove avatar', 'DELETE', avatar, actor)
        s('avatar removed', 'GET', avatar, actor, expect=404)
        s('dashboard', 'GET', '/api/workspace/dashboard?year=2026', actor, expect=403 if actor == 'manage' else 200)
        s('notifications', 'GET', '/api/workspace/notifications?limit=5', actor)
        s('unread', 'GET', '/api/workspace/notifications?unread_only=true', actor)
        s('read all', 'POST', '/api/workspace/notifications/read-all', actor)
        s('nothing unread', 'GET', '/api/workspace/notifications?unread_only=true', actor)
    s('null name', 'PUT', profile, 'client', dict(name=None), expect=422)
    s('unknown field', 'PUT', profile, 'client', dict(role='admin'), expect=422)
    s('short name', 'PUT', profile, 'client', dict(name='x'), expect=422)
    prefs = '/api/workspace/dashboard/preferences'
    s('preferences', 'PUT', prefs, 'client', dict(order=[], hidden=[], density='compact'))
    s('bad density', 'PUT', prefs, 'client', dict(density='tiny'), expect=422)
    s('dashboard after preferences', 'GET', '/api/workspace/dashboard', 'client')
    s('unknown notification', 'POST', '/api/workspace/notifications/nope/read', 'client', expect=404)
    s('client notifications', 'GET', '/api/client/notifications', 'client')


def team(stack, results):
    f = Flow(stack, results, 'team')
    s, mate = f.step, stack.info['ident']('user', 'client', 2)
    s('team', 'GET', '/api/team', 'client')
    s('invited view', 'GET', '/api/team', 'other')
    person = dict(name='Kavya Sharma', email='client2@example.com', designation='Architect', level='editor')
    s('invite self', 'POST', '/api/team', 'client', dict(person, email='client1@example.com'), expect=422)
    s('blank name', 'POST', '/api/team', 'client', dict(person, name=''), expect=422)
    s('reviewer cannot invite', 'POST', '/api/team', 'reviewer', person, expect=403)
    s('someone else accepts', 'POST', '/api/team/invite-1/accept', 'client', False, expect=404)
    s('accept', 'POST', '/api/team/invite-1/accept', 'other', False)
    s('accept twice', 'POST', '/api/team/invite-1/accept', 'other', False, expect=409)
    s('edit', 'POST', '/api/team/invite-1/edit', 'client', dict(person, designation='Lead architect'))
    s('edit someone else', 'POST', '/api/team/invite-1/edit', 'other', dict(person, designation='Boss'), expect=404)
    # One audit shared with the member.
    s('draft', 'POST', '/api/energy/drafts', 'client', {}, save={'audit': 'id'})
    access = '/api/energy/audits/{audit}/access'
    first = s('audit access', 'GET', access, 'client')[0].data or {}
    s('audit access as member', 'GET', access, 'other', expect=404)
    version = first.get('version', first.get('access_version', 0))
    s('share audit', 'PUT', access, 'client', dict(version=version, action='assign', ids=[mate], level='contributor', chat=True))
    s('stale share', 'PUT', access, 'client', dict(version=version, action='assign', ids=[mate], level='viewer'), expect=409)
    s('shared audits', 'GET', '/api/energy/shared', 'other')
    s('member accepts', 'PUT', access, 'other', dict(version=version + 1, action='accept'))
    s('member reads the form', 'GET', '/api/energy/audits/{audit}/form', 'other')
    s('member edits a view section', 'PUT', '/api/energy/audits/{audit}/form/1_Project_Site', 'other', dict(revision=0, cells={'D6': 'Mine'}), expect=403)
    s('member submits', 'POST', '/api/energy/audits/{audit}/submit', 'other', expect=404)
    s('block', 'POST', '/api/team/invite-1/block', 'client', False)
    s('blocked member', 'GET', '/api/energy/audits/{audit}/form', 'other', expect=404)
    s('unblock', 'POST', '/api/team/invite-1/unblock', 'client', False)
    s('unblocked member', 'GET', '/api/energy/audits/{audit}/form', 'other')
    s('unknown action', 'POST', '/api/team/invite-1/promote', 'client', False, expect=409)


def collaboration(stack, results):
    f = Flow(stack, results, 'collaboration')
    s, ident = f.step, stack.info['ident']
    other, reviewer = ident('user', 'client', 2), ident('user', 'reviewer', 1)
    body = dict(name='Shared Tower', certification_type='IGBC', project_type='Commercial', occupancy_type='owner',
                building_info={'built_up_area': 20000, 'area_unit': 'sq ft'}, location={'city': 'Pune'})
    s('create', 'POST', '/api/client/projects', 'client', body, save={'pid': 'id'})
    room = '/api/collaboration/{pid}'
    for part in ('', '/access', '/activity', '/agenda', '/draft-work', '/feed', '/library', '/messages', '/project-files', '/readiness', '/award/status', '/v1/passport'):
        s('owner ' + (part or 'room'), 'GET', room + part, 'client')
        s('stranger ' + (part or 'room'), 'GET', room + part, 'other', expect=404)
    s('invite', 'POST', room + '/invite', 'client', dict(email='client2@example.com', level='viewer'))
    s('invite again', 'POST', room + '/invite', 'client', dict(email='client2@example.com', level='viewer'))
    s('invite unknown', 'POST', room + '/invite', 'client', dict(email='nobody@example.com', level='viewer'), expect=422)
    s('pending member reads', 'GET', room, 'other', expect=404)
    s('shared list', 'GET', '/api/collaboration/shared', 'other')
    s('accept', 'POST', room + '/accept', 'other')
    s('accept twice', 'POST', room + '/accept', 'other', expect=409)
    s('invite an active member', 'POST', room + '/invite', 'client', dict(email='client2@example.com', level='viewer'), expect=409)
    s('member room', 'GET', room, 'other')
    s('viewer edits info', 'PUT', room + '/info', 'other', dict(name='Mine', city='Pune', version='x'), expect=403)
    s('room version', 'GET', room, 'client', save={'version': lambda d: d['version']})
    s('stale info', 'PUT', room + '/info', 'client', dict(name='Shared Tower 2', city='Mumbai', version='old'), expect=409)
    s('info', 'PUT', room + '/info', 'client', dict(name='Shared Tower 2', city='Mumbai', version='{version}'))
    s('make editor', 'PUT', room + f'/members/{other}?level=editor', 'client')
    s('member changes level', 'PUT', room + f'/members/{other}?level=editor', 'other', expect=403)
    say = room + '/messages'
    s('empty message', 'POST', say, 'client', dict(body=''), files={}, expect=422)
    s('message', 'POST', say, 'client', dict(body='Please add the drawings'), files={}, save={'mid': 'id'})
    s('task without date', 'POST', say, 'client', dict(body='Upload plan', kind='Action'), files={})
    s('meeting without date', 'POST', say, 'client', dict(body='Call', kind='Meeting'), files={}, expect=422)
    s('task', 'POST', say, 'client', dict(body='Upload plan', kind='Action', due='2027-03-01T10:00:00+05:30'), files={}, save={'task': 'id'})
    s('message with file', 'POST', say, 'other', dict(body='Plan'), files={'file': ('plan.pdf', pdf(), 'application/pdf')}, save={'filed': 'id'})
    s('message file', 'GET', say + '/{filed}/file', 'client')
    s('message file as stranger', 'GET', say + '/{filed}/file', 'reviewer', expect=404)
    look = '/api/uploads/evidence/preview/' + room.rsplit('/', 1)[1] + '/chat/'
    s('chat preview', 'GET', look + '{filed}', 'client')
    s('chat preview as member', 'GET', look + '{filed}?page=1', 'other')
    s('chat preview of a missing page', 'GET', look + '{filed}?page=2', 'client', expect=422)
    s('chat preview of a message without a file', 'GET', look + '{mid}', 'client', expect=404)
    s('chat preview as stranger', 'GET', look + '{filed}', 'reviewer', expect=404)
    s('receipts', 'PUT', room + '/receipts', 'other', dict(ids=['{mid}'], seen=True))
    s('finish task', 'PUT', room + '/tasks/{task}?done=true', 'other')
    s('unknown task', 'PUT', room + '/tasks/nope?done=true', 'client', expect=404)
    s('feed', 'GET', room + '/feed', 'client')
    s('agenda with closed', 'GET', room + '/agenda?closed=true', 'client')
    s('activity', 'GET', room + '/activity', 'client')
    s('library as member', 'GET', room + '/library', 'other', expect=403)
    s('library', 'GET', room + '/library', 'client')
    draft = room + '/draft-work'
    s('expert without confirmation', 'PUT', draft, 'client', dict(action='request_expert'), expect=422)
    s('expert', 'PUT', draft, 'client', dict(action='request_expert', confirmed=True, note='Prepare everything'))
    s('assign draft', 'POST', '/api/admin/portal/assign', 'manage', dict(project_id='{pid}', reviewer_id=reviewer))
    s('reviewer room', 'GET', room, 'reviewer')
    s('reviewer progress', 'PUT', draft, 'reviewer', dict(action='in_progress', note='Started'))
    s('reviewer asks', 'PUT', draft, 'reviewer', dict(action='awaiting_information', note='Confirm the area'))
    s('owner replies', 'PUT', draft, 'client', dict(action='reply', note='It is 20000'))
    s('owner allows submission', 'PUT', draft, 'client', dict(action='allow_submit', assignment_version=1, confirmed=True))
    s('owner denies submission', 'PUT', draft, 'client', dict(action='deny_submit', assignment_version=1))
    s('draft state', 'GET', draft, 'reviewer')
    s('assistance during expert work', 'PUT', room + '/assistance?enabled=false&assignment_version=1', 'client', expect=409)
    s('passport', 'GET', room + '/v1/passport', 'client')
    s('readiness', 'GET', room + '/readiness', 'client')
    s('portfolio', 'GET', '/api/collaboration/v1/portfolio', 'client')
    s('remove member', 'DELETE', room + f'/members/{other}', 'client')
    s('removed member', 'GET', room, 'other', expect=404)
    s('delete assigned project', 'DELETE', '/api/client/projects/{pid}', 'client', dict(confirmation='DELETE'), expect=409)


def leaving(stack, results):
    f = Flow(stack, results, 'leaving')
    s = f.step
    person = dict(name='Kavya Sharma', email='client2@example.com', designation='Architect', level='editor')
    audits = s('audits', 'GET', '/api/energy/audits', 'client')
    for n, reply in enumerate(audits):
        f.vars[n]['audit'] = next(row['id'] for row in reply.data if row['name'] in ('Untitled audit', 'Draft', '') or row['status'] == 'draft')
    s('remove', 'POST', '/api/team/invite-1/remove', 'client', False)
    s('removed member', 'GET', '/api/energy/audits/{audit}/form', 'other', expect=404)
    s('removed twice', 'POST', '/api/team/invite-1/remove', 'client', False, expect=404)
    s('invite again', 'POST', '/api/team', 'client', person)
    s('final team', 'GET', '/api/team', 'client')


# Last: this one changes the passwords of the shared accounts.
SCENARIOS = [register, administrators, workspace, team, collaboration, leaving, sessions]
