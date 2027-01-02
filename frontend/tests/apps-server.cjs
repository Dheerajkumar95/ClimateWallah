// Serves built applications with the real Nginx file and rehearses release, failed release and rollback.
// Needs nginx, python3, curl and `npm run build:apps`. Everything lives in a temporary folder on loopback.
const assert = require('node:assert/strict');
const {execFileSync, spawn} = require('node:child_process');
const fs = require('node:fs');
const http = require('node:http');
const net = require('node:net');
const os = require('node:os');
const path = require('node:path');

const repo = path.resolve(__dirname, '../..');
const build = path.resolve(process.argv[2] || path.join(repo, 'frontend/build-apps'));
const areas = require('../src/apps/areas.json');
const work = fs.mkdtempSync(path.join(os.tmpdir(), 'cw-apps-'));
const served = path.join(work, 'served');

const get = (port, url) => new Promise((resolve, reject) => http.get({port, path: url, host: '127.0.0.1'}, reply => {
  const parts = [];
  reply.on('data', part => parts.push(part)).on('end', () => resolve({status: reply.statusCode, headers: reply.headers, body: Buffer.concat(parts).toString()}));
}).on('error', reject));
const freePort = () => new Promise(resolve => {
  const probe = net.createServer().listen(0, '127.0.0.1', () => { const {port} = probe.address(); probe.close(() => resolve(port)); });
});

