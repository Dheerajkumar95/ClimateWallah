import type {CertificationRecord} from "@/types/portal";
import React,{useEffect,useState} from "react";
import { TableScroll } from "@/theme/TableScroll";
import {API,api} from "@/lib/api";
import {Download} from "lucide-react";

export default function Passport({base}: {base: string}){
  const [record,set]=useState<CertificationRecord | false | null>(null);
  const path=base+"/v1/passport";
  useEffect(()=>{
    const c=new AbortController();
    api.get(path,{signal:c.signal}).then(r=>set(r.data)).catch(()=>{if(!c.signal.aborted)set(false);});
    return ()=>c.abort();
  },[path]);
  if(record===false)return <p role="alert">Unable to open the building passport.</p>;
  if(!record)return <p role="status">Opening passport…</p>;
  const {authority,internal,submissions}=record;
  return <section className="grid gap-4 py-3">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <div><h3 className="text-lg font-semibold">{record.name}</h3>
        <p>{[record.city,record.system,record.rating_version,record.occupancy].filter(Boolean).join(" · ")}</p>
      </div>
      <a href={API+path+"?download=true"}><Download size={15} className="inline"/> Export JSON</a>
    </div>
    <div className="grid gap-3 sm:grid-cols-2">
      <div className="rounded-xl bg-emerald-50 p-4"><strong>Internal assessment</strong>
        <p>{internal!.band?internal!.band+" · "+internal!.points+" / "+record.maximum:record.claimed+" / "+record.maximum+" claimed"}</p></div>
      <div className="rounded-xl bg-slate-50 p-4"><strong>Authority document</strong>
        <p>{authority?authority.level+" · "+authority.number:"No verified document on file"}</p></div>
    </div>
    <TableScroll label="Section scores"><table className="w-full text-left text-sm"><thead><tr><th>Section</th><th>Claimed</th><th>Final</th></tr></thead>
      <tbody>{record.categories.map((c,i)=><tr key={i} className="border-t"><td className="py-2 pr-2">{c.name}</td><td>{c.claimed??"—"} / {c.maximum}</td><td>{c.final??"—"}</td></tr>)}</tbody>
    </table></TableScroll>
    <h4 className="font-semibold">Submission history</h4>
    {!submissions.length&&<p>Revisions will appear here after submission.</p>}
    {[...submissions].reverse().map(v=><details key={v.revision} className="border-t pt-2">
      <summary>Version {v.revision} · {v.claimed} pts · {new Date(v.at).toLocaleDateString()}</summary>
      <p className="py-2">{v.changed.length?"Responses or evidence changed · "+v.changed.join(", "):"No checklist changes"}</p>
    </details>)}
  </section>;
}
