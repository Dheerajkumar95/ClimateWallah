import React,{useEffect,useState} from "react";
import {api,apiError} from "@/lib/api";
import {toast} from "sonner";

const empty = {name:"",email:"",password:"",permissions:{},blocked_actions:[],active:true};
export default function Access(){
  const [list,setList]=useState({modules:[],accounts:[]});
  const [form,set]=useState(empty);
  const [busy,lock]=useState(false);
  const [error,fail]=useState("");
  async function load(){
    try{setList((await api.get("/access/admins")).data);}
    catch(e){fail(apiError(e.response?.data?.detail));}
  }
  useEffect(()=>{load();},[]);
  async function save(e){
    e.preventDefault(); lock(true);
    try{
      if(form.id) await api.put("/access/admins/"+form.id,{active:form.active,permissions:form.permissions,blocked_actions:form.blocked_actions||[]});
      else await api.post("/access/admins",form);
      set(empty);toast.success("Administrator access saved");await load();
    }catch(err){toast.error(apiError(err.response?.data?.detail));}finally{lock(false);}
  }
  if(error)return <p role="alert">{error}</p>;
  return <div className="mx-auto max-w-5xl">
    <h1 className="mb-5 text-2xl font-semibold">Administrator access</h1>
    <div className="grid gap-5 md:grid-cols-[1fr_2fr]">
      <section className="rounded-xl border bg-white p-4">
        <button className="mb-3 rounded-lg border px-4 py-2" onClick={()=>set(empty)}>+ New administrator</button>
        {list.accounts.map(a=><button key={a.id} className="block w-full break-all border-t py-3 text-left" onClick={()=>set(a)}>{a.name} · {a.active?"Active":"Disabled"}<small className="block">{a.email}</small></button>)}
      </section>
      <form onSubmit={save} className="grid gap-4 rounded-xl border bg-white p-5">
        {(form.id?["name","email"]:["name","email","password"]).map(k=><label key={k} className="capitalize">{k}
          <input className="mt-1 block w-full rounded-lg border p-2" type={k==="name"?"text":k} required autoComplete={k==="password"?"new-password":"off"} minLength={k==="password"?12:2} disabled={!!form.id} value={form[k]} onChange={e=>set({...form,[k]:e.target.value})}/></label>)}
        <label><input type="checkbox" checked={form.active} onChange={e=>set({...form,active:e.target.checked})}/> Account active</label>
        {list.modules.map(k=><label key={k} className="flex items-center justify-between border-t pt-2 capitalize">{k}
          <select className="rounded-lg border p-2" value={form.permissions[k]||""} onChange={e=>{
            const permissions={...form.permissions};if(e.target.value)permissions[k]=e.target.value;else delete permissions[k];set({...form,permissions});
          }}><option value="">No access</option><option value="view">View</option><option value="manage">Manage</option></select></label>)}
        {Object.entries(list.actions||{}).filter(([,module])=>form.permissions[module]==="manage").map(([action])=>
          <label key={action} className="flex items-center gap-2 text-sm">
            <input type="checkbox" checked={!(form.blocked_actions||[]).includes(action)} onChange={e=>{
              const blocked=new Set(form.blocked_actions||[]);
              if(e.target.checked)blocked.delete(action);else blocked.add(action);
              set({...form,blocked_actions:[...blocked]});
            }}/>{{assign:"Assign reviewers",finalize:"Approve final reviews",awards:"Publish authority documents",publish:"Publish checklists",gateway:"Configure payment gateway",payouts:"Manage payouts",credentials:"Reset reviewer passwords",assign_audits:"Assign energy auditors"}[action]}
          </label>)}
        {form.id&&<GrantHistory key={form.id} id={form.id}/>}
        <button disabled={busy||!list.modules.length} className="rounded-lg bg-[#19523c] p-3 text-white">{form.id?"Update permissions":"Create administrator"}</button>
      </form>
    </div>
  </div>;
}

function GrantHistory({id}){
  const [rows,set]=useState(null);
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
