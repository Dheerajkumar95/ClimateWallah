import Passport from "./Passport";
import {Directory,Panel} from "./Team";
import {Updates} from "./Updates";
import {ProjectTools} from "./ProjectTools";
import Worksheet from "./Worksheet";
import {History,Users,FolderOpen} from "lucide-react";
import React,{useCallback,useEffect,useRef,useState} from "react";
import {Link,useParams,useLocation} from "react-router-dom";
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
      <><button onClick={()=>api.post("/collaboration/"+item.id+"/decline").then(load).catch(failed)}>Decline</button><button onClick={()=>api.post("/collaboration/"+item.id+"/accept").then(load).catch(failed)}>Accept invitation</button></>}
    </div>)}</section>:null;
}
export function Shared(){
  const {id}=useParams();
  return <Room key={id} pid={id} expanded/>;
}

function Contribution({data,base,refresh,credit,onUpdate}){
  const [selected,pick]=useState(credit);
  const rows=data.sections.flatMap(s=>s.criteria);
  const row=rows.find(r=>r.id===selected)||rows.find(r=>data.decisions[r.id]?.status==="Changes requested")||rows[0];
  if(!row)return <p>No available sections.</p>;
  return <section>
    <select aria-label="Requirement" className="w-full" value={row.id} onChange={e=>pick(e.target.value)}>
      {data.sections.map(s=><optgroup key={s.id} label={s.name}>{s.criteria.map(c=>
        <option key={c.id} value={c.id}>{c.code} · {c.name} {data.decisions[c.id]?.status}</option>)}</optgroup>)}
    </select>
    <Claim key={row.id} {...{row,base,data,refresh,onUpdate}}/>
  </section>;
}
function Claim({row,base,data,refresh,onUpdate}){
  const key=row.id,decision=data.decisions[key];
  const [value,change]=useState(data.responses[key]||{});
  const [reply,write]=useState("");
  const [pending,setPending]=useState(false);
  const correction=decision?.status==="Changes requested"&&data.status==="under_review"&&["owner","editor"].includes(data.role);
  const editable=correction||data.editable;
  async function save(){
    setPending(true);
    try{
      if(correction)await api.post(base+"/correction/"+key,{response:value,reply,version:data.version});
      else await api.put(base+"/contribute",{key,response:value});
      toast.success(correction?"Correction sent to reviewer":"Contribution saved");
      await refresh();onUpdate?.();
    }catch(e){failed(e);}finally{setPending(false);}
  }
  return <div className="grid gap-3 py-3">
      <h3>{row.code} · {row.name}</h3>
      {decision&&<div className="rounded-xl bg-emerald-50 p-3"><b>{decision.status} {decision.recommended_points!=null&&"· "+decision.recommended_points+" pts"}</b><p>{decision.feedback}</p><p>{decision.reply}</p></div>}
      <Worksheet item={row} response={value} patch={v=>change(old=>({...old,...v}))} tenant={data.tenant} disabled={!editable||pending}/>
      {row.mandatory?<label><input type="checkbox" disabled={!editable||pending} checked={!!value.met} onChange={e=>change({...value,met:e.target.checked})}/> Compliance confirmed</label>:
        <label>Claimed points (max {row.max_points}) <input type="number" min={0} max={row.max_points} disabled={!editable||pending} value={value.claimed_points??0} onChange={e=>change({...value,claimed_points:Number(e.target.value)})}/></label>}
      <textarea placeholder="Evidence and notes" disabled={!editable||pending} value={value.notes||""} onChange={e=>change({...value,notes:e.target.value})}/>
      {(data.evidence[key]||[]).map(f=><a key={f.id} href={API+"/uploads/evidence/"+base.split("/").pop()+"/"+f.filename} target="_blank" rel="noreferrer">{f.original_name} ↗</a>)}
      {editable&&<form key={key} className="cr-line" onSubmit={async e=>{
        e.preventDefault();const form=e.currentTarget;
        setPending(true);
        try{await api.post(base+"/contribute/file",new FormData(form));form.reset();await refresh();onUpdate?.();toast.success("Evidence attached");}
        catch(err){failed(err);}finally{setPending(false);}
      }}>
        <input type="hidden" name="key" value={key}/>
        <select name="document" aria-label="Document type"><option value="">Supporting evidence</option>
          {(row.documents?.[data.stage]||[]).map(d=><option key={d} value={d}>{d}</option>)}
        </select>
        <input type="file" name="file" required aria-label="Evidence" className="max-w-full"/>
        <button disabled={pending}>Upload evidence</button>
      </form>}
      {correction&&<textarea aria-label="Reply" placeholder="What did you change?" maxLength={1500} value={reply} onChange={e=>write(e.target.value)}/>}
      {editable&&<button className="cw-primary" disabled={pending||(correction&&!reply.trim())} onClick={save}>{correction?"Resubmit correction":"Save contribution"}</button>}
    </div>;
}

