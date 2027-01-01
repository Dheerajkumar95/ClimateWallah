// Walks between the three applications in a real browser: links, sign-in, redirects, Back, two tabs and sign-out.
// Needs `npm run build:apps`. The server and its accounts are synthetic and listen on loopback only.
const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const served = require('./served.cjs')(process.env.BUILD || path.join(__dirname, '../build-apps'));

const people = {
  'client@example.com': {id: 'c1', role: 'client', name: 'Asha Client', email: 'client@example.com'},
  'desk@example.com': {id: 'a1', role: 'admin', name: 'Dev Admin', email: 'desk@example.com', super_admin: true},
};
const overview = {audits: [], projects: [], buildings: [], visits: [], actions: [], activity: [], monthly: [], period_label: '2026', stats: {}};
const kinds = {'.html': 'text/html', '.js': 'application/javascript', '.css': 'text/css', '.json': 'application/json', '.webp': 'image/webp', '.png': 'image/png', '.woff2': 'font/woff2'};
let person = null;
const server = http.createServer(async (request, reply) => {
  const {pathname} = new URL(request.url, 'http://loopback');
  let body = '';
  for await (const part of request) body += part;
  const json = (value, status = 200, headers = {}) => { reply.writeHead(status, {'content-type': 'application/json', ...headers}); reply.end(JSON.stringify(value)); };
  const time = Math.floor(Date.now() / 1000);
  if (!pathname.startsWith('/api/')) {
    const file = served(pathname);
    reply.writeHead(200, {'content-type': kinds[path.extname(file)] || 'application/octet-stream', 'cache-control': 'no-cache'});
    return reply.end(fs.readFileSync(file));
  }
  const call = pathname.slice(4);
  if (call === '/auth/login' || call === '/admin/auth/login') { person = people[JSON.parse(body).identifier]; return json(person); }
  if (call === '/auth/logout') { person = null; return json({}); }
  if (call === '/auth/csrf' || call === '/auth/refresh-csrf') return json({csrf_token: 'synthetic'});
  if (call === '/settings' || call === '/public/settings') return json({settings: {}, seo: {}});
  if (!person) return json({detail: 'Not signed in'}, 401);
  if (call === '/auth/refresh') return json({expires_at: time + 9e5, access_until: time + 9e5});
  if (call === '/auth/me') return json(person, 200, {'x-idle-until': time + 9e5, 'x-access-until': time + 9e5});
  if (call === '/workspace/dashboard') return json(overview);
  if (call === '/workspace/notifications') return json({items: [], unread_count: 0});
  return json({detail: 'Not part of this check'}, 404);
});

