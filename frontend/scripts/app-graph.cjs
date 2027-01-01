// Every source file that an application contains, found by following its imports. Application code is never run.
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const src = path.resolve(__dirname, '../src');
const endings = ['', '.ts', '.tsx', '/index.ts', '/index.tsx'];

function imports(file) {
  if (file.endsWith('.css')) return [...fs.readFileSync(file, 'utf8').matchAll(/(?:@import|url\()\s*["']?(\.[^"')]+)/g)].map(match => match[1]);
  if (!/\.tsx?$/.test(file)) return [];
  // Types leave no trace in a build, but a changed type can still break it, so they count too.
  return ts.preProcessFile(fs.readFileSync(file, 'utf8'), true, true).importedFiles.map(item => item.fileName);
}

/** Map from each file to the file that imports it first. */
exports.reach = app => {
  const from = new Map([[`apps/${app}/index.tsx`, null]]);
  for (const name of from.keys()) for (const target of imports(path.join(src, name))) {
    if (!/^(\.|@\/)/.test(target)) continue;
    const base = target.startsWith('@/') ? path.join(src, target.slice(2)) : path.resolve(src, path.dirname(name), target);
    const found = endings.map(ending => base + ending).find(file => fs.statSync(file, {throwIfNoEntry: false})?.isFile());
    if (!found) throw new Error(`${name}: ${target} was not found`);
    const key = path.relative(src, found);
    if (!from.has(key)) from.set(key, name);
  }
  return from;
};
exports.trail = (from, name) => { const steps = []; for (let at = name; at; at = from.get(at)) steps.unshift(at); return steps.join(' > '); };
