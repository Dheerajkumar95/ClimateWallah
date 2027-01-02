"""Website content, forms, tools, checklists and commercial settings."""
from flow import Flow
from scenarios import pdf, png

CONTENT = {
    'services': dict(title='Water Audit Service', summary='Short', status='published', active=True, display_order=9),
    'projects': dict(title='Contract Tower Retrofit', category='Office', location='Pune', status='published', active=True, featured=True),
    'team_members': dict(name='Meera Joshi', designation='Engineer', active=True, display_order=9),
    'blog_posts': dict(title='Daylight Basics', category='Design', content='<p>Text</p>', status='published', tags=['light']),
    'industries': dict(title='Data Centres', active=True, display_order=9),
    'methodology_steps': dict(title='Measure', active=True, display_order=9),
    'resources': dict(title='Checklist Guide', category='Guides', status='published', file_url='https://example.test/a.pdf', require_lead=True),
    'partners': dict(name='Sample Partner', active=True, display_order=9),
    'events': dict(title='Open Day', event_date='2027-05-01', active=True),
    'certification_rules': dict(name='Sample Rule', weight=2, active=True),
    'assessment_questions': dict(question='Do you track water use?', options=[dict(label='Yes', score=5), dict(label='No', score=0)], active=True, display_order=99),
}
PUBLIC = {'services': '/api/public/services', 'projects': '/api/public/projects', 'team_members': '/api/public/team', 'blog_posts': '/api/public/blogs',
          'industries': '/api/public/industries', 'methodology_steps': '/api/public/methodology', 'resources': '/api/public/resources',
          'partners': '/api/public/partners', 'events': '/api/public/events'}


def content(stack, results):
    f = Flow(stack, results, 'content')
    s, routes = f.step, stack.inventory['fastapi']
    for name, row in CONTENT.items():
        base = '/api/admin/' + name
        s(f'{name}: delegated administrator', 'POST', base, 'manage', row, expect=403)
        s(f'{name}: create', 'POST', base, 'root', row, save={'id': 'id'})
        s(f'{name}: create again', 'POST', base, 'root', row, save={'second': 'id'})
        s(f'{name}: read', 'GET', base + '/{id}', 'root')
        s(f'{name}: update', 'PUT', base + '/{id}', 'root', dict(row, display_order=7))
        s(f'{name}: update unknown', 'PUT', base + '/nope', 'root', row, expect=404)
        s(f'{name}: order', 'PATCH', base + '/reorder/apply', 'root', dict(ids=['{second}', '{id}']))
        if name in PUBLIC:
            s(f'{name}: website', 'GET', PUBLIC[name])
            if 'title' in row and 'GET ' + PUBLIC[name] + '/{slug}' in routes:
                s(f'{name}: page', 'GET', PUBLIC[name] + '/' + row['title'].lower().replace(' ', '-'))
                s(f'{name}: unknown page', 'GET', PUBLIC[name] + '/nope', expect=404)
        s(f'{name}: search', 'GET', base + '?search=Sample', 'root')
        s(f'{name}: delete', 'DELETE', base + '/{second}', 'root')
        s(f'{name}: deleted', 'GET', base + '/{second}', 'root', expect=404)
    s('order unknown collection', 'PATCH', '/api/admin/users/reorder/apply', 'root', dict(ids=[]), expect=400)
    s('download', 'GET', '/api/public/resources', save={'rid': lambda d: d['items'][-1]['id']})
    s('download with contact', 'POST', '/api/public/resources/{rid}/download', None, dict(name='Asker', email='Ask@Example.com'))
    for slug in ('about', 'homepage', 'seo_settings', 'website_settings'):
        s(slug, 'PUT', '/api/admin/' + slug, 'root', dict(title='Sample ' + slug, note='Edited'))
        s(slug + ' refused', 'PUT', '/api/admin/' + slug, 'client', dict(title='x'), expect=401)
    s('legal', 'PUT', '/api/admin/legal/privacy', 'root', dict(title='Privacy', content='<p>Text</p>'))
    s('image', 'POST', '/api/admin/uploads', 'root', {}, files={'file': ('a.png', png(), 'image/png')}, save={'mid': 'id', 'url': 'url'})
    s('image type', 'POST', '/api/admin/uploads', 'root', {}, files={'file': ('a.txt', b'x', 'text/plain')}, expect=400)
    s('media list', 'GET', '/api/admin/media', 'root') if 'GET /api/admin/media' in routes else None
    s('delete image', 'DELETE', '/api/admin/uploads/{mid}', 'root')
    s('document', 'POST', '/api/admin/uploads/document', 'root', {}, files={'file': ('a.pdf', pdf(), 'application/pdf')})
    s('document type', 'POST', '/api/admin/uploads/document', 'root', {}, files={'file': ('a.txt', b'x', 'text/plain')}, expect=400)


