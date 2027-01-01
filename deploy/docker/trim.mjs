// Remove the editor plugin of the former hosting platform from the copied package files. The repository keeps its own.
import {readFileSync, writeFileSync} from "node:fs";

const plugin = "@emergentbase/visual-edits";
const change = (file, edit) => {
  const data = JSON.parse(readFileSync(file, "utf8"));
  edit(data);
  writeFileSync(file, JSON.stringify(data, null, 2) + "\n");
};
const drop = pack => ["dependencies", "devDependencies"].forEach(kind => pack[kind] && delete pack[kind][plugin]);
change("package.json", drop);
change("package-lock.json", lock => {
  const inside = `node_modules/${plugin}`;
  drop(lock.packages[""]);
  for (const name of Object.keys(lock.packages)) if (name === inside || name.startsWith(inside + "/")) delete lock.packages[name];
});
