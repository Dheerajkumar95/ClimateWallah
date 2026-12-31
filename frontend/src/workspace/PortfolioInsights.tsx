import type {PortfolioRow} from "./analytics";
import React,{useState,useEffect,useMemo} from "react";
import {api} from "@/lib/api";
import {summarize,csv} from "./analytics";

export default function PortfolioInsights(){
  const [open,show]=useState(false);
  return <details className="cw-room" onToggle={e=>{if(e.target===e.currentTarget)show(e.currentTarget.open);}}>
    <summary>Portfolio analytics <span>Compare projects · Export CSV</span></summary>
    {open&&<Analysis/>}
  </details>;
}

function Analysis(){
  const [rows,set]=useState<PortfolioRow[]>([]),[busy,lock]=useState(true),[error,fail]=useState(false);
  const [filters,change]=useState({year:"",city:"",occupancy_type:"",status:""});
  const [attempt,retry]=useState(0);
  useEffect(()=>{
    const controller=new AbortController();
    async function load(){
      const records=new Map();
      let after="";
      lock(true);fail(false);
      do{
        const {data}=await api.get("/collaboration/v1/portfolio",{params:{after},signal:controller.signal});
        for(const item of data.items)records.set(item.id,item);
        if(data.next&&data.next===after)throw new Error("Cursor did not advance");
        after=data.next;
      }while(after&&!controller.signal.aborted);
      if(!controller.signal.aborted){set([...records.values()]);lock(false);}
    }
    load().catch(()=>{if(!controller.signal.aborted){fail(true);lock(false);}});
    return ()=>controller.abort();
  },[attempt]);
  const visible=useMemo(()=>rows.filter(p=>Object.entries(filters).every(([k,v])=>!v||p[k as keyof PortfolioRow]===v)),[filters,rows]);
  const report=useMemo(()=>summarize(visible),[visible]);
  function download(){
    const a=document.createElement("a");
    a.href=URL.createObjectURL(new Blob(["\uFEFF",csv(visible)],{type:"text/csv;charset=utf-8"}));
    a.download="ClimateWallah-portfolio.csv";a.click();
    setTimeout(()=>URL.revokeObjectURL(a.href),5000);
  }
  if(error)return <button onClick={()=>retry(attempt+1)}>Retry loading portfolio</button>;
  if(busy)return <p role="status">Preparing comparison…</p>;
  return <div>
    <div className="cr-line">
      {Object.entries(filters).map(([key,value])=>{
        const label=key==="occupancy_type"?"occupancy":key;
        return <select aria-label={"Compare by "+label} key={key} value={value} onChange={e=>change({...filters,[key]:e.target.value})}>
          <option value="">Any {label}</option>
          {[...new Set(rows.map(r=>r[key as keyof PortfolioRow] as string).filter(Boolean))].sort().map(x=><option key={x} value={x}>{x.replaceAll("_"," ")}</option>)}
        </select>;
      })}
      <button className="ml-auto" disabled={!visible.length} onClick={download}>Export {visible.length} projects</button>
    </div>
    <div className="grid grid-cols-2 gap-2 lg:grid-cols-4">{[
      ["Projects",visible.length],["Changes requested",report.changes],["Internal approvals",report.approved],["Verified awards",report.verified]
    ].map(([k,n])=><div key={k} className="rounded-xl bg-emerald-50 p-3"><strong className="block text-xl">{n}</strong>{k}</div>)}</div>
    <p className="my-4 text-sm">Average score as a percentage of available points. Each average uses only projects with a recorded score.</p>
    {!visible.length&&<p>No projects match these filters.</p>}
    {report.groups.map(g=><div className="grid gap-3 border-t py-3 md:grid-cols-3" key={g.label}>
      <strong>{g.label} ({g.count})</strong>
      {[["Claimed",g.claim,g.scored],["Final",g.result,g.finalCount]].map(([k,n,count])=><div key={k}>
        {k} · {n===null?"No scores":n+"% ("+count+")"}
        {n!==null&&<progress className="block h-2 w-full accent-emerald-700" aria-label={k as string} value={n as number} max={100}/>}
      </div>)}
    </div>)}
  </div>;
}
