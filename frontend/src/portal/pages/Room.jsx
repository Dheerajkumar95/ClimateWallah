import Passport from "./Passport";
import Readiness from "./Readiness";
import React,{useCallback,useEffect,useRef,useState} from "react";
import {Link,useParams} from "react-router-dom";
import {api,API,apiError} from "@/lib/api";
import {toast} from "sonner";
import {MessagesSquare,Paperclip,Send} from "lucide-react";
import "./room.css";

const failed=e=>toast.error(apiError(e.response?.data?.detail));
export function Invitations(){
  const [items,set]=useState([]);
  const load=()=>api.get("/collaboration/shared").then(r=>set(r.data)).catch(failed);
  useEffect(()=>{load();},[]);
  return items.length?<section className="cw-room"><strong>Shared with me</strong>
    {items.map(item=><div className="cr-line" key={item.id}>{item.name} · {item.level}
      {item.accepted?<Link to={"/portal/shared/"+item.id}>Open workspace →</Link>:
      <button onClick={()=>api.post("/collaboration/"+item.id+"/accept").then(load).catch(failed)}>Accept invitation</button>}
    </div>)}</section>:null;
}
export function Shared(){
  const {id}=useParams();
  return <Room key={id} pid={id} expanded/>;
}

function Contribution({data,base,refresh}){
  const [key,pick]=useState("");
  const [value,change]=useState({});
  const [pending,setPending]=useState(false);
  const choices=data.sections.flatMap(s=>s.criteria);
  const row=choices.find(r=>r.id===key);
  return <section>
    <select aria-label="Requirement" value={key} onChange={e=>{pick(e.target.value);change(data.responses[e.target.value]||{});}}>
      <option value="">Choose a requirement</option>
      {choices.map(c=><option key={c.id} value={c.id}>{c.code} · {c.name}</option>)}
    </select>
    {row&&<div className="grid gap-3 py-3">
      {row.mandatory?<label><input type="checkbox" disabled={!data.editable} checked={!!value.met} onChange={e=>change({...value,met:e.target.checked})}/> Compliance confirmed</label>:
        <label>Claimed points (max {row.max_points}) <input type="number" min={0} max={row.max_points} disabled={!data.editable} value={value.claimed_points??0} onChange={e=>change({...value,claimed_points:Number(e.target.value)})}/></label>}
      <textarea placeholder="Evidence and notes" disabled={!data.editable} value={value.notes||""} onChange={e=>change({...value,notes:e.target.value})}/>
      {(data.evidence[key]||[]).map(f=><a key={f.id} href={API+"/uploads/evidence/"+base.split("/").pop()+"/"+f.filename} target="_blank" rel="noreferrer">{f.original_name} ↗</a>)}
      {data.editable&&<form key={key} className="cr-line" onSubmit={async e=>{
        e.preventDefault();const form=e.currentTarget;
        setPending(true);
        try{await api.post(base+"/contribute/file",new FormData(form));form.reset();await refresh();toast.success("Evidence attached");}
        catch(err){failed(err);}finally{setPending(false);}
      }}>
        <input type="hidden" name="key" value={key}/>
        <select name="document" aria-label="Document type"><option value="">Supporting evidence</option>
          {(row.documents?.[data.stage]||[]).map(d=><option key={d} value={d}>{d}</option>)}
        </select>
        <input type="file" name="file" required aria-label="Evidence" className="max-w-full"/>
        <button disabled={pending}>Upload evidence</button>
      </form>}
      {data.editable&&<button onClick={()=>api.put(base+"/contribute",{key,response:value}).then(()=>{toast.success("Contribution saved"); refresh();}).catch(failed)}>Save contribution</button>}
    </div>}
  </section>;
}

