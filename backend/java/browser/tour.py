"""Open every page of every role and compare what it shows. Desktop first, then the same page in a phone window."""
from pair import PHONE, WIDE

WEBSITE = ['/', '/about', '/services', '/projects', '/team', '/blog', '/contact', '/capability-profile', '/book', '/certification-finder', '/assessment',
           '/industries', '/resources', '/events', '/tools/ghg-calculator', '/legal/privacy', '/no-such-page', '/admin/login', '/portal/login',
           '/portal/forgot-password', '/portal/register', '/portal/join', '/portal/reviewer-register', '/portal/auditor-register', '/energy/verify/unknown']
DETAILS = {'/services': '/services/', '/projects': '/projects/', '/blog': '/blog/', '/industries': '/industries/'}
CONTENT = ['dashboard', 'homepage', 'about', 'services', 'projects', 'team', 'industries', 'methodology', 'certification-rules', 'assessment-questions',
           'assessment-results', 'certification-results', 'resources', 'partners', 'events', 'bookings', 'leads', 'blog', 'enquiries', 'media', 'capability',
           'settings', 'seo', 'legal', 'change-password', 'profile']
SOFTWARE = ['certification', 'energy', 'ai-settings', 'certification/projects', 'certification/clients', 'certification/reviewers', 'certification/checklists',
            'certification/types', 'certification/reviewer-applications', 'certification/billing', 'certification/audit', 'certification/access']


# Sections and pictures appear when they enter the window. Two frames at every position are enough for that on any machine.
SCROLL = """async () => {
  const frame = () => new Promise(done => requestAnimationFrame(done));
  for (let y = 0; y < document.body.scrollHeight; y += 400) { scrollTo({top: y, behavior: 'instant'}); await frame(); await frame(); await frame(); }
  scrollTo({top: 0, behavior: 'instant'}); await frame();
  await new Promise(done => setTimeout(done, document.body.scrollHeight > 1500 ? 900 : 100));
}"""


def look(world, actor, path, name=None):
    page = world.go(actor, path)
    page.evaluate(SCROLL)
    world.step(name or path, actor)
    page.set_viewport_size(PHONE)
    page.wait_for_timeout(150)
    page.evaluate(SCROLL)
    world.step((name or path) + ' (phone)', actor)
    page.set_viewport_size(WIDE)


def website(world):
    for path in WEBSITE:
        look(world, 'visitor', path)
        if path in DETAILS:
            link = world.pages['visitor'].locator(f'a[href^="{DETAILS[path]}"]')
            if link.count():
                look(world, 'visitor', link.first.get_attribute('href'), path + ' detail')


def client(world):
    ident, project = world.ident, world.ident('project', 1, 1, 2026)
    world.enter('client')
    for path in ('dashboard', 'projects', 'projects/new', 'projects/new/IGBC', 'energy', 'team', 'invoices', 'profile', f'projects/{project}'):
        look(world, 'client', '/portal/' + path)
    page = world.go('client', f'/portal/projects/{project}')
    for slug in page.locator('[data-testid^="overview-section-"]').evaluate_all("rows => rows.map(r => r.dataset.testid.slice(17))"):
        look(world, 'client', f'/portal/projects/{project}/assessment/{slug}')
    world.go('client', f'/portal/projects/{ident("project", 2, 1, 2026)}')
    world.step('project of another client', 'client')


def reviewer(world):
    world.enter('reviewer')
    for path in ('dashboard', 'assignments', 'account', 'invoices', 'profile', f'projects/{world.ident("project", 1, 1, 2026)}'):
        look(world, 'reviewer', '/reviewer/' + path)
    world.enter('auditor')
    for path in ('', '/account', '/energy', '/invoices', '/profile'):
        look(world, 'auditor', '/auditor' + path)


def administrator(actor, pages):
    def journey(world):
        world.enter(actor)
        for path in pages:
            look(world, actor, '/admin/' + path)
    return journey


QUIET = dict(storage=False)
PLAN = {
    'website': (website, QUIET), 'client pages': (client, {}), 'reviewer and auditor pages': (reviewer, {}),
    'super admin content pages': (administrator('root', CONTENT), QUIET), 'super admin software pages': (administrator('root', SOFTWARE), QUIET),
    'admin with full access': (administrator('manage', ['dashboard', *SOFTWARE]), QUIET), 'admin with view access': (administrator('view', ['dashboard', *SOFTWARE]), QUIET),
    'admin without modules': (administrator('none', ['dashboard', *SOFTWARE]), QUIET), 'admin with blocked actions': (administrator('blocked', SOFTWARE), QUIET),
}
