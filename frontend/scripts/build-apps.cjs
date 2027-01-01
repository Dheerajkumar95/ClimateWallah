// Builds the site, the portal and the administration as separate releases.
//   node scripts/build-apps.cjs [app ...]        default: all three
// Result: build-apps/_apps/<app>/<release>/. A release never changes, and its files carry its name in their address,
// so several releases can lie next to each other. deploy/frontends.sh puts them on a server.
const {execFileSync, spawn} = require('node:child_process');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const out = path.resolve(process.env.CW_APPS_OUT || path.join(root, 'build-apps'));
const areas = require('../src/apps/areas.json');
const chosen = process.argv.slice(2).length ? process.argv.slice(2) : Object.keys(areas);
const unknown = chosen.filter(app => !(app in areas));
if (unknown.length) throw new Error(`Unknown application ${unknown}. Choose from ${Object.keys(areas)}.`);

const git = (...args) => execFileSync('git', args, {cwd: root, encoding: 'utf8'}).trim();
// Inside an image build there is no repository. Pass the commit then.
const commit = process.env.CW_COMMIT || git('rev-parse', 'HEAD');
if (!/^[0-9a-f]{12,40}$/.test(commit)) throw new Error('CW_COMMIT must be a commit id.');
const changed = !process.env.CW_COMMIT && git('status', '--porcelain', '--', '.') !== '';
require('dotenv').config({path: path.join(root, '.env')});
// Two builds of one commit with other settings are two releases.
const settings = Object.fromEntries(Object.entries(process.env).filter(([name]) => name.startsWith('REACT_APP_')).sort());
const mark = crypto.createHash('sha256').update(JSON.stringify(settings)).digest('hex').slice(0, 6);
const release = [commit.slice(0, 12), mark, ...(changed ? ['local'] : [])].join('-');

function build(app) {
  const target = path.join(out, '_apps', app, release);
  fs.rmSync(target, {recursive: true, force: true});
  const env = {...process.env, CW_APP: app, BUILD_PATH: target, PUBLIC_URL: `/_apps/${app}/${release}`,
    GENERATE_SOURCEMAP: process.env.GENERATE_SOURCEMAP || 'false'};
  return new Promise((resolve, reject) => {
    const log = [];
    const child = spawn(process.execPath, [require.resolve('@craco/craco/dist/bin/craco.js'), 'build'], {cwd: root, env});
    for (const stream of [child.stdout, child.stderr]) stream.on('data', part => log.push(part));
    child.on('error', reject);
    child.on('close', code => {
      if (code) return reject(new Error(`${app}:\n${Buffer.concat(log)}`));
      // Pictures of the public pages keep their old addresses and come from the site.
      if (app !== 'site') fs.rmSync(path.join(target, 'images'), {recursive: true, force: true});
      fs.writeFileSync(path.join(target, 'version.json'), JSON.stringify({app, release, commit, settings}, null, 2) + '\n');
      console.log(`built ${app} ${release}`);
      resolve();
    });
  });
}

(async () => {
  const queue = [...chosen];
  const lanes = os.availableParallelism() > 3 && os.freemem() > 6e9 ? queue.length : 1;
  await Promise.all(Array.from({length: lanes}, async () => { while (queue.length) await build(queue.shift()); }));
})().catch(error => { console.error(error.message); process.exit(1); });
