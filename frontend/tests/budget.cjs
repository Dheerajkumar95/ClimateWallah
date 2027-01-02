// First download of the production build. Raise a limit only for a reason that is written in the pull request.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const served = require('./served.cjs')(process.argv[2]);
const LIMIT = {site: {'.js': 185_000, '.css': 45_000}, portal: {'.js': 135_000, '.css': 45_000}, admin: {'.js': 135_000, '.css': 45_000}};
const pages = {site: '/', portal: '/portal/login', admin: '/admin/login'};
const homes = new Map(Object.entries(pages).map(([app, page]) => [path.dirname(served(page)), app]).reverse());
for (const [root, app] of [...homes].reverse()) {
  const {entrypoints} = JSON.parse(fs.readFileSync(path.join(root, 'asset-manifest.json'), 'utf8'));
  const total = {'.js': 0, '.css': 0};
  for (const file of entrypoints) total[path.extname(file)] += zlib.gzipSync(fs.readFileSync(path.join(root, file)), {level: 9}).length;
  for (const [kind, limit] of Object.entries(LIMIT[app]))
    assert(total[kind] <= limit, `The first ${kind} download of ${app} is ${total[kind]} bytes gzip, the limit is ${limit}.`);
  console.log(`First download of ${homes.size > 1 ? app : 'the single build'}, gzip: ${total['.js']} bytes JavaScript, ${total['.css']} bytes CSS`);
}