export default function Room({pid,expanded=false,chatRequest=0}){
  const base="/collaboration/"+pid;
  const [open,show]=useState(expanded);
  const [data,set]=useState(null);
  const [messages,update]=useState([]);
  const [busy,lock]=useState(false);
  const [error,report]=useState("");
  const [tab,select]=useState("Discussion");
  useEffect(()=>{
    if(chatRequest){select("Discussion");show(true);}
  },[chatRequest]);
  const [kind,choose]=useState("Message");
  const [file,name]=useState("");
  const list=useRef(null);
  const view=tab==="Checklist"?"checklist":tab==="Activity"?"activity":"summary";
  const sequence=useRef(0);
  const refresh=useCallback(async()=>{
    const token=++sequence.current;
    try{
      const r=await api.get(base,{params:{view}});
      if(token===sequence.current){set({...r.data,view});report("");}
    }catch(e){if(token===sequence.current){report(apiError(e.response?.data?.detail));set(null);}}
  },[base,view]);
  useEffect(()=>{if(open)refresh();return()=>{sequence.current+=1;};},[open,refresh]);
  const me=data?.me;
  const [more,setMore]=useState(false);
  const [older,loadingOlder]=useState(false);
  const [offline,setOffline]=useState(false);
  const [version,reload]=useState(0);
  const rowsRef=useRef([]);
  const merge=useCallback((rows,prepend=false)=>{
    const old=rowsRef.current;
    const ids=new Set(rows.map(r=>r.id));
    const rest=old.filter(r=>!ids.has(r.id));
    const next=prepend?[...rows,...rest]:[...rest,...rows];
    rowsRef.current=next;
    update(next);
  },[]);
  async function loadEarlier(){
    const first=rowsRef.current[0];
    if(!first||older)return;
    loadingOlder(true);
    try{
      const {data:page}=await api.get(base+"/feed",{params:{before:first.created_at,cursor:first.id}});
      const el=list.current, height=el?.scrollHeight;
      merge(page.rows,true);setMore(page.more);
      if(el)requestAnimationFrame(()=>{el.scrollTop+=el.scrollHeight-height;});
    }catch(e){failed(e);}finally{loadingOlder(false);}
  }
  useEffect(()=>{
    if(!open||!me||tab!=="Discussion")return;
    let active=true, fetching=false, revision="", delay=4000, timer, denied=false;
    const controller=new AbortController();
    async function poll(){
      if(fetching||document.hidden||!active)return;
      fetching=true;
      clearTimeout(timer);
      try{
        const {data:page}=await api.get(base+"/feed",{params:{revision},signal:controller.signal});
        if(!active)return;
        setOffline(false);
        const el=list.current;
        const bottom=el && el.scrollHeight-el.scrollTop-el.clientHeight<50;
        if(!page.unchanged){
          if(rowsRef.current.length<=40)setMore(page.more);
          merge(page.rows);
          revision=page.revision;
          if(bottom)requestAnimationFrame(()=>{if(el)el.scrollTop=el.scrollHeight;});
        }
        delay=page.unchanged?Math.min(15000,delay+2000):4000;
        const visible=new Set();
        if(el && document.hasFocus()){
          const bounds=el.getBoundingClientRect();
          el.querySelectorAll("article[data-message]").forEach(node=>{
            const r=node.getBoundingClientRect();
            if(r.bottom>Math.max(0,bounds.top)&&r.top<Math.min(window.innerHeight,bounds.bottom))visible.add(node.dataset.message);
          });
        }
        for(const seen of [true,false]){
          if(denied)break;
          const ids=rowsRef.current.filter(m=>m.sender!==me && visible.has(m.id)===seen &&
            !(seen?m.seen:m.delivered).includes(me)).slice(-100).map(m=>m.id);
          if(ids.length)await api.put(base+"/receipts",{ids,seen}).then(()=>{
            for(const m of rowsRef.current)if(ids.includes(m.id)){
              if(!m.delivered.includes(me))m.delivered.push(me);
              if(seen&&!m.seen.includes(me))m.seen.push(me);
            }
          }).catch(e=>{if(e.response?.status===403)denied=true;else throw e;});
        }
      }catch(e){
        if(!active)return;
        if([401,403,404].includes(e.response?.status)){
          active=false;rowsRef.current=[];update([]);set(null);report("Access unavailable");
        }else{setOffline(true);delay=Math.min(delay*2,30000);}
      }finally{fetching=false;if(active)timer=setTimeout(poll,delay);}
    }
    poll();document.addEventListener("visibilitychange",poll);
    return()=>{active=false;controller.abort();clearTimeout(timer);document.removeEventListener("visibilitychange",poll);};
  },[open,me,base,tab,merge,version]);
  async function run(fn,form,refreshDetails=true){
    if(busy)return;
    lock(true);
    try{await fn();if(form){form.reset();name("");}if(refreshDetails)await refresh();}
    catch(e){failed(e);}finally{lock(false);}
  }
  const tabs=["Discussion",...(data?.role==="reviewer"?[]:["Checklist"]),"Readiness","Agenda","Activity"];
  if(["owner","admin","reviewer"].includes(data?.role))tabs.push("Building passport");
  if(data?.role==="owner")tabs.push("Access");
  return <details className="cw-room" open={open} onToggle={e=>{if(e.target===e.currentTarget)show(e.currentTarget.open);}}>
    <summary><MessagesSquare size={19}/> {expanded&&data?data.name:"Project collaboration"} <span>⌄</span></summary>
    {error&&<p role="alert">{error}</p>}
    {open&&data&&<>
      <div className="cr-line">{tabs.map(t=><button key={t} aria-pressed={tab===t} onClick={()=>select(t)}>{t}</button>)}</div>
      {tab==="Access"&&<>
        <label><input type="checkbox" checked={data.assisted} disabled={busy||data.locked} onChange={e=>run(()=>api.put(base+"/assistance?enabled="+e.target.checked))}/> Allow my assigned reviewer to edit responses, add claims and attach evidence during review</label>
        <form className="cr-line" onSubmit={e=>{e.preventDefault();const f=e.currentTarget;run(()=>api.post(base+"/invite",Object.fromEntries(new FormData(f))),f);}}>
          <input name="email" type="email" required placeholder="Verified client email"/>
          <select name="level"><option value="viewer">Viewer</option><option value="editor">Editor</option></select>
          <button disabled={busy||data.locked}>Invite</button>
        </form>
        {data.members.map(m=><div key={m.id} className="cr-line">{m.name} · {m.level} · {m.accepted?"Active":"Invited"}
          <button disabled={busy} onClick={()=>run(()=>api.delete(base+"/members/"+m.id))}>Revoke</button></div>)}
      </>}
      {tab==="Building passport"&&<Passport base={base}/>}
      {view!==data.view&&<p role="status">Updating…</p>}
      {tab==="Agenda"&&<Agenda base={base} data={data}/>}
      {tab==="Checklist"&&data.view===view&&<Contribution data={data} base={base} refresh={refresh}/>}
      {tab==="Readiness"&&<Readiness base={base} data={data} refresh={refresh}/> }
      {tab==="Activity"&&data.view===view&&<ol>{[...data.history].reverse().map((h,i)=><li key={i}>{h.actor} · {h.kind} {h.criterion||h.member?.name} · {new Date(h.at).toLocaleString()}
        {h.reason&&<p>{h.reason} {h.file}</p>}
        {(h.before||h.after)&&<details><summary>View changes</summary><pre className="whitespace-pre-wrap">Before {JSON.stringify(h.before??null,null,2)}<br/>After {JSON.stringify(h.after??null,null,2)}</pre></details>}</li>)}</ol>}
      {tab==="Discussion"&&<>
        {offline&&<p role="status">Connection interrupted. Retrying…</p>}
        {more&&<button disabled={older} onClick={loadEarlier}>Earlier messages</button>}
        <div ref={list} className="cr-feed">
          {!messages.length&&<p>Messages and project updates will appear here.</p>}
          {messages.map(m=><article data-message={m.id} key={m.id} className={m.sender===me?"mine":""}>
            <strong>{m.name}</strong> <span className="studio-role">{m.role}</span> <small>{new Date(m.created_at).toLocaleString()}</small>
            {m.kind!=="Message"&&<p><b>{m.kind}</b> {m.due&&new Date(m.due).toLocaleString()}</p>}
            <p>{m.body}</p>
            {m.kind!=="Message"&&<div className="cr-line">
              {m.done?"Completed":"Open"} {m.last_update&&<small>{m.last_update.actor} · {new Date(m.last_update.at).toLocaleString()}</small>}
              {!data.locked&&data.role!=="viewer"&&(data.role!=="editor"||m.sender===me)&&<button disabled={busy} onClick={()=>run(async()=>{
                await api.put(base+"/tasks/"+m.id+"?done="+!m.done);
                update(rowsRef.current=rowsRef.current.map(item=>item.id===m.id?{...item,done:!m.done}:item));
                reload(n=>n+1);
              },null,false)}>{m.done?"Reopen":"Mark complete"}</button>}
            </div>}
            {m.filename&&<a href={API+base+"/messages/"+m.id+"/file"}>{m.filename} ↓</a>}
            {m.sender===me&&<small className={m.seen.length?"text-green-700":""}>{m.seen.length?"✓✓ Read by "+m.seen.length:m.delivered.length?"✓✓ Delivered":"✓ Sent"}</small>}
          </article>)}
        </div>
        {data.role!=="viewer"&&!data.locked&&<form onSubmit={e=>{
          e.preventDefault();const form=e.currentTarget;const payload=new FormData(form);
          if(!payload.get("file")?.name)payload.delete("file");
          if(payload.get("due"))payload.set("due",new Date(payload.get("due")).toISOString());
          run(async()=>{await api.post(base+"/messages",payload);reload(n=>n+1);choose("Message");
            requestAnimationFrame(()=>{if(list.current)list.current.scrollTop=list.current.scrollHeight;});},form,false);
        }}>
          <div className="cr-line"><select name="kind" value={kind} onChange={e=>choose(e.target.value)}>{["Message","Meeting","Action","Inspection"].map(k=><option key={k}>{k}</option>)}</select>
          {kind!=="Message"&&<input type="datetime-local" aria-label="Date and time" name="due" required/>}</div>
          <textarea rows={2} name="body" maxLength={4000} placeholder="Write a project update…"/>
          <div className="cr-line"><label className="cursor-pointer"><Paperclip size={16} className="inline"/> {file||"Attach file · 10 MB"}
          <input type="file" name="file" className="sr-only" capture={kind==="Inspection"?"environment":undefined} accept={kind==="Inspection"?"image/jpeg,image/png,image/webp":".pdf,.png,.jpg,.jpeg,.webp,.docx,.xlsx,.csv"} onChange={e=>name(e.target.files[0]?.name||"")}/></label>
          <button disabled={busy}><Send size={16} className="inline"/> Send</button></div>
        </form>}
      </>}
    </>}
  </details>;
}