def forms(stack, results):
    f = Flow(stack, results, 'forms')
    s = f.step
    person = dict(name='Asker', email='Ask@Example.com', phone='9876543210', company='Works')
    s('enquiry', 'POST', '/api/public/enquiries', None, dict(person, subject='Audit', message='Please call me'))
    s('enquiry too short', 'POST', '/api/public/enquiries', None, dict(person, message='x'), expect=422)
    s('booking', 'POST', '/api/public/bookings', None, dict(person, service='Audit', preferred_date='2027-02-01', preferred_time='10:00'))
    s('assessment questions', 'GET', '/api/public/assessment/questions') if 'GET /api/public/assessment/questions' in stack.inventory['fastapi'] else None
    s('assessment', 'POST', '/api/public/assessment', None, dict(person, answers={}))
    s('certification finder', 'POST', '/api/public/certification-finder', None, dict(person, building_type='Office', priorities=['Energy']))
    s('carbon', 'POST', '/api/tools/ghg/calculate', None, dict(organization='Works', entries={}))
    s('carbon list', 'GET', '/api/tools/ghg/admin/calculations?page=1&limit=1', 'root')
    for kind, one in (('leads', 'lead-1'), ('enquiries', 'enquiry-1'), ('bookings', 'booking-1')):
        base = '/api/admin/' + kind
        s(kind + ' first page', 'GET', base + '?page=1&limit=2', 'root')
        s(kind + ' second page', 'GET', base + '?page=2&limit=2', 'root')
        s(kind + ' by status', 'GET', base + '?status=New', 'root')
        s(kind + ' search', 'GET', base + '?search=ask', 'root')
        s(kind + ' search with pattern text', 'GET', base + '?search=%2B%5B', 'root', expect=500)
        s(kind + ' update', 'PATCH', base + '/' + one, 'root', dict(status='Contacted', admin_note='Called'))
        s(kind + ' update unknown', 'PATCH', base + '/nope', 'root', dict(status='Contacted'), expect=404)
        s(kind + ' delegated', 'DELETE', base + '/' + one, 'manage', expect=403)
        s(kind + ' delete', 'DELETE', base + '/' + one, 'root')
    for name in ('assessment-results', 'certification-results'):
        s(name, 'GET', '/api/admin/' + name + '?page=1&limit=1', 'root')


def overview(stack, results):
    f = Flow(stack, results, 'overview')
    s = f.step
    base = '/api/admin/overview'
    for actor in ('root', 'manage', 'view'):
        for period in ('7', '30', '12m'):
            s(period, 'GET', f'{base}?period={period}', actor, expect=200)
    s('none', 'GET', base, 'none')
    s('client', 'GET', base, 'client', expect=401)
    s('unknown period', 'GET', base + '?period=5y', 'root', expect=422)
    s('cards', 'PUT', base + '/cards', 'root', dict(cards=['client', 'total']))
    s('unknown card', 'PUT', base + '/cards', 'root', dict(cards=['nope']), expect=422)
    s('cards without csrf', 'PUT', base + '/cards', 'root', dict(cards=['client', 'total']), csrf=False, expect=403)