export default function Room({pid,expanded=false,chatRequest=0,overview,onUpdate,status}){
  const base="/collaboration/"+pid;
  const location=useLocation();
  const credit=new URLSearchParams(location.search).get("credit");
  const chat=new URLSearchParams(location.search).has("chat");
  const linked=!!credit&&(expanded||!!overview);
  const [open,show]=useState(linked);
  const [data,set]=useState(null);
  const [messages,update]=useState([]);
  const [busy,lock]=useState(false);
  const [error,report]=useState("");
  const [tab,select]=useState(linked?"Assessment":"Discussion");
  useEffect(()=>{if(chat){select("Discussion");show(true);}},[chat,location.key]);
  useEffect(()=>{if(linked){select("Assessment");show(true);}},[linked,location.key]);
  useEffect(()=>{
    if(chatRequest){select("Discussion");show(true);}
  },[chatRequest]);
  const [kind,choose]=useState("Message");
  const [file,name]=useState("");
  const list=useRef(null);
  const view=tab==="Assessment"?"checklist":"summary";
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
  function enter(t){select(t);show(true);}
  const count=Object.values(overview?.decisions||{}).filter(d=>d.status==="Changes requested").length;
  return <>
    {expanded&&<h2 className="text-xl font-semibold">{data?.name||"Shared project"}</h2>}
    <div className="cw-tools">
      {expanded&&<button className="cw-primary" onClick={()=>enter("Assessment")}>Assessment</button>}
      {count>0&&<button className="cw-primary" onClick={()=>enter("Assessment")}>{count} changes requested →</button>}
      <button onClick={()=>enter("Discussion")}><MessagesSquare size={16}/>Project chat</button>
      <button onClick={()=>enter("Project files")}><FolderOpen size={16}/>Project files</button>
      {overview&&<button onClick={()=>enter("Team & access")}><Users size={16}/>Team & access</button>}
      {!expanded&&["forwarded","certified","rejected"].includes(status||overview?.project.status)&&<button onClick={()=>enter("Certification record")}>Certification record</button>}
      <button aria-label="Activity history" title="Activity history" onClick={()=>enter("Activity")}><History size={17}/></button>
    </div>
    {open&&<Panel close={()=>show(false)} title={tab==="Discussion"?"Project chat":tab}>
    {error&&<p role="alert">{error} <button onClick={refresh}>Retry</button></p>}
    {!error&&(!data||view!==data.view)&&<p role="status">Loading…</p>}
    {data&&view===data.view&&<div className="cw-room">
      {tab==="Team & access"&&data.role==="owner"&&<>
        <label><input type="checkbox" checked={data.assisted} disabled={busy||data.locked} onChange={e=>run(()=>api.put(base+"/assistance?enabled="+e.target.checked))}/> Allow my assigned reviewer to edit responses, add claims and attach evidence during review</label>
        <Directory pid={pid} refresh={refresh}/>
        {data.members.filter(m=>!m.team_id).map(m=><div key={m.id} className="cr-line">{m.name} · {m.level}
          <button disabled={busy} onClick={()=>run(()=>api.delete(base+"/members/"+m.id))}>Revoke</button></div>)}
      </>}
      {tab==="Certification record"&&<Passport base={base}/>}
      {tab==="Assessment"&&<Contribution key={location.key} {...{data,base,refresh,credit,onUpdate}}/>}
      {tab==="Activity"&&<Updates base={base}/>}
      {tab==="Project files"&&<>{overview&&<ProjectTools data={overview}/>}<Updates files base={base}/></>}
      {["Discussion","Meetings"].includes(tab)&&<div className="cr-line">{["Discussion","Meetings"].map(t=><button key={t} aria-pressed={tab===t} onClick={()=>select(t)}>{t}</button>)}</div>}
      {tab==="Meetings"&&<Agenda base={base} data={data}/>}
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
    </div>}
    </Panel>}
  </>;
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
