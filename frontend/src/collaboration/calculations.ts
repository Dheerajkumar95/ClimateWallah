// Commercial v4. Inputs cover the named pathway only. All awards require assessment.
/** Input labels separated by "|" ("#" marks a number) and the formula that awards points. */
type Rule=[labels: string, formula: (...values: number[])=>number];
const tier=(v: number, thresholds: number[], strict=false)=>thresholds.filter(t=>strict?v>t:v>=t).length;
const percent=(part: number,total: number)=>total>0?100*part/total:NaN;
const reduction=(base: number,design: number)=>percent(base-design,base);
const sum=(...values: number[])=>values.reduce((a,b)=>a+b,0);
const basic=(label: string,points=1): Rule=>[label,a=>a*points];
const test=(labels: string): Rule=>[labels,(...values)=>Number(values.every(Boolean))];
const rain=(mm: number)=>[12,10,8,6,4][[250,350,500,700,Infinity].findIndex(n=>mm<=n)];

export function pathways(id: string,tenant?: boolean): string[][] {
  if(id==="gnb4-ee-credit-2")return [
    ["ecsbc","ECSBC 2024 · simulated"],
    ["ashrae","ASHRAE 90.1-2022 · Appendix G"],
    ...(!tenant?[["prescriptive","Non-air-conditioned · prescriptive"]]:[])
  ];
  if(id==="gnb4-ee-credit-3")return [
    ["onsite","On-site generation"],["offsite","Off-site supply"],["combined","Combined supply"]
  ];
  return [];
}