def settings(stack, results):
    f = Flow(stack, results, 'settings')
    s = f.step
    kinds = '/api/admin/portal/certification-types'
    row = dict(code='SMPL', name='Sample system', price_multiplier=1.5, display_order=50)
    s('types', 'GET', kinds, 'manage')
    s('type multiplier', 'POST', kinds, 'manage', dict(row, price_multiplier=0), expect=422)
    s('type view only', 'POST', kinds, 'view', row, expect=403)
    s('type', 'POST', kinds, 'manage', row)
    s('type twice', 'POST', kinds, 'manage', row, expect=409)
    s('public type', 'GET', '/api/public/certification-types/SMPL')
    s('update type', 'PUT', kinds + '/SMPL', 'manage', dict(row, name='Sample system 2', active=False))
    s('inactive type', 'GET', '/api/public/certification-types/SMPL', expect=404)
    s('update unknown type', 'PUT', kinds + '/NOPE', 'manage', dict(row, code='NOPE'), expect=404)
    lists = '/api/admin/portal/checklists'
    first = s('checklist', 'GET', lists + '/IGBC/Commercial', 'manage')[0].data
    template = first.get('template') or first
    s('unknown checklist', 'GET', lists + '/NOPE/Commercial', 'manage', expect=404)
    s('empty checklist', 'PUT', lists + '/IGBC/Commercial', 'manage', dict(template=dict(categories=[])), expect=400)
    s('checklist without sections', 'PUT', lists + '/IGBC/Commercial', 'manage', dict(template=dict(name='Empty', categories=[])), expect=400)
    s('save checklist', 'PUT', lists + '/IGBC/Commercial', 'manage', dict(template=template))
    s('checklist by blocked administrator', 'POST', lists + '/IGBC/Commercial/publish', 'blocked', expect=403)
    s('publish checklist', 'POST', lists + '/IGBC/Commercial/publish', 'manage')
    s('publish again', 'POST', lists + '/IGBC/Commercial/publish', 'manage')
    s('published checklist', 'GET', lists + '/IGBC/Commercial', 'manage')
    s('old address', 'GET', lists + '/Commercial', 'manage')
    s('publish without draft', 'POST', lists + '/IGBC/Hotel/publish', 'manage', expect=404)
    s('guide', 'POST', '/api/admin/portal/checklist-guides', 'manage', {}, files={'file': ('guide.pdf', pdf(), 'application/pdf')}, save={'guide': 'guide_id'})
    s('guide type', 'POST', '/api/admin/portal/checklist-guides', 'manage', {}, files={'file': ('guide.exe', b'x', 'application/octet-stream')}, expect=422)
    s('read guide', 'GET', '/api/checklist-guides/{guide}', 'manage')
    s('delete type', 'DELETE', kinds + '/SMPL', 'manage')
    s('delete type twice', 'DELETE', kinds + '/SMPL', 'manage')
    billing = '/api/admin/portal/billing-settings'
    now = s('billing', 'GET', billing, 'manage')[0].data
    now = {k: v for k, v in now.items() if k not in ('paid_mode', 'gateway')}
    s('billing view only', 'PUT', billing, 'view', now, expect=403)
    s('negative price', 'PUT', billing, 'manage', dict(gst_rate=-1), expect=403)
    s('negative tax', 'PUT', billing, 'root', dict(gst_rate=-1), expect=400)
    s('prices by delegated administrator', 'PUT', billing, 'manage', dict(gst_rate=12), expect=403)
    s('save billing', 'PUT', billing, 'root', dict(gst_rate=12, reviewer_project_earning_paise=30000))
    s('billing saved', 'GET', billing, 'manage')
    s('client billing', 'GET', billing, 'client', expect=403)
    s('audit log', 'GET', '/api/admin/portal/audit-logs?limit=5', 'manage')


SCENARIOS = [settings, forms, content, overview]
