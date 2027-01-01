// Names the applications that need a new release since a commit:  node scripts/changed-apps.cjs <commit>
const {execFileSync} = require('node:child_process');
const path = require('node:path');
const {reach} = require('./app-graph.cjs');
const areas = require('../src/apps/areas.json');
const base = process.argv[2];
if (!base) throw new Error('Name the commit of the live release. It is in version.json.');
const files = execFileSync('git', ['diff', '--name-only', '--no-renames', '--relative', base, '--', '.'], {cwd: path.resolve(__dirname, '..'), encoding: 'utf8'}).split('\n').filter(Boolean);
// A deleted file matters only through the file that stopped importing it. Tailwind reads all sources, so a class that is new anywhere
// enters the stylesheet of every application. It has no effect where nothing uses it, and the page looks the same without it.
const every = files.filter(file => /^(public\/|package(-lock)?\.json$|tailwind\.config|postcss\.config|craco\.config|tsconfig|scripts\/build-apps)/.test(file));
for (const app of Object.keys(areas)) {
  const parts = reach(app);
  const own = files.filter(file => file.startsWith('src/') && parts.has(file.slice(4)));
  const why = every.filter(file => app === 'site' || !file.startsWith('public/images/')).concat(own);
  if (why.length) console.log(`${app}\t${why.length} files, first ${why[0]}`);
}