export function method(id: string,tenant?: boolean,path?: string){
  const choices=pathways(id,tenant);
  if(path&&!choices.some(([k])=>k===path))return null;
  const rules: Record<string, Rule>={
    "ssp-mr-1":test("Statutory compliance|Applicable approvals checked"),
    "ssp-mr-2":test("Erosion controls|Topsoil protection|Worker facilities"),
    "ssp-mr-3":test("Accessible routes and entrances|Accessible toilets and parking"),
    "ssp-credit-1":["#Amenities within 800 m|Eligible transit or shuttle service", (n,t)=>Number(n>=7)+t],
    "ssp-credit-2":["#Total eligible parking spaces|#Equipped spaces|#Additional infrastructure-ready spaces",(n,e,r)=>e+r>n?NaN:Number(percent(e,n)>10)+Number(percent(r,n)>10)],
    "ssp-credit-3":["#Site area m²|#Vegetated area m²|Tree criteria met|Planting strategy met|Additional landscape measure verified",(n,a,...v)=>tier(percent(a,n),[20,30],true)+sum(...v)],
    "ssp-credit-4":["#Non-roof impervious area m²|#Treated non-roof m²|Roof option verified",(n,a,r)=>tier(percent(a,n),[50,75],true)+r],
    "ssp-credit-5":basic("Exterior lighting requirements verified"),
    "ssp-credit-6":["Design and construction measures|Post-occupancy measures",sum],
    "wc-mr-1":["#Average peak month rainfall mm|#Design storm depth mm",(mm,d)=>Number(d>=mm*rain(mm)*0.0075)],
    "wc-mr-2":["#Annual baseline L|#Proposed annual L",(a,b)=>Number(b<=a)],
    "wc-credit-1":["#Baseline construction water L|#Proposed potable water L",(b,p)=>Number(reduction(b,p)>=10)],
    "wc-credit-2":["#Average peak month rainfall mm|#Design storm depth mm",(mm,d)=>[1.5,1.25,1].map(k=>d>=mm*rain(mm)*k/100).reduce((s,hit,i)=>s||(hit?4-i:0),0)],
    "wc-credit-3":["#Annual baseline L|#Proposed annual L",(b,p)=>tier(reduction(b,p),[15,20,25,30,35])],
    "wc-credit-4":["#Baseline irrigation L|#Proposed irrigation L",(b,p)=>tier(reduction(b,p),[20,30])],
    "wc-credit-5":["#Wastewater generated L|#Treated on site L|On-site reuse verified",(n,t,y)=>t>=n&&y?2:0],
    "wc-credit-6":["#Total consumption L|#Alternate water L|Net zero water roadmap",(n,t,y)=>tier(percent(t,n),[25,35,50],true)+y],
    "wc-credit-7":["#Sub-metered uses|#Integrated smart meters|Smart system criteria met",(n,s,y)=>s>=4&&y?2:Number(n>=3)],
    "ee-mr-1":["#Highest refrigerant GWP|HFC route verified|Halon and ODS free fire system",(g,h,f)=>Number(g<2100&&h&&f)],
    "ee-mr-2":test("Minimum performance path documented|Baseline comparison reviewed"),
    "ee-mr-3":test("Commissioning plan available|Applicable equipment covered"),
    "ee-credit-1":["#Simulated baseline kWh|#Passive design kWh",(b,d)=>tier(reduction(b,d),[2,4],true)],
    "ee-credit-2":["#Air-conditioned ECSBC baseline kWh|#Proposed annual kWh",(b,d)=>tier(reduction(b,d),Array.from({length:tenant?13:10},(_,i)=>(tenant?4:6)+i*2))],
    "ee-credit-3":["#Annual consumption kWh|#On-site generation kWh",(n,g)=>{const p=percent(g,n);return tenant?(p>1?3+tier(p,[1,2,3,4,5,6,7],true):0):tier(p,[2,4,6,8,10,12,14,16,18,20],true);}],
    "ee-credit-4":basic("Enhanced commissioning scope verified",2),
    "ee-credit-5":["#Metered applications|#BMS-controlled systems",(m,b)=>Number(m>=5)+Number(b>=3)],
    "bmr-mr-1":test("Waste separation provided|Collection facilities documented"),
    "bmr-mr-2":["#Kitchen waste kg/day|#On-site capacity kg/day",(n,t)=>Number(t>=n/2)],
    "bmr-credit-1":["#Civil products|#Mechanical and electrical products|#Other products|Reuse threshold met",(c,m,o,r)=>tier(c,[2,4,6])+Number(m>=2)+Number(o>=2)+r],
    "bmr-credit-2":["High-impact material analysis|Whole life carbon analysis",(a,b)=>b?4:a?2:0],
    "bmr-credit-3":["#Organic waste treated %|#Landscape waste treated %",(a,b)=>a===100?tier(b,[50,95]):0],
    "bmr-credit-4":["#Eligible construction waste kg|#Diverted kg|Segregation yard provided|Post-occupancy roadmap",(n,t,y,r)=>Number(y&&percent(t,n)>=75)+r],
    "ieq-mr-1":test("Fresh air calculations checked|Regularly occupied areas covered"),
    "ieq-mr-2":test("Tobacco policy documented|Applicable signage covered"),
    "ieq-credit-1":basic("Construction air quality plan implemented"),
    "ieq-credit-2":["Paints and coatings|Adhesives and sealants|Carpets",sum],
    "ieq-credit-3":["Occupancy monitoring criteria met|Thermal monitoring criteria met",(a,b)=>a*3+b],
    "ieq-credit-4":["#Verified pollutant controls",n=>Number(n>=2)],
    "ieq-credit-5":["#Eligible UDI area %"+(tenant?"":"|#Daylight control area %"),(a,b)=>tenant?tier(a,[40,50]):tier(a,[40,45,50])+tier(b,[25,50])],
    "ieq-credit-6":["#Qualifying view area %|Unobstructed view criteria met",(a,b)=>Number(a>=75&&b)],
    "ieq-credit-7":["#Building occupants|#Concurrent capacity|#Eligible facilities",(n,c,f)=>Number(percent(c,n)>=5&&f>=2)],
    "id-credit-1":["#Distinct substantiated innovations",n=>Math.floor(n)],
    "id-credit-2":basic("Project or organisation inventory and roadmap verified",2),
    "id-credit-3":["#Verified impact measures",n=>n>=4?4:0],
    "id-credit-4":basic("Principal participant holds a valid IGBC AP credential")
  };
  if(path==="ashrae"){
    rules["ee-credit-2"]=["#Annual baseline cost|#Proposed annual cost",
      (b,p)=>tier(reduction(b,p),Array.from({length:tenant?13:10},(_,i)=>(tenant?0.5:1)+0.5*i))];
  }
  if(path==="prescriptive"){
    rules["ee-credit-2"]=["#Critical air-conditioned area %|Fenestration verified|Wall assembly verified|Roof assembly verified|#Interior lighting power reduction %|Lighting controls verified|Eligible AC efficiency verified|Low-energy comfort system verified|Eligible hot water system verified|Eligible fans verified",
      (ac,w,wall,roof,lpd,light,cooling,comfort,hot,fan)=>ac>10?NaN:
        Math.min(10,w+wall+roof+tier(lpd,[20,30],true)+light+(ac>0?2*cooling:0)+comfort+hot+2*fan)];
  }
  if(path==="offsite"){
    rules["ee-credit-3"]=["#Annual consumption kWh|#Eligible off-site supply kWh|Supply and agreement evidence checked",
      (n,g,verified)=>verified?2*tier(percent(g,n),tenant?[10,20,30,40]:[50,65,80,95],true):0];
  }
  if(path==="combined"){
    rules["ee-credit-3"]=["#Annual consumption kWh|#On-site generation kWh|#Eligible off-site supply kWh|No double counting and supply evidence checked",
      (n,g,o,verified)=>!g||!o?NaN:verified?tier(percent(g+o,n),tenant?[5,10,15,20,25,30,35,40,45,50]:[10,20,30,40,50,60,70,80,90,95],true):0];
  }
  const key=id.replace(/^gnb4-/,"");
  if(!id.startsWith("gnb4-")||!rules[key])return null;
  const [spec,fn]=rules[key],labels=spec.split("|");
  return {labels,calculate(values: (string|number|boolean|null|undefined)[],cap: number): number|null{
    const args=labels.map((label,i)=>label.startsWith("#")?(values[i]==null||values[i]===""?NaN:Number(values[i])):Number(!!values[i]));
    if(args.some((n,i)=>!Number.isFinite(n)||n<0||(labels[i].endsWith("%")&&n>100)))return null;
    if(/^#(Total|Site area|Non-roof|Average|Annual|Baseline|Wastewater|Simulated|Air-conditioned|Kitchen|Eligible construction|Building occupants)/.test(labels[0])&&!args[0])return null;
    if(["ssp-credit-3","ssp-credit-4","wc-credit-5","wc-credit-6","bmr-credit-4"].includes(key)&&args[1]>args[0])return null;
    if(labels.some((label,i)=>/^#(Amenities|Total eligible parking|Equipped spaces|Additional infrastructure|Sub-metered|Integrated smart|Metered applications|BMS-controlled|Civil products|Mechanical and electrical|Other products|Verified|Distinct)/.test(label)&&!Number.isInteger(args[i])))return null;
    if(key==="wc-credit-7"&&args[1]>args[0])return null;
    const n=fn(...args);
    return Number.isFinite(n)?Math.min(Math.floor(n),cap):null;
  }};
}
