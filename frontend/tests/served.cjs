// Finds the file that the server sends for an address. Knows both forms: the single build and the separate applications.
const fs = require('node:fs');
const path = require('node:path');
const areas = require('../src/apps/areas.json');

module.exports = function served(root = process.env.BUILD || path.join(__dirname, '../build')) {
  root = path.resolve(root);
  const apps = path.join(root, '_apps');
  const split = fs.existsSync(apps);
  const home = app => {
    const releases = fs.readdirSync(path.join(apps, app)).filter(name => /^[0-9a-f]{12}-/.test(name));
    if (releases.length !== 1) throw new Error(`Expected one release of ${app} in ${root}, found ${releases.length}.`);
    return path.join(apps, app, releases[0]);
  };
  const homes = split && Object.fromEntries(Object.keys(areas).map(app => [app, home(app)]));
  return pathname => {
    const first = pathname.split('/')[1].toLowerCase();
    const app = Object.keys(areas).find(name => areas[name].includes(first)) || 'site';
    const file = path.join(split && pathname.startsWith('/images/') ? homes.site : root, pathname);
    if (file.startsWith(root + path.sep) && fs.statSync(file, {throwIfNoEntry: false})?.isFile()) return file;
    return path.join(split ? homes[app] : root, 'index.html');
  };
};
