import type {TeamDirectory, TeamMember, TeamProject} from "@/types/collaboration";
import {Panel, SearchField, EmptyState, ConfirmAction} from "@/theme/Controls";
import React,{useState,useEffect} from "react";
import {Link} from "react-router-dom";
import {Users,UserPlus,History} from "lucide-react";
import {api,apiError} from "@/lib/api";
import {toast} from "sonner";
import "./team.css";

const failure=(e: unknown)=>toast.error(apiError(e)||"Could not save. Please retry.");
const date=(s: string)=>new Date(s).toLocaleString();
const blank={name:"",designation:"",email:"",level:"viewer"};

export {Panel};

function Grants({member,projects,run,busy}: {member: TeamMember; projects: TeamProject[]; run?: unknown; busy?: boolean}){
  return <div className="cw-stack"><h3>Project access</h3>
    {projects.length===0&&<p>No projects available.</p>}
    {projects.map(p=>{
      const m=p.members?.find(i=>i.id===member.uid);

      const locked=["certified","rejected","forwarded"].includes(p.status);
      const expired=m&&!m.accepted&&Date.parse(m.expires)<=Date.now();
      return <div className="cw-person" key={p.id}>
        <div><strong>{p.name}</strong><small>{m?(m.accepted?"Active":expired?"Expired":"Pending"):"Unassigned"}</small></div>
        <Link to={"/portal/projects/"+p.id+"?access=1&member="+encodeURIComponent(member.uid)}>{locked?"View":m?"Manage":"Assign"} →</Link>
      </div>;
    })}
  </div>;
}

