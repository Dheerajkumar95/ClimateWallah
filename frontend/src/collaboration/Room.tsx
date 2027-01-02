import StageOptions from "@/components/StageOptions";
import {projectStages, splitDocument} from "@/lib/stages";
import type {MessagePage, RoomMessage, RoomView} from "@/types/collaboration";
import type {Answer, Criterion, EvidenceFile, ProjectAssessment} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import {Checkbox,Panel} from "@/theme/Controls";
import Passport from "./Passport";
import {Updates,Attachment} from "./Updates";
import Access from "./Access";
import Worksheet from "./Worksheet";
import {History,Users} from "lucide-react";
import React,{useCallback,useEffect,useLayoutEffect,useRef,useState} from "react";
import {ask,askDiscard} from "@/theme/ask";
import {Link,useParams,useLocation} from "react-router-dom";
import {api,apiError} from "@/lib/api";
import {canOpenInEditor,fileEditing} from "@/components/files/editing";
import FileEditor from "@/components/files/FileEditor";
import {toast} from "sonner";
import {MessagesSquare,Paperclip,Send} from "lucide-react";
import "./room.css";
import "./certification-workspace.css";

type Channel="Message"|"Meeting"|"Action"|"Inspection";
const channels: Record<Channel,string>={Message:"Discussion",Meeting:"Meetings",Action:"Actions",Inspection:"Inspections"};
const capability: Record<Channel,string>={Message:"send_chat",Meeting:"meetings",Action:"actions",Inspection:"inspections"};
const can=(data: RoomView | null | undefined,right: string)=>data?.permissions?.includes(right)??["owner","reviewer","admin","editor"].includes(data?.role!);
const failed=(e: unknown)=>toast.error(apiError(e));
export function Invitations(){
  const [items,set]=useState<{id: string; name: string; level: string; accepted?: boolean}[]>([]);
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
  return <Room key={id} pid={id!} expanded/>;
}

interface ContributionProps {
  base: string;
  data: RoomView;
  refresh: () => Promise<void>;
  onUpdate?: () => void;
}
interface ClaimProps extends ContributionProps {
  row: Criterion;
  pending: boolean;
  setPending: (pending: boolean) => void;
  modified: React.RefObject<boolean>;
}