(async () => {
  await new Promise(done => server.listen(0, '127.0.0.1', done));
  const origin = `http://cw.localhost:${server.address().port}`;
  // Playwright switches off the page memory of Back and Forward. People have it, so this check needs it.
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH, ignoreDefaultArgs: ['--disable-back-forward-cache']});
  const errors = [];
  const open = async context => {
    const page = await context.newPage();
    page.setDefaultTimeout(10000);
    page.on('pageerror', error => errors.push(`${page.url()} ${error.message}`));
    return page;
  };
  // The page holds the script of exactly one application, and a mark tells whether the document was replaced.
  const app = page => page.evaluate(() => [...document.scripts].map(s => s.src.match(/_apps\/(\w+)\//)?.[1]).filter(Boolean)[0]);
  const mark = page => page.evaluate(() => { window.cwMark = true; });
  const marked = page => page.evaluate(() => !!window.cwMark);
  const at = async (page, address, name) => {
    await page.waitForURL(url => url.pathname === address, {waitUntil: 'commit'}); // A page from the page memory does not load again.
    await page.waitForFunction(() => document.readyState === 'complete');
    assert.equal(await app(page), name, `${address} must run in ${name}`);
  };
  try {
    const context = await browser.newContext({viewport: {width: 1366, height: 900}, reducedMotion: 'reduce'});
    await context.route(url => url.hostname !== 'cw.localhost', route => route.abort());
    const page = await open(context);

    await page.goto(origin + '/');
    await mark(page);
    await page.getByTestId('navbar-cta').first().click();
    await at(page, '/book', 'site');
    assert(await marked(page), 'A link inside the site must not load a new page');
    await page.getByTestId('navbar-login').first().click();
    await at(page, '/portal/login', 'portal');
    assert(!await marked(page), 'A link to another application loads its page');
    await page.goBack({waitUntil: 'commit'});
    await at(page, '/book', 'site');
    await page.goForward({waitUntil: 'commit'});
    await at(page, '/portal/login', 'portal');

    await page.getByTestId('login-email-input').fill('client@example.com');
    await page.getByTestId('login-password-input').fill('synthetic');
    await mark(page);
    await page.getByTestId('login-submit-btn').click();
    await at(page, '/portal/dashboard', 'portal');
    assert(await marked(page));
    await page.getByRole('link', {name: 'Visit website'}).click();
    await at(page, '/', 'site');
    assert.equal(await page.evaluate(() => document.body.className), '', 'The website must not keep the look of the workspace');
    await page.goBack({waitUntil: 'commit'});
    await at(page, '/portal/dashboard', 'portal');
    await page.getByText('Asha Client').first().waitFor();

    // The area of another role sends the person home. Back must not lead into a loop.
    await page.goto(origin + '/admin/certification');
    await at(page, '/portal/dashboard', 'portal');
    await page.goBack({waitUntil: 'commit'});
    await at(page, '/portal/dashboard', 'portal');

    for (const [address, name] of [['/portal/nothing/here', 'portal'], ['/admin/nothing/here', 'admin'], ['/nothing', 'site']]) {
      await page.goto(origin + address);
      await page.getByRole('link', {name: 'Back home'}).waitFor();
      assert.equal(await app(page), name);
    }
    await page.getByRole('link', {name: 'Back home'}).click();
    await at(page, '/', 'site');

    // The session ends while an earlier page rests in the page memory. Back must not show it to the next person.
    await page.goto(origin + '/portal/dashboard');
    await page.getByText('Asha Client').first().waitFor();
    await page.evaluate(() => addEventListener('pageshow', event => { if (event.persisted) sessionStorage.setItem('restored', 'yes'); }, {once: true}));
    await page.getByRole('link', {name: 'Visit website'}).click();
    await at(page, '/', 'site');
    person = null;
    await page.goBack({waitUntil: 'commit'});
    await at(page, '/portal/login', 'portal');
    assert.equal(await page.getByText('Asha Client').count(), 0);
    assert.equal(await page.evaluate(() => sessionStorage.getItem('restored')), 'yes', 'This check needs a page from the page memory');
    const second = await open(context);
    await second.goto(origin + '/portal/login');
    await second.getByTestId('login-email-input').waitFor();

    // Two applications in two tabs: sign-in, another account and sign-out reach the other one.
    await page.goto(origin + '/admin/login');
    await page.getByTestId('login-identifier').fill('desk@example.com');
    await page.getByTestId('login-password').fill('synthetic');
    await page.getByTestId('login-submit').click();
    await at(page, '/admin', 'admin');
    await second.waitForURL(url => url.pathname === '/admin', {waitUntil: 'commit'}); // The open sign-in page of the portal noticed it.
    assert.equal(await app(second), 'admin');
    await page.getByRole('link', {name: 'My profile'}).first().waitFor();
    person = null; // The session ends on the server, and somebody else signs in through the portal.
    await second.goto(origin + '/portal/login');
    await second.getByTestId('login-email-input').fill('client@example.com');
    await second.getByTestId('login-password-input').fill('synthetic');
    await second.getByTestId('login-submit-btn').click();
    await at(second, '/portal/dashboard', 'portal');
    await at(page, '/portal/dashboard', 'portal');
    await second.getByRole('button', {name: 'Open profile menu'}).click();
    await second.getByRole('button', {name: 'Sign out'}).click();
    await at(page, '/portal/login', 'portal');

    assert.deepEqual(errors, []);
    console.log(`Links, sign-in, redirects, Back and two tabs passed.`);
  } finally { await browser.close(); server.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
