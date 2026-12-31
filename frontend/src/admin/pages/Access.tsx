import type {AdminAccess, AdminAccount, GrantChange, PermissionLevel} from "@/types/admin";
import type { ApiFailure } from "@/lib/api";
import {Checkbox} from "@/theme/Controls";
import React,{useEffect,useState} from "react";
import {api,apiError} from "@/lib/api";
import {toast} from "sonner";

const empty = {name:"",email:"",password:"",permissions:{},blocked_actions:[],active:true};
export default function Access(){
  const [list,setList]=useState<AdminAccess>({modules:[],accounts:[]});
  const [form,set]=useState<AdminAccount>(empty);
  const [busy,lock]=useState(false);
  const [error,fail]=useState("");
  async function load(){
    try{setList((await api.get("/access/admins")).data);}
    catch(e){fail(apiError((e as ApiFailure).response?.data?.detail));}
  }
  useEffect(()=>{load();},[]);
  async function save(e: React.FormEvent){
    e.preventDefault(); lock(true);
    try{
      if(form.id) await api.put("/access/admins/"+form.id,{active:form.active,permissions:form.permissions,blocked_actions:form.blocked_actions||[]});
      else await api.post("/access/admins",form);
      set(empty);toast.success("Administrator access saved");await load();
    }catch(err){toast.error(apiError((err as ApiFailure).response?.data?.detail));}finally{lock(false);}
  }
  if(error)return <p role="alert">{error}</p>;
  return <div className="studio-access">
    <header className="studio-hero"><div><small>SUPER ADMIN · ACCESS CONTROL</small><h1>Administrator access</h1><p>Choose an administrator and set their permissions.</p></div><strong>{list.accounts.length} accounts</strong></header>
    <div className="cw-grant-layout">
      <section className="cw-account-list rounded-xl border bg-white p-4">
        <button className="mb-3 rounded-lg border px-4 py-2" onClick={()=>set(empty)}>+ New administrator</button>
        {list.accounts.map(a=><button key={a.id} aria-pressed={form.id===a.id} className="cw-account-option" onClick={()=>set(a)}>{a.name} · {a.active?"Active":"Disabled"}<small className="block">{a.email}</small></button>)}
      </section>
      <form onSubmit={save} className="grid min-w-0 gap-4 rounded-xl border bg-white p-5">
        <h2>{form.id?form.name:"New administrator"}</h2>
        {(form.id?["name","email"]:["name","email","password"]).map(k=><label key={k} className="capitalize">{k}
          <input className="mt-1 block w-full rounded-lg border p-2" type={k==="name"?"text":k} required autoComplete={k==="password"?"new-password":"off"} minLength={k==="password"?12:2} disabled={!!form.id} value={form[k as "name" | "email" | "password"]} onChange={e=>set({...form,[k]:e.target.value})}/></label>)}
        <label><Checkbox role="switch" checked={form.active} onChange={e=>set({...form,active:e.target.checked})}/> Account active</label>
        <section className="studio-matrix" aria-label="Module permissions">
          <div><b>Module</b><b>View</b><b>Manage</b></div>
          {list.modules.map(k=>{
            const current=form.permissions[k];
            function grant(next: PermissionLevel | null){
              const permissions={...form.permissions};
              if(next)permissions[k]=next;
              else delete permissions[k];
              set({...form,permissions});
            }
            return <div key={k}><span>{k.replace(/_/g," ")}</span>
              <Checkbox aria-label={"View "+k} checked={!!current} onChange={e=>grant(e.target.checked?"view":null)}/>
              <Checkbox aria-label={"Manage "+k} checked={current==="manage"} onChange={e=>grant(e.target.checked?"manage":"view")}/>
            </div>;
          })}
        </section>
        <p className="text-xs">Manage includes View. Clearing View removes both permissions.</p>
        {Object.values(list.actions||{}).some(m=>form.permissions[m]==="manage")&&<h3>Allowed actions</h3>}
        {Object.entries(list.actions||{}).filter(([,module])=>form.permissions[module]==="manage").map(([action])=>
          <label key={action} className="flex items-center gap-2 text-sm">
            <Checkbox checked={!(form.blocked_actions||[]).includes(action)} onChange={e=>{
              const blocked=new Set(form.blocked_actions||[]);
              if(e.target.checked)blocked.delete(action);else blocked.add(action);
              set({...form,blocked_actions:[...blocked]});
            }}/>{({assign:"Assign reviewers",finalize:"Approve final reviews",awards:"Publish authority documents",publish:"Publish checklists",gateway:"Configure payment gateway",payouts:"Manage payouts",credentials:"Reset reviewer passwords",assign_audits:"Assign energy auditors"} as Record<string, string>)[action]}
          </label>)}
        {form.id&&<GrantHistory key={form.id} id={form.id}/>}
        <button disabled={busy||!list.modules.length} className="rounded-lg bg-[#19523c] p-3 text-white">{form.id?"Update permissions":"Create administrator"}</button>
      </form>
    </div>
  </div>;
}

function GrantHistory({id}: {id: string}){
  const [rows,set]=useState<GrantChange[] | null>(null);
  return <details onToggle={e=>{
    if(e.currentTarget.open&&!rows)api.get("/access/admins/"+id+"/history").then(r=>set(r.data)).catch(()=>toast.error("History unavailable"));
  }}>
    <summary className="cursor-pointer text-sm font-medium">Recent permission changes</summary>
    {rows?.map((r,i)=><div className="border-t py-2 text-sm" key={i}>
      <p>{new Date(r.at).toLocaleString()} · {r.active?"Enabled":"Disabled"} · {r.by}</p>
      <p>{Object.entries(r.permissions||{}).map(([key,v])=>key+" ("+v+")").join(", ")||"No modules"}</p>
      {!!r.blocked_actions?.length&&<p>Restricted · {r.blocked_actions.join(", ")}</p>}
    </div>)}
  </details>;
}
