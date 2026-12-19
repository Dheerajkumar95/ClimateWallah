import React,{useCallback,useState,useEffect} from "react";
import {API,api,apiError} from "@/lib/api";
import {toast} from "sonner";
export default function AwardPanel({pid,admin=false}){
 const path="/collaboration/"+pid+"/award";
 const [record,set]=useState(null);
 const [busy,lock]=useState(false);
 const load=useCallback(()=>api.get(path+"/status").then(r=>set(r.data)).catch(()=>set(null)),[path]);
 useEffect(()=>{load();},[load]);
 if(!record?.eligible||(!admin&&!record.award.verified))return null;
 const a=record.award;
 async function submit(event,publish){
   event.preventDefault();lock(true);
   const form=new FormData(event.currentTarget);
   try{
     if(publish){
       const r=await api.post(path+"/"+a.id+"/publish",{number:form.get("number"),verified_against_authority:true});
       if(r.data.delivery==="failed")toast.error("Published. Email delivery failed. Retry after checking mail settings.");
       else toast.success("Certificate published and emailed");
     }else await api.post(path+"/upload",form);
     await load();
   }catch(e){toast.error(apiError(e.response?.data?.detail));}finally{lock(false);}
 }
 return <section className="cw-room">
   <h2 className="font-semibold">{a.verified?"Official IGBC award · "+a.level:"Authority-issued PDF"}</h2>
   {a.id&&<p>{a.number} · {a.level} · <a target="_blank" rel="noreferrer" href={API+path+"/pdf"}>Open certificate ↗</a></p>}
   {admin&&!a.verified&&<form onSubmit={e=>submit(e,false)} className="cr-line">
     <input required name="number" placeholder="Certificate reference"/>
     <select name="level">{["Certified","Silver","Gold","Platinum"].map(v=><option key={v}>{v}</option>)}</select>
     <input name="file" type="file" accept=".pdf" required/><button disabled={busy}>Upload for verification</button>
   </form>}
   {admin&&a.id&&<p>Email delivery · {a.delivery||"Not sent"}</p>}
   {admin&&a.id&&![ "sending","sent"].includes(a.delivery)&&<form key={a.id} onSubmit={e=>submit(e,true)} className="cr-line">
     <label><input type="checkbox" required/> I verified this PDF, reference and level against the authority record.</label>
     <input name="number" placeholder="Repeat certificate reference" required/>
     <button disabled={busy}>{a.verified?"Retry email":"Publish and email owner"}</button>
   </form>}
 </section>;
}