(async () => {
  const port = await freePort();
  const tool = (args, extra = {}) => execFileSync('bash', [path.join(repo, 'deploy/frontends.sh'), ...args],
    {encoding: 'utf8', stdio: 'pipe', env: {...process.env, CW_FRONTENDS_DIR: served, CW_PUBLIC_URL: `http://127.0.0.1:${port}`, ...extra}});
  const refused = (args, text, extra) => assert.throws(() => tool(args, extra), error => text.test(error.stderr));
  const [release] = fs.readdirSync(path.join(build, '_apps/site'));

  // More releases of the administration, made from the first.
  const next = '0123456789ab-000000', broken = 'ba9876543210-000000';
  function copy(target, name) {
    const folder = path.join(work, target, '_apps/admin', name);
    fs.cpSync(path.join(build, '_apps/admin', release), folder, {recursive: true});
    for (const file of ['index.html', 'version.json', 'asset-manifest.json'])
      fs.writeFileSync(path.join(folder, file), fs.readFileSync(path.join(folder, file), 'utf8').replaceAll(release, name));
    return folder;
  }
  copy('second', next);
  const bad = copy('third', broken);

  const snippet = fs.readFileSync(path.join(repo, 'deploy/nginx-frontends.conf'), 'utf8').replace(/^root .*$/m, `root ${served};`);
  fs.writeFileSync(path.join(work, 'frontends.conf'), snippet);
  fs.writeFileSync(path.join(work, 'nginx.conf'), `daemon off; worker_processes 1; pid ${work}/pid; error_log stderr warn;
    ${process.getuid() === 0 ? 'user root;' : ''} events {}
    http {
      types { text/html html; text/css css; application/javascript js; application/json json; image/webp webp; image/png png; }
      access_log off; client_body_temp_path ${work}/a; proxy_temp_path ${work}/b; fastcgi_temp_path ${work}/c; uwsgi_temp_path ${work}/d; scgi_temp_path ${work}/e;
      server { listen 127.0.0.1:${port}; add_header X-Frame-Options DENY; location ^~ /api/ { return 418; } include ${work}/frontends.conf; }
    }`);
  const nginx = spawn('nginx', ['-e', 'stderr', '-p', work, '-c', path.join(work, 'nginx.conf')], {stdio: ['ignore', 'inherit', 'inherit']});
  try {
    for (let n = 0; ; n++) {
      try { await get(port, '/'); break; } catch (error) { if (n > 50) throw error; await new Promise(done => setTimeout(done, 100)); }
    }
    tool(['install', build]);
    assert.match(tool(['install', build]), /already installed/);
    assert.equal((await get(port, '/')).status, 404, 'Installing must not make anything live');
    for (const app of Object.keys(areas)) tool(['activate', app, release]);

    const shows = async (url, app, name = release) => {
      const page = await get(port, url);
      assert.equal(page.status, 200, url);
      assert(page.body.includes(`src="/_apps/${app}/${name}/`), `${url} must open ${app} ${name}`);
      assert.match(page.headers['cache-control'], /no-cache/, url);
      assert.equal(page.headers['x-frame-options'], 'DENY', 'Headers of the server block must stay');
      return page.body;
    };
    for (const [app, paths] of Object.entries(areas)) for (const name of paths)
      for (const url of [`/${name}`, `/${name}/`, `/${name}/a/b?c=1`, `/${name.toUpperCase()}/login`]) await shows(url, app);
    for (const url of ['/', '/about', '/services/energy', '/legal/privacy', '/energy/verify/abc', '/administration', '/portals', '/blog/v1.2', '/no-such-page'])
      await shows(url, 'site');
    assert.equal((await get(port, '/api/health')).status, 418, 'The API keeps its own rule');

    const script = (await shows('/admin', 'admin')).match(/src="([^"]+)"/)[1];
    assert.match((await get(port, script)).headers['cache-control'], /max-age=31536000/);
    assert.equal((await get(port, '/images/img.webp')).headers['content-type'], 'image/webp');
    for (const url of ['/images/none.webp', '/static/js/main.js', '/_apps/admin/none/main.js', '/favicon.ico']) assert.equal((await get(port, url)).status, 404, url);

    // Release only the administration. The others stay, and a page that is already open can load its parts.
    const live = async app => JSON.parse((await get(port, `/_apps/${app}/current/version.json`)).body).release;
    tool(['install', path.join(work, 'second')]);
    assert.equal(await live('admin'), release);
    tool(['activate', 'admin', next]);
    await shows('/admin/login', 'admin', next);
    await shows('/portal/login', 'portal');
    await shows('/', 'site');
    assert.equal((await get(port, script)).status, 200, 'Parts of the release before must stay');

    const began = Date.now();
    tool(['rollback', 'admin']);
    const took = Date.now() - began;
    await shows('/admin/login', 'admin');
    tool(['rollback', 'admin']);
    await shows('/admin/login', 'admin', next);

    // An incomplete release never goes live, and one that does not answer is taken back by itself.
    tool(['install', path.join(work, 'third')]);
    const scripts = path.join(served, '_apps/admin', broken, 'static/js');
    fs.unlinkSync(path.join(scripts, fs.readdirSync(scripts).find(name => /^main\..*js$/.test(name))));
    refused(['activate', 'admin', broken], /incomplete/);
    refused(['activate', 'admin', release], /is live again/, {CW_PUBLIC_URL: `http://127.0.0.1:${port}/static`});
    assert.equal(await live('admin'), next);
    assert.match(tool(['status']), new RegExp(`admin: live ${next}, before ${release}`));

    refused(['activate', 'admin', '../site'], /not the name of a release/);
    refused(['activate', 'other', release], /Unknown application/);
    fs.unlinkSync(path.join(bad, 'index.html'));
    refused(['install', path.join(work, 'third')], /incomplete/);

    refused(['prune', 'admin', '1'], /at least 3/);
    const later = ['a', 'b', 'c'].map(letter => `${letter}00000000000-000000`);
    for (const name of later) { copy(`more-${name}`, name); tool(['install', path.join(work, `more-${name}`)]); }
    tool(['prune', 'admin', '3']);
    const kept = fs.readdirSync(path.join(served, '_apps/admin')).filter(name => /^[0-9a-f]{12}-/.test(name));
    assert.deepEqual(kept.sort(), [...later, next, release].sort(), 'The three newest, the live one and the one before it stay');
    console.log(`Addresses, caching, release, failed release and rollback passed. A rollback with its check took ${took} ms.`);
  } finally {
    nginx.kill();
  }
})().finally(() => fs.rmSync(work, {recursive: true, force: true}));
