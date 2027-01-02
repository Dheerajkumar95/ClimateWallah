const {test} = require("node:test");
const assert = require("node:assert/strict");
const {clientOverview} = require("../src/workspace/clientOverview.ts");

const empty = {audits:[],projects:[],stats:{}};
test("empty portfolio hides both service summaries", () => {
  const view = clientOverview(empty);
  assert.equal(view.empty,true);
  assert.equal(view.energy || view.certification || view.bills,false);
});
test("certification-only portfolio surfaces requested changes without energy cards", () => {
  const project = {status:"changes_requested"};
  const view = clientOverview({...empty,projects:[project]});
  assert.equal(view.single,"projects");
  assert.deepEqual(view.corrections,[project]);
  assert.equal(view.attention,true);
  assert.equal(view.verified || view.energy || view.bills,false);
});
test("verified zero consumption is distinct from missing readings", () => {
  const stats = {expected_bills:1,confirmed_bills:1,total_kwh:0};
  const audit = {...empty,audits:[{}],stats};
  assert.equal(clientOverview(audit).single,"audits");
  assert.equal(clientOverview(audit).verified,true);
  assert.equal(clientOverview({...audit,stats:{...stats,total_kwh:null}}).verified,false);
  assert.equal(clientOverview({...audit,projects:[{status:"draft"}]}).single,null);
});
