// Trace only modules reachable from the application entry. Never execute app code.
const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");
const ts = require("../../frontend/node_modules/typescript");
const root = path.resolve(__dirname, "../../frontend/src");
const destination = path.resolve(__dirname, "../../docs/phase01/frontend.json");
const seen = new Set();
const extensions = [".js", ".jsx", ".ts", ".tsx", ".mjs"];
const entries = new Set();
const lazy = new Set();

function follow(parent, specifier, dynamic) {
  if (!specifier.startsWith(".") && !specifier.startsWith("@/")) return;
  const base = specifier.startsWith("@/") ? path.resolve(root, specifier.slice(2))
    : path.resolve(path.dirname(parent), specifier);
  assert(base.startsWith(root + path.sep), "Import outside src: " + specifier);
  if (/\.(css|svg|png|json|webp|jpg)$/.test(base)) return;
  const candidates = [base, ...extensions.map(ext => base + ext),
    ...extensions.map(ext => path.join(base, "index" + ext))];
  const matches = candidates.filter(candidate => fs.statSync(candidate, {throwIfNoEntry:false})?.isFile());
  assert.equal(matches.length, 1, "Missing or ambiguous import " + specifier + " in " + parent);
  if (dynamic) lazy.add(path.relative(root, matches[0]));
  scan(matches[0]);
}

function scan(file) {
  if (seen.has(file)) return;
  seen.add(file);
  const ast = ts.createSourceFile(file, fs.readFileSync(file,"utf8"), ts.ScriptTarget.Latest);
  assert.equal(ast.parseDiagnostics.length, 0, "Syntax error in " + file);
  function visit(node) {
    if (ts.isImportDeclaration(node) || ts.isExportDeclaration(node)) {
      if (node.moduleSpecifier && !node.isTypeOnly && !node.importClause?.isTypeOnly)
        follow(file, node.moduleSpecifier.text, false);
    }
    if (ts.isCallExpression(node) && node.expression.kind === ts.SyntaxKind.ImportKeyword) {
      assert(ts.isStringLiteral(node.arguments[0]), "Review dynamic import in " + file);
      follow(file, node.arguments[0].text, true);
    }
    if (ts.isJsxSelfClosingElement(node) || ts.isJsxOpeningElement(node)) {
      if (node.tagName.getText(ast) === "Route") {
        const line = ast.getLineAndCharacterOfPosition(node.getStart(ast)).line;
        entries.add(path.relative(root, file) + ":" + (line + 1));
      }
    }
    ts.forEachChild(node, visit);
  }
  visit(ast);
}

scan(path.join(root, "index.tsx"));
// The separately built applications. They add only their entries and the page for unknown addresses.
for (const app of ["site", "portal", "admin"]) scan(path.join(root, "apps", app, "index.tsx"));
const modules = Array.from(seen, file => path.relative(root, file)).sort();
const report = {
  typed: modules.filter(file => /\.tsx?$/.test(file)),
  javascript: modules.filter(file => /\.jsx?$/.test(file)),
  esm: modules.filter(file => file.endsWith(".mjs")),
  lazy: [...lazy].sort(),
  routeElements: entries.size,
};
if (process.argv.includes("--write")) fs.writeFileSync(destination, JSON.stringify(report,null,2)+"\n");
else assert.deepEqual(report, JSON.parse(fs.readFileSync(destination,"utf8")), "Review frontend inventory changes");
console.log(Object.fromEntries(Object.entries(report).map(([k,v]) => [k,Array.isArray(v) ? v.length : v])));
