const {test} = require('node:test');
const assert = require('node:assert/strict');
const {principalSchema} = require("../src/lib/principal.ts");
test('session retains role-specific attributes from the server', () => {
  for (const role of ['client','admin','reviewer','auditor']) {
    const user = {id:'test',role,super_admin:role==='admin',email:null,organization:'demo'};
    assert.deepEqual(principalSchema.parse(user),user);
  }
});
test('invalid sessions do not become authenticated users', () => {
  for (const invalid of [null,false,{}, {role:'admin',id:''},{id:'x',role:'invalid'},
    {id:'x',role:'admin',super_admin:'false'}]) {
    assert.equal(principalSchema.safeParse(invalid).success,false);
  }
});
