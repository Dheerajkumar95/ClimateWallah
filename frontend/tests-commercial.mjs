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

const {summarize,csv}=await import("./src/workspace/analytics.mjs");
const projects=[{name:'=1+2',occupancy_type:'owner',claimed_total:80,total_max:100,final:0},
 {occupancy_type:'tenant',claimed_total:60,total_max:100,authority_level:'Silver'},
 {occupancy_type:'owner',claimed_total:40,total_max:100,final:null}];
const analytics=summarize(projects);
assert.equal(analytics.groups.length,2);
assert.equal(analytics.groups[0].claim,60);
assert.equal(analytics.groups[0].result,0);
assert.equal(analytics.groups[1].result,null);
assert.equal(analytics.verified,1);
assert.ok(csv(projects).includes("'=1+2"));
const {compareMeterCsv}=await import("./src/energy/meter.mjs");
const period=["2025-01","2025-02","2025-03"];
const meter=compareMeterCsv("month,kwh\n2025-01,110\n2025-02,50\n2025-03,5",period,
 period.map((month,i)=>({month,confirmed:i!==1,data:{kwh:i===2?0:100}})));
assert.deepEqual(meter.map(r=>r.delta),[10,null,5]);
assert.deepEqual(meter.map(r=>r.percent),[10,null,null]);
for(const line of ["2025-01,-100","2025-02,NaN","2025-02,1\n2025-02,3","2026-02,12"])
 assert.throws(()=>compareMeterCsv("month,kwh\n"+line,period,[]));
