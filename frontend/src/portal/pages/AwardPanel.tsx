import type {AwardFiling, AwardRecord} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import React,{useCallback,useState,useEffect} from "react";
import {API,api,apiError} from "@/lib/api";
import {toast} from "sonner";
export default function AwardPanel({pid,admin=false}: {pid: string; admin?: boolean}){
 const path="/collaboration/"+pid+"/award";
 const [record,set]=useState<AwardRecord | null>(null);
 const [busy,lock]=useState(false);
 const load=useCallback(()=>api.get(path+"/status").then(r=>set(r.data)).catch(()=>set(null)),[path]);
 useEffect(()=>{load();},[load]);
 if(!record?.eligible)return null;
 const a=record.award;
 async function submit(event: React.FormEvent<HTMLFormElement>,publish: boolean){
   event.preventDefault();lock(true);
   const form=new FormData(event.currentTarget);
   try{
     if(publish){
       const r=await api.post(path+"/"+a.id+"/publish",{number:form.get("number"),verified_against_authority:true});
       if(r.data.delivery==="failed")toast.error("Published. Email delivery failed. Retry after checking mail settings.");
       else toast.success("Certificate published and emailed");
     }else await api.post(path+"/upload",form);
     await load();
   }catch(e){toast.error(apiError((e as ApiFailure).response?.data?.detail));}finally{lock(false);}
 }
 return <section className="cw-room">
   <Filing key={record.filing.revision} filing={record.filing} path={path} admin={admin} load={load}/>
   {(admin||a.verified)&&record.filing.status!=="Declined"&&<>
   <h2 className="font-semibold">{a.verified?"Official IGBC award · "+a.level:"Authority-issued PDF"}</h2>
   {a.id&&<p>{a.number} · {a.level} · <a target="_blank" rel="noreferrer" href={API+path+"/pdf"}>Open certificate ↗</a></p>}
   {admin&&!a.verified&&<form onSubmit={e=>submit(e,false)} className="cr-line">
     <input required name="number" placeholder="Certificate reference"/>
     <select aria-label="Certificate level" name="level">{["Certified","Silver","Gold","Platinum"].map(v=><option key={v}>{v}</option>)}</select>
     <input aria-label="Certificate PDF" name="file" type="file" accept=".pdf" required/><button disabled={busy}>Upload for verification</button>
   </form>}
   {admin&&a.id&&<p>Email delivery · {a.delivery||"Not sent"}</p>}
   {admin&&a.id&&![ "sending","sent"].includes(a.delivery!)&&<form key={a.id} onSubmit={e=>submit(e,true)} className="cr-line">
     <label><input type="checkbox" required/> I verified this PDF, reference and level against the authority record.</label>
     <input name="number" placeholder="Repeat certificate reference" required/>
     <button disabled={busy}>{a.verified?"Retry email":"Publish and email owner"}</button>
   </form>}
   </>}
 </section>;
}


function Filing({filing,path,admin,load}: {filing: AwardFiling; path: string; admin: boolean; load: () => Promise<void>}){
  const [busy,lock]=useState(false);
  const [status,set]=useState(filing.next[0]||"");
  async function save(e: React.FormEvent<HTMLFormElement>){
    e.preventDefault();
    const fields=Object.fromEntries(new FormData(e.currentTarget));
    lock(true);
    try{
      await api.post(path+"/filing",{...fields,expected_revision:filing.revision});
      toast.success("Filing record updated");await load();
    }catch(error){toast.error(apiError((error as ApiFailure).response?.data?.detail));}
    finally{lock(false);}
  }
  return <div className="mb-4 border-b pb-4">
    <div className="cr-line"><h2 className="font-semibold">IGBC filing</h2>
      <strong className="rounded-full bg-emerald-50 px-3 py-1 text-sm">{filing.status}</strong>
      {filing.reference&&<span>Reference · {filing.reference}</span>}
    </div>
    <p className="text-sm">Your team files the submission package through the authority portal. An administrator records updates here.</p>
    <ol className="my-3 border-l pl-4">{filing.events.map((e,i)=><li key={i} className="mb-3">
      <strong>{e.status}</strong> · {e.occurred} · {e.actor}<p>{e.note}</p>
    </li>)}</ol>
    {admin&&!!filing.next.length&&<details><summary>Record an external update</summary>
      <form onSubmit={save} className="my-3 grid gap-3 sm:grid-cols-2">
        <label>Status <select name="status" value={status} onChange={e=>set(e.target.value)}>
          {filing.next.map(s=><option key={s}>{s}</option>)}</select></label>
        <label>Event date <input type="date" required name="occurred" min={filing.events.at(-1)?.occurred}/></label>
        <label>Portal reference <input name="reference" required maxLength={100} readOnly={status!=="Filed"} defaultValue={filing.reference}/></label>
        <label>Update visible to client<textarea name="note" maxLength={1000} required={["Clarification requested","Response filed","Declined"].includes(status)}/></label>
        <button disabled={busy}>Save record</button>
      </form>
    </details>}
  </div>;
}
