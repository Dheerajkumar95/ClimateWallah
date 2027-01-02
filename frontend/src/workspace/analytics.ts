/** One project row of the portfolio report. */
export interface PortfolioRow {
  id: string;
  name?: string;
  city?: string;
  year?: number | string;
  status?: string;
  certification_type?: string;
  version?: string;
  occupancy_type?: string;
  under_configuration?: boolean;
  claimed_total?: number | null;
  total_max?: number;
  final?: number | null;
  authority_level?: string | null;
}
interface Group {label: string; count: number; scored: number; total: number; finalCount: number; finalTotal: number}

export function summarize(rows: PortfolioRow[]){
  const groups=new Map<string, Group>();
  let approved=0, verified=0, changes=0;
  for(const p of rows){
    if(p.status==="certified")approved++;
    if(p.authority_level)verified++;
    if(p.status==="changes_requested")changes++;
    const label=[p.certification_type,p.version||"Legacy",p.occupancy_type].join(" · ");
    const row=groups.get(label)||{label,count:0,scored:0,total:0,finalCount:0,finalTotal:0};
    row.count++;
    if(!p.under_configuration&&p.total_max!>0){
      if(Number.isFinite(p.claimed_total)){row.scored++;row.total+=p.claimed_total!*100/p.total_max!;}
      if(Number.isFinite(p.final)){row.finalCount++;row.finalTotal+=p.final!*100/p.total_max!;}
    }
    groups.set(label,row);
  }
  return {approved,verified,changes,groups:[...groups.values()].map(g=>({...g,
    claim:g.scored?Math.round(g.total/g.scored):null,
    result:g.finalCount?Math.round(g.finalTotal/g.finalCount):null
  }))};
}
export function csv(rows: PortfolioRow[]){
  const columns=["id","name","city","year","certification_type","version","occupancy_type","status","claimed_total","total_max","final","authority_level"];
  const cell=(v: unknown)=>{
    const text=String(v??"").replace(/[\r\n\t]/g," ");
    return '"'+(/^\s*[=+@-]/.test(text)?"'":"")+text.replaceAll('"','""')+'"';
  };
  return [columns.join(","),...rows.map(r=>columns.map(k=>cell(r[k as keyof PortfolioRow])).join(","))].join("\r\n");
}