function Contribution({data,base,refresh,credit,onUpdate}: ContributionProps & {credit: string | null}){
  const [selected,pick]=useState(credit);
  const [pending,setPending]=useState(false);
  const modified=useRef(false);
  const rows=data.sections.flatMap(s=>s.criteria);
  const row=rows.find(r=>r.id===selected)||rows.find(r=>data.decisions[r.id]?.status==="Changes requested")||rows[0];
  if(!row)return <p>No available sections.</p>;
  return <section className="cert-assessment">
    <label className="cw-field-title" htmlFor="cw-current-requirement">Requirement</label>
    <select id="cw-current-requirement" aria-label="Requirement" className="w-full" value={row.id} disabled={pending} onChange={async e=>{
      const next=e.target.value;
      if(modified.current&&!await askDiscard("Discard unsaved changes and switch requirements?"))return;
      modified.current=false;
      pick(next);
    }}>
      {data.sections.map(s=><optgroup key={s.id} label={s.name}>{s.criteria.map(c=>
        <option key={c.id} value={c.id}>{c.code} · {c.name}{data.decisions[c.id]?.status && " — "+data.decisions[c.id]!.status}</option>)}</optgroup>)}
    </select>
    <Claim key={row.id} {...{row,base,data,refresh,onUpdate,pending,setPending,modified}}/>
  </section>;
}
function Claim({row,base,data,refresh,onUpdate,pending,setPending,modified}: ClaimProps){
  const key=row.id,decision=data.decisions[key];
  const [value,change]=useState<Answer>(data.responses[key]||{});
  const [reply,write]=useState("");
  const [file,setFile]=useState<File | null>(null);
  const [replacement,replace]=useState("");
  const [editing,edit]=useState<EvidenceFile | null>(null);
  const [issue,setIssue]=useState("");
  const [uploading,setUploading]=useState(false);
  const [changed,mark]=useState(false);
  const dirty=()=>{modified.current=true;mark(true);};
  const scope=data.sections.find(s=>s.criteria.some(i=>i.id===key))?.can_edit!==false;
  const requested=decision?.status==="Changes requested"&&data.status==="under_review";
  const correction=scope&&requested&&can(data,"edit");
  const editable=scope&&(correction||data.editable);
  const upload=scope&&can(data,"upload")&&(requested||["draft","changes_requested"].includes(data.status));
  const stages=projectStages({evidence_stage:data.stage,evidence_stages:data.evidence_stages});
  const own=(data.evidence[key]||[]).filter(f=>f.uploaded_by===data.me&&(stages.length?stages.includes(f.stage||""):!f.stage));
  const invalidPoints=!row.mandatory&&can(data,"claim")&&
    (value.claimed_points! as number<0||value.claimed_points! as number>row.max_points);
  async function save(){
    if(pending||file||invalidPoints)return;
    setPending(true);setIssue("");
    try{
      if(correction)await api.post(base+"/correction/"+key,{response:value,reply,version:data.version});
      else await api.put(base+"/contribute",{key,response:value,version:data.version});
      modified.current=false;mark(false);write("");
      toast.success(correction?"Correction sent to reviewer":"Contribution saved");
      await refresh();onUpdate?.();
    }catch(e){setIssue(apiError(e)||"Could not save your changes. Please retry.");}finally{setPending(false);}
  }
  return <div className="cw-claim cert-claim" aria-busy={pending}>
    <div className="cert-criterion">
      <div><small>{row.mandatory?"Mandatory requirement":"Credit"} · {row.code}</small>
        <h3>{row.name}</h3></div>
      {!row.mandatory&&<strong>{value.claimed_points??0} / {row.max_points} pts</strong>}
    </div>
    {decision&&<div className="cert-feedback" data-state={decision.status}>
      <strong>{decision.status}{decision.recommended_points!=null&&" · "+decision.recommended_points+" pts"}</strong>
      {decision.feedback&&<p><b>Reviewer feedback</b>{decision.feedback}</p>}
      {decision.reply&&<p><b>Previous reply</b>{decision.reply}</p>}
    </div>}
    {can(data,"assessment")&&<>
      <Worksheet item={row} response={value} patch={v=>{dirty();change(old=>({...old,...v}));}} tenant={data.tenant}
        disabled={!editable||pending||(!row.mandatory&&!can(data,"claim"))}/>
      {row.mandatory?<label className="cert-compliance"><Checkbox disabled={!editable||pending} checked={!!value.met}
        onChange={e=>{dirty();change({...value,met:e.target.checked});}}/> Compliance confirmed</label>:
        <label className="cert-points">Claimed points (max {row.max_points})
          <input type="number" min={0} max={row.max_points} aria-invalid={invalidPoints} disabled={!editable||pending||!can(data,"claim")}
            value={value.claimed_points??0} onChange={e=>{dirty();change({...value,claimed_points:Number(e.target.value)});}}/></label>}
      {invalidPoints&&<p role="alert">Enter a value between 0 and {row.max_points}.</p>}
      <label className="cert-field">Evidence and notes
        <textarea rows={3} placeholder="Describe how this requirement is met" disabled={!editable||pending}
          value={value.notes||""} onChange={e=>{dirty();change({...value,notes:e.target.value});}}/></label>
    </>}
    {can(data,"documents")&&<section className="cert-evidence">
      <h4>Supporting evidence <small>{(data.evidence[key]||[]).length} files</small></h4>
      {(data.evidence[key]||[]).map(f=><Attachment key={f.id} base={base} file={f} download={can(data,"download")} assessment
        actions={fileEditing&&upload&&can(data,"replace")&&own.includes(f)&&canOpenInEditor(f.filename)&&<button type="button" disabled={pending} onClick={()=>edit(f)}>Edit</button>}/>)}
      {editing&&<FileEditor base={base+"/files/"+editing.id} file={{id:editing.id,name:editing.original_name||editing.filename||"",edited:editing.edited}} close={()=>edit(null)}
        others={can(data,"download")?(data.evidence[key]||[]).filter(f=>f.id!==editing.id&&canOpenInEditor(f.filename)).map(f=>({id:f.id,name:f.original_name||f.filename||""})):[]}
        onSaved={()=>{refresh();onUpdate?.();}}/>}
      {!data.evidence[key]?.length&&<p>No files attached yet.</p>}
      {upload&&<form key={key} className="cert-upload" onSubmit={async e=>{
        e.preventDefault();
        if(!file||pending)return;
        const form=e.currentTarget, payload=new FormData(form);
        const picked=splitDocument(String(payload.get("document")||"\n"));
        payload.set("document",picked.document);
        if(picked.stage)payload.set("stage",picked.stage);
        setPending(true);setUploading(true);setIssue("");
        try{
          await api.post(base+"/contribute/file",payload);
          form.reset();setFile(null);replace("");modified.current=changed;
          await refresh();onUpdate?.();toast.success("Evidence attached");
        }catch(err){setIssue(apiError(err)||"Upload failed. Please try again.");}
        finally{setUploading(false);setPending(false);}
      }}>
        <input type="hidden" name="key" value={key}/>
        {can(data,"replace")&&own.length>0&&<label className="cert-field">Attachment
          <select name="replace_id" disabled={pending} value={replacement} onChange={e=>replace(e.target.value)} aria-label="Replace own attachment">
            <option value="">Add new attachment</option>{own.map(f=><option key={f.id} value={f.id}>Replace · {f.original_name||f.filename}</option>)}
          </select></label>}
        {!replacement&&<label className="cert-field">Document type
          <select name="document" disabled={pending} aria-label="Document type">
            <StageOptions stages={stages} documents={row.documents} general="Supporting evidence"/>
          </select></label>}
        <div className="cert-picker"><label>Choose file
          <input type="file" name="file" required disabled={pending} aria-label="Evidence"
            accept=".pdf,.doc,.docx,.xls,.xlsx,.csv,.png,.jpg,.jpeg,.webp,.dwg,.zip"
            onChange={e=>{const picked=e.target.files![0]||null;setFile(picked);modified.current=changed||!!picked;setIssue("");}}/>
        </label>
        <span>{file?file.name:"No file selected"}</span>
        {file&&<button type="button" disabled={pending} onClick={e=>{
          (e.currentTarget.form!.elements.namedItem("file") as HTMLInputElement).value="";setFile(null);modified.current=changed;
        }}>Clear</button>}</div>
        <button type="submit" disabled={pending||!file}>{uploading?"Uploading…":replacement?"Replace evidence":"Upload evidence"}</button>
      </form>}
    </section>}
    {correction&&<label className="cert-field">Reply to reviewer
      <textarea aria-label="Reply" rows={3} disabled={pending} placeholder="What did you change?" maxLength={1500} value={reply}
        onChange={e=>{dirty();write(e.target.value);}}/><small>{reply.length} / 1,500 characters</small></label>}
    {issue&&<p role="alert">{issue}</p>}
    {editable&&<div className="cert-resubmit">
      {file?<small>Upload or clear the selected file before saving.</small>:
        correction&&!reply.trim()?<small>Enter a reply to resubmit this correction.</small>:null}
      <button type="button" className="cw-primary" disabled={pending||!!file||invalidPoints||(correction&&!reply.trim())}
        onClick={save}>{pending&&!uploading?"Saving…":correction?"Resubmit correction":"Save contribution"}</button>
    </div>}
  </div>;
}

