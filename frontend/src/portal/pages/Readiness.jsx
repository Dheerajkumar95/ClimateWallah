import React,{useEffect,useState} from "react";
import {api,apiError} from "@/lib/api";
import {toast} from "sonner";

function band(n){
  return n>=80?"Platinum":n>=70?"Gold":n>=60?"Silver":n>=50?"Certified":"Below 50";
}
export default function Readiness({base,data,refresh}){
  const [report,set]=useState(null),[library,list]=useState([]),[selected,pick]=useState([]);
  const [answer,show]=useState(""),[busy,lock]=useState(false),[error,fail]=useState("");
  const owner=data.role==="owner"&&data.editable;
  useEffect(()=>{
    let live=true;
    api.get(base+"/readiness").then(r=>{if(live)set(r.data);}).catch(()=>fail("Could not load the checklist. Reopen this tab to retry."));
    if(owner)api.get(base+"/library").then(r=>{if(live)list(r.data);}).catch(()=>toast.error("Evidence library unavailable"));
    return ()=>{live=false;};
  },[base,owner,data]);
  if(!report)return <p>{error||"Checking project…"}</p>;
  const {points,gaps,missing,options,files,stage}=report;
  const gain=options.filter(o=>selected.includes(o.id)).reduce((n,o)=>n+o.gain,0);
  async function act(work){
    lock(true);
    try{await work();}catch(e){toast.error(apiError(e.response?.data?.detail));}finally{lock(false);}
  }
  return <section className="grid gap-4 py-3">
    <div className="grid gap-2 sm:grid-cols-3">
      {[[points+" / 100","Claimed points"],[gaps.length,"Open prerequisites"],[stage?missing.length:"—",stage?stage+" gaps":"No stage configured"]].map(([v,k])=>
        <div key={k} className="rounded-xl bg-emerald-50 p-4"><strong className="block text-xl">{v}</strong>{k}</div>)}
    </div>
    {gaps.length>0&&<p>Confirm compliance for {gaps.join(", ")}.</p>}
    {missing.length>0&&<details><summary>Missing evidence · {missing.length}</summary>{missing.map((m,i)=><p key={i}>{m}</p>)}</details>}
    <details><summary>Compare improvements · {points} → {points+gain} pts</summary>
      <p className="my-3">Potential band if all prerequisites are met and selected credits earn full points. This estimate does not change your claim.</p>
      <b>{band(points)} → {band(points+gain)} (+{gain})</b>
      {options.map(o=><label className="cr-line" key={o.id}><input type="checkbox" checked={selected.includes(o.id)}
        onChange={e=>pick(e.target.checked?[...selected,o.id]:selected.filter(id=>id!==o.id))}/>{o.label} · +{o.gain}</label>)}
    </details>
    <details><summary>Evidence checks · {files.length} files</summary>
      <p className="my-2">Basic file format and duplicate checks only. A reviewer must confirm the contents.</p>
      {files.map((f,i)=><p key={i} className="border-t py-2">{f.code} · {f.file} · {f.status} · {f.flags.join(" · ")||"No file warnings"}</p>)}
    </details>
    {owner&&<details><summary>Reuse evidence from another project</summary>
      <p className="my-2">Only matching requirements and stages are shown. Copies require fresh review.</p>
      {!library.length&&"No matching files."}
      {library.map(f=><div key={f.file} className="cr-line">{f.label}
        <button disabled={busy} onClick={()=>act(async()=>{await api.post(base+"/reuse/"+f.source+"/"+f.file);await refresh();toast.success("Copy attached for review");})}>Attach copy</button></div>)}
    </details>}
    {["owner","reviewer","admin"].includes(data.role)&&<details><summary>Sustainability Copilot</summary>
      <form className="grid gap-3 py-3" onSubmit={e=>{e.preventDefault();const question=new FormData(e.currentTarget).get("question");
        show("");act(async()=>show((await api.post(base+"/copilot",{question,consent:true},{timeout:55000})).data.answer));}}>
        <textarea required minLength={4} maxLength={500} placeholder="What should I address before review?" name="question"/>
        <label><input type="checkbox" required/> Send my question, score and gap counts to Gemini. Leave out confidential information.</label>
        <button disabled={busy}>Ask Copilot</button>
        {answer&&<p className="whitespace-pre-wrap" role="status">AI suggestion · {answer}</p>}
      </form></details>}
  </section>;
}
