// First download of the production build. Raise a limit only for a reason that is written in the pull request.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const root = path.resolve(process.argv[2] || path.join(__dirname, '../build'));
const LIMIT = {'.js': 185_000, '.css': 45_000};
const {entrypoints} = JSON.parse(fs.readFileSync(path.join(root, 'asset-manifest.json'), 'utf8'));
const total = {'.js': 0, '.css': 0};
for (const file of entrypoints) total[path.extname(file)] += zlib.gzipSync(fs.readFileSync(path.join(root, file)), {level: 9}).length;
for (const [kind, limit] of Object.entries(LIMIT))
  assert(total[kind] <= limit, `The first ${kind} download is ${total[kind]} bytes gzip, the limit is ${limit}.`);
console.log(`First download, gzip: ${total['.js']} bytes JavaScript, ${total['.css']} bytes CSS`);
