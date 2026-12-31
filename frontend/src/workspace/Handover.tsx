import type {AssignmentEntry, Transfer} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import React, {useEffect, useState} from "react";
import {ArrowRight} from "lucide-react";
import {Checkbox} from "@/theme/Controls";
import {api} from "@/lib/api";
import {toast} from "sonner";

export function Handover({from, to, value, change, expert}: {from?: string; to?: string; value: Transfer; change: (value: Transfer) => void; expert?: boolean}) {
  return <fieldset className="space-y-3 rounded-2xl border bg-slate-50 p-4 text-sm">
    <legend className="px-1 font-semibold">Transfer project access</legend>
    <div className="flex flex-wrap items-center gap-2 break-words">
      <span>{from}</span><ArrowRight size={16} aria-hidden="true"/>
      <strong className="text-emerald-900">{to || "Choose a replacement"}</strong>
    </div>
    <label className="block">Reason for reassignment · Admin only
      <textarea required maxLength={500} rows={2} value={value.reason || ""}
        onChange={e=>change({reason:e.target.value,confirmed:false})}
        className="mt-1 block w-full rounded-xl border bg-white p-3" placeholder="Explain why this assignment is changing"/>
    </label>
    <p>Work, files, team access and payment stay with this project. {expert ? "Expert preparation continues." : "Individual editing grants will reset."} Submission permission does not transfer.</p>
    <label className="flex items-start gap-2">
      <Checkbox checked={!!value.confirmed} disabled={!to || !value.reason?.trim()}
        onChange={e=>change({...value,confirmed:e.target.checked})}/>
      <span>End the current professional’s access and assign this project to {to || "the replacement"}.</span>
    </label>
  </fieldset>;
}

export function AssignmentHistory({entries=[]}: {entries?: AssignmentEntry[]}) {
  const [limit,setLimit] = useState(10);
  if (!entries?.length) return null;
  return <details className="my-3 text-sm" data-testid="assign-history">
    <summary className="cursor-pointer font-medium">Assignment history · {entries.length}</summary>
    <ol className="mt-2 space-y-2">
      {entries.slice(-limit).reverse().map(e=><li key={e.id} className="space-y-1 break-words rounded-xl border p-3">
        <strong>{e.previous_name ? e.previous_name+" → "+e.new_name : (e.action+" · "+(e.reviewer_name || e.reviewer_id || e.new_name))}</strong>
        <small className="block text-slate-600">{new Date(e.at).toLocaleString("en-IN")} · {e.by}</small>
        {e.reason && <p>{e.reason}</p>}
        {e.after?.instructions && <p>Handover · {e.after.instructions}</p>}
      </li>)}
    </ol>
    {limit<entries.length && <button type="button" className="mx-auto mt-3 block rounded-full border px-4 py-2" onClick={()=>setLimit(n=>n+10)}>Show 10 more</button>}
  </details>;
}

// The API checks each request. Also clear an idle professional's already open view.
export function useAssignmentGuard(path: string | false | null | undefined, home: string) {
  useEffect(()=>{
    if (!path) return;
    let active=true, pending=false;
    async function verify() {
      if (document.hidden || pending) return;
      pending=true;
      try {await api.get(path as string);}
      catch (e) {
        if (active && [403,404].includes((e as ApiFailure).response?.status!)) {
          active=false;
          toast.info("This assignment is no longer available.");
          window.location.replace(home);
        }
      } finally {pending=false;}
    }
    const timer=setInterval(verify,30000);
    window.addEventListener("focus",verify);
    return ()=>{active=false;clearInterval(timer);window.removeEventListener("focus",verify);};
  },[path,home]);
}
