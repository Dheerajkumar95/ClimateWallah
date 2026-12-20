import React, { useEffect, useRef, useState } from "react";
import { Check, History, Pencil, Plus, X } from "lucide-react";
import { toast } from "sonner";
import { api } from "@/lib/api";
import { apiError } from "../PortalAuthContext";
import Worksheet from "./Worksheet";

const field = "block mt-1 w-full rounded-xl border bg-white px-3 py-2";
const action = "inline-flex items-center gap-1.5 rounded-full border px-3 py-1.5 text-xs font-medium text-natural-green transition hover:bg-emerald-50 disabled:opacity-50";

export default function ReviewerClaim({ project, item, editable, busy, onSaved }) {
  const [open, setOpen] = useState(false);
  const original = project.responses?.[item.id] || {};
  const add = !item.mandatory && !original.claimed_points;
  const events = (project.score_history || []).filter(h => h.criterion === item.id).reverse();
  return <div className="mt-2 flex flex-wrap items-center gap-2">
    {editable && project.assisted && <button className={action} disabled={busy} onClick={() => setOpen(true)}>
      {add ? <Plus size={14}/> : <Pencil size={14}/>}
      {item.mandatory ? "Edit response" : add ? "Add claim" : "Edit claim"}
    </button>}
    {events.length > 0 && <details className="max-w-full">
      <summary className="cursor-pointer list-none p-2" aria-label="View change history" title="View changes"><History size={16}/></summary>
      {events.map((h,i) => <div className="my-2 break-words rounded-xl bg-slate-50 p-3 text-xs" key={i}>
        <strong>{h.actor} · {h.kind}</strong> · {new Date(h.at).toLocaleString()}
        <p>{h.reason} {h.file}</p>
        <p>Before · {JSON.stringify(h.before ?? null)}</p><p>After · {JSON.stringify(h.after ?? null)}</p>
      </div>)}
    </details>}
    {events.some(h => h.kind === "Reviewer update") && <span className="text-xs text-natural-green">Updated by reviewer</span>}
    {open && <Editor {...{project,item,original,onSaved}} close={() => setOpen(false)}/>}
  </div>;
}

function Editor({ project, item, original, onSaved, close }) {
  const dialog = useRef(null);
  const [value, setValue] = useState(original);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const patch = changes => setValue(v => ({...v,...changes}));
  useEffect(() => { dialog.current.showModal(); }, []);
  async function submit(e) {
    e.preventDefault();
    if (saving) return;
    const data = new FormData(e.currentTarget);
    if (!data.get("file")?.size) data.delete("file");
    data.set("version", project.updated_at || "");
    data.set("key", item.id);
    data.set("response", JSON.stringify(value));
    setSaving(true);
    setError("");
    try {
      const result = await api.post("/collaboration/"+project.id+"/reviewer-claim", data);
      if (result.data.posted) toast.success("Claim updated and shared with the project.");
      else toast.warning("Saved. Check project chat and notify the client if needed.");
      close();
      onSaved(item.id);
    } catch (err) {
      setError(apiError(err.response?.data?.detail) || "Unable to save the update.");
      setSaving(false);
    }
  }
  return <dialog ref={dialog} aria-label="Update client submission" onCancel={e => saving ? e.preventDefault() : close()}
    className="m-auto max-h-[90dvh] w-[min(94vw,560px)] overflow-y-auto rounded-3xl bg-white p-5 text-charcoal shadow-xl backdrop:bg-black/30 sm:p-7">
    <form onSubmit={submit}>
      <fieldset disabled={saving} className="grid min-w-0 gap-4 text-sm">
        <div className="flex items-start justify-between gap-2">
          <div><p className="text-xs text-natural-green">{item.code} · On behalf of client</p>
            <h2 className="mt-1 text-lg font-semibold">{item.name}</h2></div>
          <button type="button" aria-label="Close" onClick={close} className="rounded-full bg-slate-100 p-2"><X size={16}/></button>
        </div>
        <Worksheet item={item} tenant={project.occupancy_type==="tenant"} response={value} patch={patch} disabled={saving} expanded/>
        {item.mandatory ? <label><input type="checkbox" checked={!!value.met} onChange={e=>patch({met:e.target.checked})}/> Requirement met</label> :
          <label>Claimed points · previously {original.claimed_points || 0} / {item.max_points}
            <input required className={field} type="number" min="0" max={item.max_points} step={item.id.startsWith("gnb4-")?1:"any"}
              value={value.claimed_points ?? 0} onChange={e=>patch({claimed_points:e.target.value===""?"":Number(e.target.value)})}/>
          </label>}
        <label>Client notes<textarea className={field} value={value.notes || ""} onChange={e=>patch({notes:e.target.value})}/></label>
        <label>Supporting evidence · {project.evidence_stage}
          <select name="document" className={field}><option value="">Additional evidence</option>
            {(item.documents?.[project.evidence_stage] || []).map(d=><option key={d}>{d}</option>)}
          </select>
        </label>
        <input type="file" name="file" aria-label="Attach supporting evidence" className="max-w-full"/>
        <label>Reason shared with client<textarea required maxLength={1000} name="reason" className={field}/></label>
        <label className="flex items-start gap-2"><input required name="confirmed" type="checkbox" className="mt-1 accent-natural-green"/> I confirmed these details with the client.</label>
        <p className="text-xs text-slate-600">This replaces the response and clears its prior recommendation. Review the updated claim separately.</p>
        {error && <p role="alert" className="text-red-700">{error}</p>}
        <button className="flex items-center justify-center gap-2 rounded-full bg-natural-green py-3 font-medium text-white transition hover:brightness-110 disabled:opacity-60">
          <Check size={16}/>{saving ? "Saving…" : "Submit update"}
        </button>
      </fieldset>
    </form>
  </dialog>;
}
