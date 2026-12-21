import React,{useEffect,useState} from "react";
import {api,API,apiError} from "@/lib/api";
import {ChevronDown,FileText} from "lucide-react";
import "./team.css";

function fields(value,path="",out={}){
  if(value&&typeof value==="object"){
    Object.entries(value).forEach(([k,v])=>{
      if(["reviewer_id","actor_id","previous","at","actor","id","team_id"].includes(k))return;
      const label=Array.isArray(value)?"#"+(Number(k)+1):k.replaceAll("_"," ");
      fields(v,(path+" "+label).trim(),out);
    });
  }else if(path)out[path]=typeof value==="boolean"?(value?"Yes":"No"):value;
  return out;
}
export function Difference({before,after}){
  const a=fields(before),b=fields(after);
  const keys=[...new Set([...Object.keys(a),...Object.keys(b)])].filter(k=>a[k]!==b[k]);
  if(!keys.length)return null;
  return <div className="cw-diff"><b>Field</b><b>Before</b><b>After</b>
    {keys.map(k=><React.Fragment key={k}><span>{k}</span><span>{a[k]||a[k]===0?a[k]:"—"}</span><strong>{b[k]||b[k]===0?b[k]:"—"}</strong></React.Fragment>)}
  </div>;
}
export function HistoryList({items}){
  const [limit,set]=useState(10);
  return <>{items.slice(0,limit).map((h,i)=><details className="cw-event" key={i}>
    <summary><div><b>{h.kind||h.event} {h.member?.name}</b> {h.title}
      <small>{h.actor} {h.role&&"· "+h.role} · {new Date(h.at).toLocaleString()}</small></div><ChevronDown size={16}/></summary>
    <p>{h.reason||h.note||h.file}</p>
    <Difference before={h.before|| (h.from?{status:h.from}:undefined)} after={h.after||h.member||(h.to?{status:h.to}:h.enabled!==undefined?{enabled:h.enabled}:{})}/>
  </details>)}
    {limit<items.length&&<button type="button" onClick={()=>set(limit+10)}>Show 10 more ↓</button>}</>;
}
export function Updates({base,files}){
  const [page,set]=useState({items:[],more:false}),[loading,wait]=useState(true),[error,report]=useState("");
  const [offset,next]=useState(0),[attempt,retry]=useState(0);
  useEffect(()=>{
    let active=true;
    wait(true);report("");
    api.get(base+(files?"/project-files":"/activity?offset="+offset)).then(({data})=>{
      if(active)set(old=>files?{items:data}:{items:[...old.items.slice(0,offset),...data.items],more:data.more});
    }).catch(e=>{if(active)report(apiError(e.response?.data?.detail)||"Could not load updates.");}).finally(()=>{if(active)wait(false);});
    return ()=>{active=false;};
  },[base,offset,files,attempt]);
  return <>
    {files?["Project","Evidence","Chat"].map(group=>{
      const docs=page.items.filter(f=>f.group===group);
      return docs.length?<div key={group}><h3>{group} · {docs.length}</h3>{docs.map((f,i)=>
        <a key={i} className="cw-person" target="_blank" rel="noreferrer" href={group==="Chat"?API+base+"/messages/"+f.id+"/file":API+"/uploads/evidence/"+base.split("/").pop()+"/"+encodeURIComponent(f.filename)}>
          <FileText size={18}/><div>{f.original_name||f.filename}<small>{f.title}</small></div>↗</a>)}</div>:null;
    }):page.items.map((h,i)=><HistoryList key={i} items={[h]}/>)}
    {error?<button onClick={()=>retry(n=>n+1)}>{error} Retry</button>:loading?<p role="status">Loading…</p>:page.more?<button onClick={()=>next(page.items.length)}>Show 10 more ↓</button>:!page.items.length&&<p>Nothing here yet.</p>}
  </>;
}
