import type {AccessGrant, AccessModel, AccessPerson} from "@/types/collaboration";
import type { ApiFailure } from "@/lib/api";
import {Checkbox, SearchField, Skeleton, ConfirmAction} from "@/theme/Controls";
import React,{useEffect,useState,useCallback} from "react";
import {Link} from "react-router-dom";
import {api,apiError} from "@/lib/api";
import {toast} from "sonner";
import {LockKeyhole} from "lucide-react";

const labels: Record<string, string>={viewer:"Viewer",contributor:"Contributor",editor:"Editor",manager:"Project Manager",custom:"Custom"};
const rights={project:"View project",assessment:"View assessment",documents:"View documents",download:"Download documents",upload:"Upload documents",replace:"Replace own documents",read_chat:"Read project chat",send_chat:"Send messages",edit:"Edit assessment",claim:"Claim credits",info:"Edit project information",meetings:"Manage meetings",actions:"Manage actions",inspections:"Manage inspections"};
const parents: Record<string, string>={download:"documents",upload:"documents",replace:"upload",edit:"assessment",claim:"edit",send_chat:"read_chat",meetings:"read_chat",actions:"read_chat",inspections:"read_chat"};
function config(person: AccessPerson,model: AccessModel): AccessGrant{
  const level=person.level||"viewer",perms=person.permissions||[];
  return {uid:(person.uid||person.id)!,level,sections:person.sections??null,
    permissions:level==="custom"?perms:model.presets[level],manage_team:perms.includes("manage_team"),submit:perms.includes("submit")};
}
function Options({model,value:v,change}: {model: AccessModel; value: AccessGrant; change: (value: AccessGrant) => void}){
  function toggle(k: string,on: boolean){
    const next=new Set(v.permissions);
    if(on){for(let key=k;key;key=parents[key])next.add(key);}
    else{
      next.delete(k);
      for(const key of next)for(let parent=parents[key];parent;parent=parents[parent])if(parent===k)next.delete(key);
    }
    change({...v,level:"custom",permissions:[...next],submit:false,manage_team:false});
  }
  return <div className="cw-options">
    <label>Role <select aria-label="Project role" value={v.level} onChange={e=>{
      const level=e.target.value;
      change({...v,level,permissions:model.presets[level]||v.permissions,manage_team:false,submit:false});
    }}>{Object.entries(labels).filter(([k])=>model.owner||k!=="manager").map(([k,title])=><option key={k} value={k}>{title}</option>)}</select></label>
    <div className="cw-checks">{Object.entries(rights).map(([k,title])=><label key={k}>
      <Checkbox checked={v.permissions.includes(k)} disabled={k==="project"} onChange={e=>toggle(k,e.target.checked)}/>{title}</label>)}</div>
    {v.level==="manager"&&model.owner&&<div className="cw-checks">
      {(["manage_team","submit"] as const).map(k=><label key={k}><Checkbox checked={v[k]} onChange={e=>change({...v,[k]:e.target.checked,sections:e.target.checked?null:v.sections})}/>
        {k==="submit"?"Submit for review":"Manage project team"} · owner grant</label>)}</div>}
    <small><LockKeyhole size={13} className="inline"/> Payments, project deletion and certification approval cannot be delegated.</small>
    {(v.manage_team||v.submit)?<p>Delegated managers require all sections.</p>:<details><summary>Section access · {v.sections?"Restricted":"All sections"}</summary>
      {model.sections.map(s=><label className="cw-person" key={s.slug}>{s.name}
        <select aria-label={s.name} value={v.sections?.[s.slug]||"edit"} onChange={e=>{
          const sections={...(v.sections||Object.fromEntries(model.sections.map(i=>[i.slug,"edit"]))),[s.slug]:e.target.value};
          change({...v,sections:Object.values(sections).every(m=>m==="edit")?null:sections});
        }}><option value="edit">Use role permissions</option><option value="view">View only</option><option value="none">No access</option></select>
      </label>)}</details>}
  </div>;
}
export default function Access({base,initial}: {base: string; initial: string | null}){
  const [model,set]=useState<AccessModel | null>(null),[filter,search]=useState(""),[busy,lock]=useState(false);
  const [editing,focusEditor]=useState<string | null>(null);
  const activeEditor=React.useRef<HTMLDetailsElement>(null);
  useEffect(()=>{
    if(editing && activeEditor.current){
      activeEditor.current.open=true;
      activeEditor.current.querySelector("summary")?.focus();
      activeEditor.current.scrollIntoView({block:"nearest"});
      focusEditor(null);
    }
  },[editing]);
  const [drafts,edit]=useState<Record<string, AccessGrant>>({}),[error,report]=useState("");
  const load=useCallback(async (first: boolean)=>{
    report("");
    try{
      const {data}=await api.get<AccessModel>(base+"/access");
      set(data);
      const person=first&&data.owner&&!data.locked&&(data.members.find(m=>m.id===initial)||data.team.find(m=>m.uid===initial));
      edit(person&&!person.blocked?{[initial!]:config(person,data)}:{});
    }catch(e){report(apiError(e)||"Refresh team access.");}
  },[base,initial]);
  useEffect(()=>{load(true);},[load]);
  if(error)return <button onClick={()=>load(false)}>{error} Retry</button>;
  if(!model)return <Skeleton label="Loading team…"/>;
  const {owner,members,team,locked}=model;
  const assigned=new Set(members.map(m=>m.id));
  const remaining=team.filter(p=>!assigned.has(p.uid));
  const query=filter.trim().toLowerCase();
  const available=remaining.filter(p=>[p.name,p.email,p.designation].join(" ").toLowerCase().includes(query));
  const selected=Object.values(drafts);
  function pick(people: AccessPerson[],checked: boolean){
    const next={...drafts};
    for(const p of people){
      const id=(p.uid||p.id)!;
      if(!checked)delete next[id];
      else if(!next[id])next[id]=config(!owner&&p.level==="manager"?{...p,level:"viewer"}:p,model!);
    }
    edit(next);
  }
  async function run(fn: () => Promise<{data: {unavailable?: number}}>){
    lock(true);
    try{
      const {data}=await fn();
      if(data.unavailable)toast.warning("Saved. Invitation email unavailable for "+data.unavailable+" member(s).");
      else toast.success("Project access updated");
      await load(false);
    }catch(e){toast.error(apiError(e));if((e as ApiFailure).response?.status===409)await load(false);}
    finally{lock(false);}
  }
  const save=(assignments: AccessGrant[])=>run(()=>api.put(base+"/access",{assignments,version:model.version}));
  return <fieldset disabled={busy||locked} aria-busy={busy} className="cw-access">
    {locked&&<p>Project locked · read only</p>}
    {owner&&model.expert&&<p>Expert editing is included until submission. Manage team access below.</p>}
    {owner&&!model.expert&&<label className="cw-assistance"><Checkbox checked={model.assisted} onChange={e=>{const on=e.target.checked;run(()=>api.put(base+"/assistance?enabled="+on+"&assignment_version="+(model.assignment_version||0)));}} disabled={!!selected.length}/><span><strong>Reviewer editing access</strong><small>Allow the reviewer to edit responses, claim credits and attach evidence.</small></span></label>}
    <div className="cw-person"><div><strong>Assign team members</strong><small>Invitations expire in 7 days.</small></div>{owner&&<Link to="/portal/team">My Team ↗</Link>}</div>
    <SearchField value={filter} aria-label="Search team" placeholder="Name, email or designation" onChange={e=>search(e.target.value)}/>
    {available.length>0&&<label className="cert-select-all"><Checkbox mixed={available.some(p=>drafts[p.uid]) && !available.every(p=>drafts[p.uid])} checked={available.every(p=>drafts[p.uid])} onChange={e=>pick(available,e.target.checked)}/> Select all results ({available.length})</label>}
    <div className="cw-directory" aria-label="Available team members">{available.map(p=><label key={p.uid} className="cw-person">
      <Checkbox checked={!!drafts[p.uid]} onChange={e=>pick([p],e.target.checked)}/>
      <span className="cw-avatar" aria-hidden="true">{p.name[0]}</span><span><strong>{p.name}</strong><small>{[p.designation,p.email].filter(Boolean).join(" · ")}</small></span></label>)}</div>
    {!available.length&&<div role="status" className="cert-no-team">
      {query?<><strong>No matching members</strong><button type="button" aria-pressed="false" onClick={()=>search("")}>Clear search</button></>:
        !team.length?<><strong>No active team members yet</strong><p>{owner?"Invite someone from My Team. Once they accept, you can assign them here.":"Ask the project owner to invite members first."}</p></>:
        <strong>All available members are assigned.</strong>}
    </div>}
    {selected.map(v=><details ref={editing===v.uid?activeEditor:null} className="cw-editor" open={selected.length===1} key={v.uid}>
      <summary>{team.find(p=>p.uid===v.uid)?.name||members.find(m=>m.id===v.uid)?.name} · {labels[v.level]}</summary>
      <Options model={model} value={v} change={next=>edit({...drafts,[v.uid]:next})}/>
    </details>)}
    {!!selected.length&&<div className="cr-line cert-save"><button aria-pressed="false" onClick={()=>edit({})}>Cancel</button>
      <button disabled={selected.length>50} onClick={()=>save(selected)}>{busy?"Saving…":"Save access · "+selected.length}</button>{selected.length>50&&"Choose up to 50 at a time."}</div>}
    <h3 className="cw-assigned-heading">Assigned members <span>{members.length}</span></h3>
    {!members.length&&team.length>0&&<small>No one has project access yet. Select members above to assign roles.</small>}
    {members.map(m=>{
      const status=m.blocked?"Blocked":m.accepted?"Active":Date.parse(m.expires!)<=Date.now()?"Expired":"Pending";
      return <div key={m.id} className="cw-person"><div><b>{m.name}</b><small>{labels[m.level!]} · {m.sections?"Restricted":"All sections"}</small></div>
        <span className="cw-pill" data-state={status.toLowerCase()}>{status}</span>
        {!m.blocked&&(owner||m.level!=="manager")&&<>
          <button aria-pressed="false" onClick={()=>{if(!drafts[m.id])focusEditor(m.id);pick([m],!drafts[m.id]);}}>{drafts[m.id]?"Cancel edit":"Permissions"}</button>
          {!m.accepted&&<button disabled={!!selected.length} onClick={()=>save([{...config(m,model),resend:true}])}>Resend</button>}
          <ConfirmAction disabled={!!selected.length} className="cw-quiet" message={"Remove "+m.name+" from this project?"} onConfirm={()=>run(()=>api.delete(base+"/members/"+m.id))}>Revoke</ConfirmAction></>}
      </div>;
    })}
  </fieldset>;
}
