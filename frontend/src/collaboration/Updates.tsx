import type {AttachedFile, HistoryEntry} from "@/types/collaboration";
import {Panel} from "@/theme/Controls";
import React,{useEffect,useState} from "react";
import {api,API,apiError,resolveUploadUrl} from "@/lib/api";
import {ChevronDown,FileText,History} from "lucide-react";
import EditedNote from "@/components/files/EditedNote";
import "./team.css";

function fields(value: unknown,path="",out: Record<string, React.ReactNode>={}): Record<string, React.ReactNode>{
  if(value&&typeof value==="object"){
    Object.entries(value).forEach(([k,v])=>{
      if(["reviewer_id","actor_id","previous","at","actor","id","team_id"].includes(k))return;
      const label=Array.isArray(value)?"#"+(Number(k)+1):k.replaceAll("_"," ");
      fields(v,(path+" "+label).trim(),out);
    });
  }else if(path)out[path]=typeof value==="boolean"?(value?"Yes":"No"):value as React.ReactNode;
  return out;
}
export function Difference({before,after}: {before?: unknown; after?: unknown}){
  const a=fields(before),b=fields(after);
  const keys=[...new Set([...Object.keys(a),...Object.keys(b)])].filter(k=>a[k]!==b[k]);
  if(!keys.length)return null;
  return <div className="cw-diff"><b>Field</b><b>Before</b><b>After</b>
    {keys.map(k=><React.Fragment key={k}><span>{k}</span><span>{a[k]||a[k]===0?a[k]:"—"}</span><strong>{b[k]||b[k]===0?b[k]:"—"}</strong></React.Fragment>)}
  </div>;
}
function Preview({url}: {url: string}){
  const [page,pick]=useState(1),[result,set]=useState<{pages: number; image: string} | null>(null),[err,report]=useState("");
  useEffect(()=>{
    const controller=new AbortController();
    set(null);report("");
    api.get(url,{params:{page},signal:controller.signal}).then(r=>set(r.data))
      .catch(e=>{if(!controller.signal.aborted)report(apiError(e)||"Preview unavailable.");});
    return ()=>controller.abort();
  },[page,url]);
  if(err)return <p role="alert">{err}</p>;
  if(!result)return <p role="status">Preparing preview…</p>;
  return <>{result.pages>1&&<div className="cr-line">
    <button type="button" disabled={page<=1} onClick={()=>pick(page-1)}>Previous</button>
    {page} / {result.pages}<button type="button" disabled={page>=result.pages} onClick={()=>pick(page+1)}>Next</button>
  </div>}<img className="mx-auto max-w-full" alt={"Page "+page} src={"data:image/png;base64,"+result.image}/></>;
}
export function Attachment({file,base,chat=false,download=true,assessment=false,actions}: {file: AttachedFile; base: string; chat?: boolean; download?: boolean; assessment?: boolean; actions?: React.ReactNode}){
  const [open,show]=useState(false);
  const pid=base.split("/").pop(),title=file.original_name||file.filename;
  const src=chat?base+"/messages/"+file.id+"/file":"/uploads/evidence/"+pid+"/"+encodeURIComponent(file.filename!);
  const supported=/\.(pdf|jpe?g|png|webp)$/i.test(title!);
  if(assessment)return <div className="cert-attachment">
    <FileText aria-hidden="true" size={18}/><div><strong>{title}</strong>
      <small>{[file.document,file.stage].filter(Boolean).join(" · ")}</small></div>
    <div className="cert-file-actions">
      {supported&&<button type="button" onClick={()=>show(true)}>Preview</button>}
      {download&&<a href={API+src} download={title} target="_blank" rel="noreferrer">Download</a>}
      {actions}
    </div>
    <EditedNote edited={file.edited} href={download?change=>resolveUploadUrl(change.file.url):undefined}/>
    {open&&<Panel title={title!} close={()=>show(false)}><Preview url={"/uploads/evidence/preview/"+pid+"/evidence/"+file.id}/></Panel>}
  </div>;
  return <div className="cw-file">
    {supported?<button type="button" onClick={()=>show(true)}><FileText size={16}/>{title}</button>:<span>{title} · Preview unavailable</span>}
    {download&&<a rel="noreferrer" href={API+src} target="_blank">Open original ↗</a>}
    <EditedNote edited={file.edited} href={download?change=>resolveUploadUrl(change.file.url):undefined}/>
    {open&&<Panel title={title!} close={()=>show(false)}><Preview url={base.startsWith("/energy/")?base+"/messages/"+file.id+"/preview":"/uploads/evidence/preview/"+pid+"/"+(chat?"chat":"evidence")+"/"+file.id}/></Panel>}
  </div>;
}
function More({onClick}: {onClick: () => void}){
  return <div className="cw-more"><button type="button" onClick={onClick}>Show 10 more <ChevronDown size={16}/></button></div>;
}
export function ItemHistory({items,pid,files=[]}: {items?: HistoryEntry[]; pid: string; files?: AttachedFile[]}){
  const [open,show]=useState(false);
  if(!items?.length)return null;
  return <><button type="button" className="p-1" aria-label="View change history" title="View changes" onClick={()=>show(true)}><History size={17}/></button>
    {open&&<Panel title="Change history" close={()=>show(false)}><HistoryList base={"/collaboration/"+pid} items={items} files={files}/></Panel>}</>;
}
export function HistoryList({items,base,files=[],download=true}: {items: HistoryEntry[]; base?: string; files?: AttachedFile[]; download?: boolean}){
  const [limit,set]=useState(10);
  return <>{items.slice(0,limit).map((h,i)=>{
    const matches=files.filter(f=>h.file_id?f.id===h.file_id:f.original_name===(h.after?.file||h.file));
    const file=h.attachment||(h.filename&&h.message_id?{id:h.message_id,filename:h.filename}:matches.length===1?matches[0]:null);
    return <details className="cw-event" key={i}>
      <summary><div><b>{h.kind||h.event} {h.member?.name}</b> {h.title}
        <small>{h.actor} {h.role&&"· "+h.role} · {new Date(h.at).toLocaleString()}</small>
        {file&&<small>📎 {file.original_name||file.filename}</small>}</div><ChevronDown size={16}/></summary>
      <p>{h.reason||h.note||h.file}</p>
      {file&&base&&<Attachment {...{base,file,download}} chat={!!h.message_id}/>}
      <Difference before={h.before||(h.from?{status:h.from}:undefined)} after={h.after||h.member||(h.to?{status:h.to}:h.enabled!==undefined?{enabled:h.enabled}:{})}/>
    </details>;
  })}{limit<items.length&&<More onClick={()=>set(limit+10)}/>}</>;
}
export function Updates({base,download}: {base: string; download?: boolean}){
  const [page,set]=useState<{items: HistoryEntry[]; more: boolean}>({items:[],more:false}),[loading,wait]=useState(true),[error,report]=useState("");
  const [offset,next]=useState(0),[attempt,retry]=useState(0);
  useEffect(()=>{
    let active=true;
    wait(true);report("");
    api.get(base+"/activity?offset="+offset).then(({data})=>{
      if(active)set(old=>({items:[...old.items.slice(0,offset),...data.items],more:data.more}));
    }).catch(e=>{if(active)report(apiError(e)||"Could not load updates.");}).finally(()=>{if(active)wait(false);});
    return ()=>{active=false;};
  },[base,offset,attempt]);
  return <>
    {page.items.map((h,i)=><HistoryList key={i} items={[h]} {...{base,download}}/>)}
    {error?<button onClick={()=>retry(n=>n+1)}>{error} Retry</button>:loading?<p role="status">Loading…</p>:page.more?<More onClick={()=>next(page.items.length)}/>:!page.items.length&&<p>Nothing here yet.</p>}
  </>;
}
