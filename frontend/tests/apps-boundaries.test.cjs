// An application must not contain code of another one. Otherwise a change there would need two releases.
const test = require('node:test');
const assert = require('node:assert/strict');
const {reach, trail} = require('../scripts/app-graph.cjs');
const LOST = ['pages/NotFound.tsx']; // The only page that all three show, for an unknown address.
const FOREIGN = {
  site: /^(admin|portal|collaboration|workspace|energy|kyc|apps\/(portal|admin))\/.*\.tsx?$/, // The global styles are one set for all.
  portal: /^(admin|kyc\/admin|pages|apps\/(site|admin))\//,
  admin: /^(portal|pages|apps\/(site|portal))\//,
};
for (const [app, foreign] of Object.entries(FOREIGN)) test(`${app} holds only its own pages and shared code`, () => {
  const parts = reach(app);
  assert(parts.size > 50, 'The imports were not followed');
  const wrong = [...parts.keys()].filter(name => foreign.test(name) && !LOST.includes(name));
  assert.deepEqual(wrong.map(name => trail(parts, name)), []);
});
test('the global styles load before any other part', () => {
  for (const app of Object.keys(FOREIGN)) {
    const parts = [...reach(app).keys()];
    assert.equal(parts[1], 'apps/mount.tsx');
    assert.equal(parts.find(name => !name.startsWith('apps/')), 'theme/styles.ts');
  }
});