function Agenda({base,data}){
  const [closed,toggle]=useState(false);
  const [offset,page]=useState(0);
  const [result,set]=useState(null);
  const [busy,lock]=useState(false);
  const [revision,reload]=useState(0);
  useEffect(()=>{
    const c=new AbortController();
    set(null);
    api.get(base+"/agenda",{params:{closed,offset},signal:c.signal}).then(r=>set(r.data))
      .catch(e=>{if(!c.signal.aborted){failed(e);set(false);}});
    return ()=>c.abort();
  },[base,closed,offset,revision]);
  async function resolve(m){
    lock(true);
    try{
      await api.put(base+"/tasks/"+m.id+"?done="+!closed);
      if(offset&&result.items.length===1)page(offset-25);
      else reload(x=>x+1);
    }catch(e){failed(e);}finally{lock(false);}
  }
  return <section>
    <div className="cr-line">
      <h3 className="mr-auto font-semibold">Meetings, inspections and actions</h3>
      {[false,true].map(value=><button key={String(value)} aria-pressed={closed===value} onClick={()=>{toggle(value);page(0);}}>{value?"Completed":"Open"}</button>)}
    </div>
    {result===null?<p role="status">Loading agenda…</p>:!result?<button onClick={()=>reload(x=>x+1)}>Retry</button>:<>
      {!result.items.length&&<p>No entries here. Schedule a meeting, inspection or action under Discussion.</p>}
      {result.items.map(m=><article key={m.id} className="border-t py-3">
        <div className="cr-line"><strong>{m.kind}</strong>
          {m.due&&<time dateTime={m.due} className={!closed&&Date.parse(m.due)<Date.now()?"text-amber-800":""}>{new Date(m.due).toLocaleString()}</time>}
          <span>{m.name}</span>
          {!data.locked&&data.role!=="viewer"&&(data.role!=="editor"||m.sender===data.me)&&
            <button disabled={busy} className="ml-auto" onClick={()=>resolve(m)}>{closed?"Reopen":"Mark complete"}</button>}
        </div>
        <p>{m.body}</p>
        {m.filename&&<a href={API+base+"/messages/"+m.id+"/file"}>{m.filename} ↓</a>}
        {m.last_update&&<small className="block">{m.last_update.kind} · {m.last_update.actor} · {new Date(m.last_update.at).toLocaleString()}</small>}
      </article>)}
      <div className="cr-line">
        {offset>0&&<button onClick={()=>page(offset-25)}>Previous</button>}
        {result.more&&<button onClick={()=>page(offset+25)}>Next</button>}
      </div>
    </>}
  </section>;
}
