// WCAG 2.0 and 2.1, A and AA rules of axe-core on every public and sign-in address. Production bundle, synthetic API replies.
const {chromium} = require('playwright');
const fs = require('node:fs');
const path = require('node:path');
const axe = fs.readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const root = process.env.BUILD || path.join(__dirname, '../build');
const PAGES = ['/', '/about', '/services', '/projects', '/team', '/blog', '/contact', '/capability-profile', '/book', '/certification-finder', '/assessment',
  '/industries', '/resources', '/events', '/tools/ghg-calculator', '/legal/privacy', '/no-such-page', '/admin/login', '/portal/login',
  '/portal/forgot-password', '/portal/register', '/portal/reviewer-register', '/portal/auditor-register'];
// A brand name has no contrast requirement (WCAG 1.4.3). It is the large faint wordmark at the end of the site.
const BRAND = /RESILIENT EARTH\s*<\/div>/;
const item = {id: 'one', slug: 'one', title: 'Example', name: 'Example', category: 'Energy', location: 'Delhi', icon: 'leaf', short_description: 'Example text',
  description: 'Example text', excerpt: 'Example text', text: 'How do you measure energy use?', options: [{label: 'Monthly'}, {label: 'Never'}]};
function reply(url) {
  if (url.startsWith('/api/auth/')) return {status: 401, json: {detail: 'Not signed in'}};
  if (url === '/api/tools/ghg/factors') return {json: {source: 'Example', scopes: [{id: 'scope1', name: 'Scope 1 — Direct', description: 'Fuel',
    activities: [{id: 'diesel', name: 'Diesel', unit: 'litres', factor: 2.5}]}]}};
  if (url === '/api/settings') return {json: {settings: {primary_phone: '+91 90000 00000', primary_email: 'desk@example.org', linkedin_url: 'https://example.org', cin: 'U00000'}, seo: {}}};
  if (/\/(homepage|about|capability-profile|legal\/\w+)$/.test(url)) return {json: {values: ['Care'], credentials: ['LEED'], collaborations: ['Example']}};
  if (/\/(projects|blogs|resources|events)$/.test(url)) return {json: {items: [item], upcoming: [item], past: [{...item, id: 'two'}], categories: ['Energy'], locations: ['Delhi'], total: 1}};
  return {json: [item]};
}
(async () => {
  const browser = await chromium.launch({executablePath: process.env.CHROME_PATH});
  const failures = [];
  let checked = 0;
  try {
    for (const viewport of [{width: 1366, height: 768}, {width: 390, height: 844}]) {
      const context = await browser.newContext({viewport, reducedMotion: 'reduce'});
      await context.route('**/*', route => {
        const url = new URL(route.request().url());
        if (url.hostname !== 'localhost') return route.abort();
        if (url.pathname.startsWith('/api/')) return route.fulfill(reply(url.pathname));
        const file = path.join(root, url.pathname);
        return route.fulfill({path: fs.existsSync(file) && fs.statSync(file).isFile() ? file : path.join(root, 'index.html')});
      });
      const page = await context.newPage();
      page.on('pageerror', error => failures.push(`${page.url()} ${error.message}`));
      for (const address of PAGES) {
        await page.goto('http://localhost:3000' + address);
        await page.waitForLoadState('networkidle');
        await page.waitForFunction(() => document.body.innerText.trim().length > 60 && !document.body.innerText.includes('Opening page…'),
          null, {timeout: 10000}).catch(() => failures.push(`${address} at ${viewport.width}: the page stayed empty`));
        // Sections fade in when they enter the window. Text that is still transparent is not checked.
        await page.evaluate(async () => { for (let y = 0; y < document.body.scrollHeight; y += 300) { scrollTo(0, y); await new Promise(done => setTimeout(done, 40)); } });
        await page.waitForTimeout(900);
        await page.evaluate(axe);
        const found = await page.evaluate(() => window.axe.run(document, {runOnly: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'], resultTypes: ['violations']}));
        for (const {id, nodes} of found.violations) for (const node of nodes)
          if (!BRAND.test(node.html)) failures.push(`${address} at ${viewport.width}: ${id} ${node.html.slice(0, 160)}`);
        checked++;
      }
      await context.close();
    }
  } finally { await browser.close(); }
  if (failures.length) { console.error([...new Set(failures)].join('\n')); process.exit(1); }
  console.log(`${checked} pages checked, no finding.`);
})();