export function Directory({pid,refresh}: {pid?: string; refresh?: () => Promise<void>}){
  const [data,set]=useState<TeamDirectory | null>(null),[filter,search]=useState(""),[busy,lock]=useState(false);
  const [selected,pick]=useState<string | null>(null),[editing,edit]=useState(false);
  const [error,report]=useState(false);
  async function load(){
    try{set((await api.get("/team")).data);report(false);}catch(e){report(true);failure(e);}
  }
  useEffect(()=>{load();},[]);
  async function run(fn: () => Promise<{data: {delivery?: string}}>,close=false){
    if(busy)return;
    lock(true);
    try{
      const r=await fn();
      if(r.data.delivery==="unavailable")toast.warning("Invitation saved. Email unavailable. Check mail settings before resending.");
      else toast.success(r.data.delivery==="sent"?"Invitation sent":"Team updated");
      if(close)pick(null);
      await load();
      if(refresh)await refresh();
    }catch(e){failure(e);}finally{lock(false);}
  }
  if(error)return <button onClick={load}>Retry loading team</button>;
  if(!data)return <p role="status">Loading team…</p>;
  const projects=data.projects.filter(p=>!pid||p.id===pid);
  const list=data.members.filter(m=>(!pid||m.status==="active")&&[m.name,m.email,m.designation,m.status].join(" ").toLowerCase().includes(filter.toLowerCase()));
  const member=data.members.find(m=>m.id===selected);
  const act=(m: {id: string},a: string,body?: object)=>run(()=>api.post("/team/"+m.id+"/"+a,body),true);
  return <section className="cw-team">
    {!pid&&data.incoming.map(m=><div key={m.id} className="cw-person">
      <div><strong>{m.inviter} invited you · {m.designation}</strong><small>Expires {date(m.expires)}</small></div>
      <button disabled={busy} onClick={()=>act(m,"decline")}>Decline</button><button className="cw-primary" disabled={busy} onClick={()=>act(m,"accept")}>Accept</button>
    </div>)}
    <div className="cw-person"><div><h2>{pid?"Assign team members":"My Team"}</h2><small>{pid?"Each person accepts their project invitation.":"Manage your organisation and individual project access."}</small></div>
      {pid?<Link to="/portal/team">Manage team ↗</Link>:<button className="cw-primary" onClick={()=>{edit(true);pick("new");}}><UserPlus size={16}/> Invite member</button>}</div>
    <SearchField aria-label="Search team" placeholder="Search by name, email, role or status" value={filter} onChange={e=>search(e.target.value)}/>
    {!list.length&&<EmptyState>No matching members.</EmptyState>}
    {list.map(m=>{
      const assigned=projects.filter(p=>p.members?.some(i=>i.id===m.uid));
      return <div className="cw-person" key={m.id}>
        <span className="cw-avatar">{m.name[0].toUpperCase()}</span>
        <div><strong>{m.name}</strong> · {m.designation}<small>{m.email}</small></div>
        <span className="cw-pill" data-state={m.status}>{pid?(assigned.length?"Assigned":"Available"):m.status}</span>
        {!pid&&<small>{m.status==="active"?assigned.length+" projects":m.status==="pending"?"Expires "+date(m.expires):""}</small>}
        <button aria-label={"Manage "+m.name} onClick={()=>{pick(m.id);edit(false);}}>{pid?"Access":"•••"}</button>
      </div>;
    })}
    {(member||selected==="new")&&<Panel title={member?.name||"Invite member"} close={()=>pick(null)}>
      {editing?<form className="cw-stack" onSubmit={e=>{
        e.preventDefault();const v=Object.fromEntries(new FormData(e.currentTarget));
        if(member)act(member!,"edit",v);else run(()=>api.post("/team",v),true);
      }}>
        {(["name","email","designation"] as const).map(k=><label key={k}>{k==="designation"?"Designation":k==="name"?"Full name":"Work email"}
          <input required maxLength={k==="email"?254:100} type={k==="email"?"email":"text"} readOnly={!!member&&k==="email"} name={k} defaultValue={(member||blank)[k]}/></label>)}
        <label>Default access for new invitations<select name="level" defaultValue={member?.level||"viewer"}><option value="viewer">Viewer</option><option value="contributor">Contributor</option><option value="editor">Editor</option><option value="manager">Project Manager</option></select></label>
        {!member&&<small>Invitation valid for 7 days. The recipient signs in or verifies their email and creates a password. Assign projects after acceptance.</small>}
        <button className="cw-primary" disabled={busy}>{member?"Save changes":"Send invitation"}</button>
      </form>:<>
        <p>{member!.email} · {member!.status}</p>
        {member!.status==="active"&&<Grants {...{member,projects,run,busy} as {member: TeamMember; projects: TeamProject[]; run: unknown; busy: boolean}}/>}
        {!pid&&<>
          <div className="cr-line"><button onClick={()=>edit(true)}>Edit details</button>
          {["active","blocked"].includes(member!.status)?<button disabled={busy} onClick={()=>act(member!,member!.status==="active"?"block":"unblock")}>{member!.status==="active"?"Block":"Unblock"}</button>:<button disabled={busy} onClick={()=>act(member!,"resend")}>Resend invitation</button>}
          <ConfirmAction disabled={busy} message={member!.status==="pending"?"Cancel the invitation for "+member!.name+"?":"Remove "+member!.name+" and revoke all project access?"} onConfirm={()=>act(member!,"remove")}>{member!.status==="pending"?"Cancel invitation":"Remove"}</ConfirmAction></div>
          <details><summary aria-label="Member history"><History size={17}/></summary>{[...member!.history].reverse().map((h,i)=><p key={i}>{h.actor} · {h.kind} · {date(h.at)}</p>)}</details>
        </>}
      </>}
    </Panel>}
  </section>;
}

export default function Team({join}: {join?: boolean}){
  if(!join)return <Directory/>;
  return <main className="cw-team cw-stack max-w-lg mx-auto my-12"><Users/><h2>Join your ClimateWallah team</h2>
    <p>Use the email address that received the invitation. Review the invitation in My Team after signing in.</p>
    <Link to="/portal/login" state={{from:{pathname:"/portal/team"}}}>Sign in →</Link>
    <Link to="/portal/register?invite=1">Create an account →</Link></main>;
}
