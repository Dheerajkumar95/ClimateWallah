import {method} from "./src/portal/pages/calculations.mjs";
import assert from "node:assert/strict";
const count={ssp:[3,6],wc:[2,7],ee:[3,5],bmr:[2,4],ieq:[2,7],id:[0,4]};
for(const [prefix,totals] of Object.entries(count))for(const tenant of [true,false])for(const [i,total] of totals.entries())for(let n=1;n<=total;n++){
 const rule=method("gnb4-"+prefix+"-"+(i?"credit":"mr")+"-"+n,tenant);
 assert.ok(rule);
 assert.ok(rule.calculate(rule.labels.map(()=>100),1)<=1);
}
assert.equal(method("gnb4-ee-credit-2",true).calculate([100,72],13),13);
assert.equal(method("gnb4-ee-credit-2",false).calculate([100,72],10),10);
assert.equal(method("gnb4-wc-credit-3",false).calculate([100,65],5),5);
assert.equal(method("gnb4-wc-credit-3",false).calculate([0,0],5),null);
assert.equal(method("gnb4-ieq-credit-5",false).calculate([50,50],5),5);
assert.equal(method("gnb4-ieq-credit-5",true).calculate([50],2),2);