export default function Room({pid,energy=false,expanded=false,chatRequest=0,overview,onUpdate,status}: {pid: string; energy?: boolean; expanded?: boolean; chatRequest?: number; overview?: ProjectAssessment; onUpdate?: () => void; status?: string}){
  const base=energy?"/energy/audits/"+pid+"/room":"/collaboration/"+pid;
  const location=useLocation();
  const credit=new URLSearchParams(location.search).get("credit");
  const params=new URLSearchParams(location.search);
  const chat=params.get("chat")||(energy&&params.get("tab")==="messages"?"Message":""),access=!energy&&params.has("access");
  const linked=!energy&&!!credit&&(expanded||!!overview);
  const [open,show]=useState(linked);
  const [data,set]=useState<RoomView | null>(null);
  const [messages,update]=useState<RoomMessage[]>([]);
  const [busy,lock]=useState(false);
  const [error,report]=useState("");
  const [tab,select]=useState(linked?"Assessment":"Discussion");
  useEffect(()=>{if(chat){choose(Object.hasOwn(channels,chat)?chat as Channel:"Message");select("Discussion");show(true);}
    else if(access){select("Team & access");show(true);}},[chat,access,location.key]);
  useEffect(()=>{if(linked){select("Assessment");show(true);}},[linked,location.key]);
  useEffect(()=>{
    if(chatRequest){select("Discussion");show(true);}
  },[chatRequest]);
  const [kind,choose]=useState<Channel>("Message");
  const [clock,tick]=useState(Date.now);
  useEffect(()=>{
    if(!open||kind!=="Meeting")return;
    const next=Math.min(...messages.filter(m=>!m.done).map(m=>Date.parse(m.due!)).filter(d=>d>clock));
    if(!Number.isFinite(next))return;
    const timer=setTimeout(()=>tick(Date.now()),Math.min(2147483647,Math.max(1,next-Date.now())));
    return ()=>clearTimeout(timer);
  },[messages,clock,kind,open]);
  const [unread,dots]=useState<string[]>([]);
  const [file,name]=useState("");
  const list=useRef<HTMLDivElement>(null);
  const follow=useRef(true); // Show the newest message after the next render.
  const view=open&&tab==="Assessment"?"checklist":"summary";
  const sequence=useRef(0);
  const refresh=useCallback(async()=>{
    const token=++sequence.current;
    try{
      const r=await api.get(base,{params:{view}});
      if(token===sequence.current){set({...r.data,view});report("");}
    }catch(e){if(token===sequence.current){report(apiError(e));set(null);}}
  },[base,view]);
  useEffect(()=>{if(open||expanded)refresh();return()=>{sequence.current+=1;};},[open,expanded,refresh]);
  const me=data?.me;
  const [more,setMore]=useState(false);
  const [older,loadingOlder]=useState(false);
  const [offline,setOffline]=useState(false);
  const [version,reload]=useState(0);
  const rowsRef=useRef<RoomMessage[]>([]);
  const merge=useCallback((rows: RoomMessage[],prepend=false)=>{
    const old=rowsRef.current;
    const ids=new Set(rows.map(r=>r.id));
    const rest=old.filter(r=>!ids.has(r.id));
    const next=prepend?[...rows,...rest]:[...rest,...rows];
    rowsRef.current=next;
    update(next);
  },[]);
  useLayoutEffect(()=>{
    if(!follow.current||!list.current||!messages.length)return;
    follow.current=false;
    list.current.scrollTop=list.current.scrollHeight;
  },[messages]);
  async function loadEarlier(){
    const first=rowsRef.current[0];
    if(!first||older)return;
    loadingOlder(true);
    try{
      const {data:page}=await api.get<MessagePage>(base+"/feed",{params:{kind,before:first.created_at,cursor:first.id}});
      if(first!==rowsRef.current[0])return;
      const el=list.current, height=el?.scrollHeight;
      merge(page.rows,true);setMore(page.more);
      if(el)requestAnimationFrame(()=>{el.scrollTop+=el.scrollHeight-height!;});
    }catch(e){failed(e);}finally{loadingOlder(false);}
  }
  useEffect(()=>{
    rowsRef.current=[];follow.current=true;update([]);setMore(false);name("");setOffline(false);
  },[kind,open,base]);
  useEffect(()=>{
    if(!open||!me||tab!=="Discussion")return;
    let active=true, fetching=false, revision="", delay=4000, timer: ReturnType<typeof setTimeout> | undefined, denied=false;
    const controller=new AbortController();
    async function poll(){
      if(fetching||document.hidden||!active)return;
      fetching=true;
      clearTimeout(timer);
      try{
        const {data:page}=await api.get<MessagePage>(base+"/feed",{params:{revision,kind},signal:controller.signal});
        if(!active)return;
        dots(page.unread||[]);setOffline(false);
        const el=list.current;
        const bottom=el && el.scrollHeight-el.scrollTop-el.clientHeight<50;
        if(!page.unchanged){
          if(rowsRef.current.length<=40)setMore(page.more);
          if(bottom)follow.current=true;
          merge(page.rows);
          revision=page.revision;
        }
        delay=page.unchanged?Math.min(15000,delay+2000):4000;
        const visible=new Set<string | undefined>();
        if(el && document.hasFocus()){
          const bounds=el.getBoundingClientRect();
          el.querySelectorAll<HTMLElement>("article[data-message]").forEach(node=>{
            const r=node.getBoundingClientRect();
            if(r.bottom>Math.max(0,bounds.top)&&r.top<Math.min(window.innerHeight,bounds.bottom))visible.add(node.dataset.message!);
          });
        }
        for(const seen of [true,false]){
          if(denied)break;
          const ids=rowsRef.current.filter(m=>(m.updated_by||m.sender)!==me && visible.has(m.id)===seen &&
            !(seen?m.seen:m.delivered).includes(me!)).slice(-100).map(m=>m.id);
          if(ids.length)await api.put(base+"/receipts",{ids,seen}).then(()=>{
            for(const m of rowsRef.current)if(ids.includes(m.id)){
              if(!m.delivered.includes(me!))m.delivered.push(me!);
              if(seen&&!m.seen.includes(me!))m.seen.push(me!);
            }
          }).catch(e=>{if(e.response?.status===403)denied=true;else throw e;});
        }
      }catch(e){
        if(!active)return;
        if([401,403,404].includes((e as ApiFailure).response?.status!)){
          active=false;rowsRef.current=[];update([]);set(null);report("Access unavailable");
        }else{setOffline(true);delay=Math.min(delay*2,30000);}
      }finally{fetching=false;if(active)timer=setTimeout(poll,delay);}
    }
    poll();document.addEventListener("visibilitychange",poll);
    return()=>{active=false;controller.abort();clearTimeout(timer);document.removeEventListener("visibilitychange",poll);};
  },[open,me,base,tab,merge,version,kind]);
  async function run(fn: () => Promise<unknown>,form?: HTMLFormElement | null,refreshDetails=true){
    if(busy)return;
    lock(true);
    try{await fn();if(form){form.reset();name("");}if(refreshDetails)await refresh();}
    catch(e){failed(e);}finally{lock(false);}
  }
  function enter(t: string){select(t);show(true);}
  const count=Object.values(overview?.decisions||{}).filter(d=>d!.status==="Changes requested").length;
  return <>
    {expanded && data?.expert_stage && <p>Expert assistance · {data.expert_stage}</p>}
    {expanded&&<h2 className="text-xl font-semibold">{data?.name||"Shared project"}</h2>}
    <div className={energy?"cw-tools ea-room-tools":"cw-tools"}>
      {expanded&&(can(data,"assessment")||can(data,"documents"))&&<button className="cw-primary" onClick={()=>enter("Assessment")}>Assessment</button>}
      {count>0&&<button className="cw-primary" onClick={()=>enter("Assessment")}>{count} changes requested →</button>}
      {(!expanded||can(data,"read_chat"))&&<button onClick={()=>{choose("Message");enter("Discussion");}}><MessagesSquare size={16}/>Project chat</button>}
      {(overview||(can(data,"manage_team")&&expanded))&&<button onClick={()=>enter("Team & access")}><Users size={16}/>Team & access</button>}
      {expanded&&data?.status==="draft"&&can(data,"info")&&<button onClick={()=>enter("Project information")}>Edit project</button>}
      {expanded&&can(data,"submit")&&["draft","changes_requested"].includes(data?.status!)&&<button disabled={busy} onClick={async()=>await ask({title:"Submit for review?",message:"The assessment is locked while it is being reviewed.",action:"Submit project"})&&run(async()=>{await api.post("/client/projects/"+pid+"/submit");toast.success("Submitted for review");})}>Submit for review</button>}
      {!expanded&&["forwarded","certified","rejected"].includes((status||overview?.project.status)!)&&<button onClick={()=>enter("Certification record")}>Certification record</button>}
      <button aria-label="Activity history" title="Activity history" onClick={()=>enter("Activity")}><History size={17}/></button>
    </div>
    {!open&&expanded&&error&&<p role="alert">{error} <button onClick={refresh}>Retry</button></p>}
    {open&&<Panel close={()=>show(false)} title={tab==="Discussion"?"Project chat":tab}>
    {error&&<p role="alert">{error} <button onClick={refresh}>Retry</button></p>}
    {!error&&(!data||view!==data.view)&&<p role="status">Loading…</p>}
    {data&&view===data.view&&<div className="cw-room" data-pane={tab}>
      {tab==="Team & access"&&(data.role==="owner"||can(data,"manage_team"))&&<Access base={base} initial={params.get("member")}/>}
      {tab==="Project information"&&<form className="cw-stack" onSubmit={e=>{
        e.preventDefault();const fields=Object.fromEntries(new FormData(e.currentTarget));
        run(async()=>{await api.put(base+"/info",{...fields,version:data.version});toast.success("Project updated");show(false);});
      }}><label>Project name<input name="name" defaultValue={data.name} required/></label><label>City<input name="city" defaultValue={data.city}/></label><button disabled={busy}>Save changes</button></form>}
      {tab==="Certification record"&&<Passport base={base}/>}
      {tab==="Assessment"&&<Contribution key={location.key} {...{data,base,refresh,credit,onUpdate}}/>}
      {tab==="Activity"&&<Updates base={base} download={can(data,"download")}/>}
      {tab==="Discussion"&&<>
        {energy&&<div className="ea-room-title"><strong>{data.name}</strong><small>{data.locked?"View only":"Project conversation"}</small></div>}
        <nav className="cw-channels" aria-label="Project channels">{(Object.entries(channels) as [Channel, string][]).map(([k,label])=>
          <button key={k} disabled={busy} aria-pressed={kind===k} onClick={()=>choose(k)}>{label}{unread.includes(k)&&<i aria-label="Unread"/>}</button>)}</nav>
        {offline&&<p role="status">Connection interrupted. Retrying…</p>}
        {more&&<button disabled={older} onClick={loadEarlier}>Earlier messages</button>}
        <div ref={list} className="cr-feed">
          {!messages.length&&<p>No {kind==="Message"?"messages":channels[kind].toLowerCase()} yet.</p>}
          {messages.filter(m=>m.kind===kind).map(m=><article data-message={m.id} key={m.id} className={m.sender===me?"mine":""}>
            <strong>{m.name}</strong> <span className="studio-role">{m.role}</span> <small>{new Date(m.created_at).toLocaleString()}</small>
            {m.kind!=="Message"&&<p><b>{m.kind}</b> {m.due&&new Date(m.due).toLocaleString()}</p>}
            <p>{m.body}</p>
            {m.kind!=="Message"&&<div className="cr-line">
              {m.done?"Completed":"Open"} {m.last_update&&<small>{m.last_update.actor} · {new Date(m.last_update.at).toLocaleString()}</small>}
              {!(energy&&kind==="Meeting"&&m.done)&&!data.locked&&can(data,capability[kind])&&<button disabled={busy||(!m.done&&kind==="Meeting"&&(!m.due||Date.parse(m.due)>Math.max(clock,Date.now())))}
                className={m.done?"cw-quiet":""} onClick={async()=>{if(m.done&&!await ask({title:"Reopen this "+kind.toLowerCase()+"?",message:m.body,action:"Reopen"}))return;
                run(async()=>{await api.put(base+"/tasks/"+m.id+"?done="+!m.done);
                  merge(rowsRef.current.map(item=>item.id===m.id?{...item,done:!m.done}:item));reload(n=>n+1);
                },null,false);}}>{m.done?"Reopen":"Mark complete"}</button>}
            </div>}
            {m.filename&&<Attachment base={base} file={m} chat download={can(data,"download")}/>}
            {kind==="Message"&&m.sender===me&&<small className={m.seen.length?"text-green-700 cr-read":""}>{m.seen.length?"✓✓ Read by "+m.seen.length:m.delivered.length?"✓✓ Delivered":"✓ Sent"}</small>}
          </article>)}
        </div>
        {can(data,capability[kind])&&!data.locked&&<form key={kind} onSubmit={e=>{
          e.preventDefault();const form=e.currentTarget;const payload=new FormData(form);
          if(!(payload.get("file") as File | null)?.name)payload.delete("file");
          if(payload.get("due"))payload.set("due",new Date(payload.get("due") as string).toISOString());
          run(async()=>{await api.post(base+"/messages",payload);follow.current=true;reload(n=>n+1);},form,false);
        }}>
          <input type="hidden" name="kind" value={kind}/>
          {kind!=="Message"&&<label className="cr-line">{kind==="Meeting"?"Starts":"Due"} · local time<input type="datetime-local" aria-label="Date and time" name="due" required/></label>}
          <textarea rows={2} name="body" maxLength={4000} placeholder={kind==="Message"?"Write a message…":"Describe this "+kind.toLowerCase()+"…"}/>
          <div className="cr-line">{can(data,"upload")&&<label className="cursor-pointer"><Paperclip size={16} className="inline"/> {file||"Attach file · 10 MB"}
          <input type="file" name="file" className="sr-only" capture={kind==="Inspection"?"environment":undefined} accept={kind==="Inspection"?"image/jpeg,image/png,image/webp":".pdf,.png,.jpg,.jpeg,.webp,.docx,.xlsx,.csv"} onChange={e=>name(e.target.files![0]?.name||"")}/></label>}
          <button disabled={busy}><Send size={16} className="inline"/> {kind==="Message"?"Send":"Create "+kind.toLowerCase()}</button></div>
        </form>}
      </>}
    </div>}
    </Panel>}
  </>;
}


