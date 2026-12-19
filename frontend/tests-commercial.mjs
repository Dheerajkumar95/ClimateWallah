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

for(const tenant of [false,true]){
 const ash=method("gnb4-ee-credit-2",tenant,"ashrae");
 const cap=tenant?13:10;
 for(let i=1;i<=cap;i++){
   const saving=(i+(tenant?0:1))*5;
   assert.equal(ash.calculate([1000,1000-saving],cap),i);
   assert.equal(ash.calculate([1000,1001-saving],cap),i-1);
 }
 const off=method("gnb4-ee-credit-3",tenant,"offsite");
 const threshold=tenant?40:95;
 assert.equal(off.calculate([100,threshold,true],10),6);
 assert.equal(off.calculate([100,threshold+1,true],10),8);
 assert.equal(off.calculate([100,100,false],10),0);
 const combined=method("gnb4-ee-credit-3",tenant,"combined");
 assert.equal(combined.calculate([100,50,48,true],10),10);
 assert.equal(combined.calculate([100,0,5,true],10),null);
}
assert.equal(method("gnb4-ee-credit-2",true,"prescriptive"),null);
assert.equal(method("gnb4-ee-credit-2",false,"prescriptive").calculate([11],10),null);
assert.equal(method("gnb4-ssp-credit-1",false).calculate([7.5,true],2),null);
