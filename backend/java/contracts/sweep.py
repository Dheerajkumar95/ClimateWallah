"""Call every legacy operation as every kind of account, on both implementations."""
import re
from concurrent.futures import ThreadPoolExecutor

from compare import replies

PEOPLE = (None, 'client', 'other', 'reviewer', 'reviewer2', 'auditor', 'root', 'manage', 'view', 'none', 'blocked')
# These calls change the session that the sweep itself uses. The session scenario covers them.
SESSION = {'POST /api/auth/logout', 'POST /api/admin/auth/logout', 'POST /api/auth/refresh', 'GET /api/auth/refresh-csrf',
           'POST /api/admin/auth/change-password'}


def catalog(stack):
    """Fixture value for each path parameter of each operation."""
    ident, db = stack.info['ident'], stack.old
    project, audit = ident('project', 1, 1, 2026), ident('audit', 1, 1, 2025)
    first = lambda name, key='id', **query: str((db[name].find_one(query) or {}).get(key, 'missing'))
    fixed = {'project_id': project, 'pid': project, 'client_id': ident('user', 'client', 1), 'reviewer_id': ident('user', 'reviewer', 1),
             'certification_code': 'IGBC', 'project_type': 'Commercial', 'code': 'IGBC', 'order_id': 'order-1', 'internal_id': 'order-1',
             'lid': 'lead-1', 'eid': 'enquiry-1', 'bid': 'booking-1', 'earning_id': 'earning-1', 'payout_id': 'payout-1', 'mid': 'message-1',
             'uid': ident('user', 'client', 2), 'notification_id': first('notifications', user_id=ident('user', 'client', 1))}
    category = stack.old.certification_projects.find_one({'id': project})['template_snapshot']['categories'][0]

    def value(route, name):
        if route.startswith('/api/access/'):
            return 'admin-view'
        if route.startswith('/api/energy/auditors/'):
            return ident('user', 'auditor', 1) if name == 'id' else 'missing'
        if route.startswith('/api/energy/audits/'):
            return {'id': audit, 'bid': first('energy_bills', audit_id=audit), 'aid': first('energy_actions', audit_id=audit),
                    'vid': first('energy_visits', audit_id=ident('audit', 1, 1, 2026)), 'rid': first('energy_reviews', audit_id=audit),
                    'section_id': '1_Project_Site'}.get(name, 'missing')
        if route == '/api/energy/auditor/notifications/{id}/read':
            return first('notifications', user_id=ident('user', 'auditor', 1))
        if route.startswith('/api/reviewer/notifications/'):
            return first('notifications', user_id=ident('user', 'reviewer', 1))
        if route.startswith('/api/reviewer/invoices/') or route.startswith('/api/reviewer/payments/'):
            return 'order-3'
        if route == '/api/energy/verify/{rid}':
            return first('energy_reviews')
        if route == '/api/team/{mid}/{action}':
            return {'mid': 'invite-1', 'action': 'edit'}[name]
        if name == 'coll':
            return 'services'
        if name == 'item_id':
            return first(route.split('/')[3])
        if name == 'rid' and 'resources' in route:
            return first('resources')
        if name == 'slug':
            if 'assessment' in route:
                return category['slug']
            if 'legal' in route:
                return 'privacy-policy'
            return first({'blogs': 'blog_posts'}.get(route.split('/')[3], route.split('/')[3]), 'slug')
        if name in ('section_id',):
            return category['id']
        if name == 'key':
            return category['criteria'][0]['id']
        return fixed.get(name, 'missing')
    return value


def fill(route, choose):
    return re.sub(r'\{([^}:]+)[^}]*\}', lambda m: choose(route, m[1]), route)


def run(stack, note):
    """GETs use real records. Writes use an empty body, first on an unknown record and then on a real one."""
    value = catalog(stack)
    missing = lambda route, name: value(route, name) if name in ('coll', 'project_type', 'certification_code', 'action') else 'unknown-record'
    known = frozenset(known_ids(stack))
    pool = ThreadPoolExecutor(2)
    for key in sorted(stack.inventory['fastapi'], key=lambda k: (k.split()[1], k)):
        method, route = key.split(' ', 1)
        if key in SESSION:
            continue
        cases = [('unknown', fill(route, missing))] if '{' in route else []
        if method == 'GET' or '{' not in route:
            cases.append(('fixture', fill(route, value)))
        for label, path in cases:
            for actor in PEOPLE:
                body = None if method in ('GET', 'DELETE') else {}
                a, b = pool.map(lambda side: side.send(method, path, actor, body), (stack.legacy, stack.spring))
                note(key, f'{label} as {actor or "anonymous"}', actor, a, b, refusals(a, b, known))
            if method != 'GET':
                a, b = pool.map(lambda side: side.send(method, path, 'root', body, csrf=False), (stack.legacy, stack.spring))
                note(key, f'{label} without CSRF header', None, a, b, replies(a, b, known))
    pool.shutdown()


def refusals(a, b, known):
    """These probes are invalid on purpose. Two refusals of one request can name different rules, because the order of the checks
    differs. A 401 is not included: the pages use it to renew the session."""
    codes = {400, 403, 404, 409, 422}
    if a.status != b.status and a.status in codes and b.status in codes:
        return [('check order', (a.status, b.status))]
    return replies(a, b, known)


def known_ids(stack):
    def walk(value):
        if isinstance(value, dict):
            for item in value.values():
                yield from walk(item)
        elif isinstance(value, list):
            for item in value:
                yield from walk(item)
        elif isinstance(value, str) and 8 < len(value) < 70:
            yield value
    for name in stack.old.list_collection_names():
        if name == 'auth_sessions':
            continue
        for row in stack.old[name].find({}, {'template_snapshot': 0}):
            yield from walk(row)
