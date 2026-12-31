import type {DraftProject} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import {useServiceCheckout} from "@/workspace/ServiceCheckout";
import React, {useEffect, useState} from "react";
import {api} from "@/lib/api";
import {Panel} from "@/theme/Controls";
import {toast} from "sonner";

const button = "rounded-full border bg-white px-4 py-2 text-sm font-medium text-emerald-900 hover:bg-emerald-50 disabled:opacity-50";

function Changes({base, version, reload}: {base: string; version?: string; reload?: () => unknown}) {
  const [changed, setChanged] = useState(false);
  const [loading, setLoading] = useState(false);
  useEffect(() => {
    setChanged(false);
    let active = true, pending = false;
    const check = async () => {
      if (document.hidden || pending) return;
      pending = true;
      try {
        const {data} = await api.get(base + "/draft-work");
        if (active && (data.status !== "draft" || data.version !== version)) setChanged(true);
      } catch { /* Keep the current view when offline and retry on focus. */ }
      finally {pending = false;}
    };
    const timer = setInterval(check, 45000);
    window.addEventListener("focus", check);
    return () => {active=false; clearInterval(timer); window.removeEventListener("focus",check);};
  },[base,version]);
  if (!changed) return null;
  return <button type="button" className={button} disabled={loading} onClick={async()=>{
    setLoading(true);
    try {await reload!();} catch {toast.error("Unable to refresh the project.");}
    finally {setLoading(false);}
  }}>New project updates · Refresh</button>;
}

export default function DraftWork({project:p, energy=false, role, reload, requestOnly=false}: {project: DraftProject; energy?: boolean; role: string; reload?: () => unknown; requestOnly?: boolean}) {
  const checkout = useServiceCheckout(p.id);
  const [requested,setRequested] = useState(false);
  const [busy, setBusy] = useState(false);
  const [dialog, setDialog] = useState("");
  const [note, setNote] = useState("");
  const [error, setError] = useState("");
  if (p.status !== "draft" || p.shared_access || p.shared) return null;
  const owner = role === "client";
  const professional = energy ? "auditor" : "reviewer";
  const assigned = energy ? p.auditor_id : p.reviewer_id;
  const edit = energy ? p.auditor_edit : p.assisted;
  const base = (energy ? "/energy/audits/" : "/collaboration/") + p.id;
  const current = p.template?.categories?.[p.current_category_index || 0];
  const expert = p.expert_request;
  const waiting = p.draft_stage === "Awaiting information";
  const prompts: Record<string, string[]> = {
    request_expert: ["Request Expert Assistance", "An admin will assign a " + professional + " to work on this draft. You and your team can keep editing your sections. Expert editing stays on until submission. You can submit after assignment or separately allow the expert to submit."],
    reply: ["Reply to expert", "Describe what you updated. Attach supporting documents in the relevant section or project chat."],
    authorize: ["Authorize draft assignment", "An administrator can assign a " + professional + " to view and edit this draft and upload evidence. Submission needs separate permission. Draft editing ends at submission."],
    allow_submit: ["Allow submission", "The assigned " + professional + " can submit the completed draft on your behalf. Existing submission requirements still apply."],
    submit: ["Submit for review", "This ends shared draft preparation and starts formal review."],
    awaiting_information: ["Request information", "Tell the client which details or files you need."]
  };
  async function save(action: string) {
    if (busy) return;
    setBusy(true); setError("");
    let saved = false;
    try {
      if (action === "submit") await api.post(energy ? base+"/submit" : "/reviewer/projects/"+p.id+"/submit-draft");
      else if (action === "complete") await api.post(base+"/complete-section/"+encodeURIComponent(current!.id));
      else await checkout.execute(() => api.put(base+"/draft-work", {action, assignment_version:p.assignment_version || 0, confirmed:action==="request_expert", note:["request_expert","reply","awaiting_information"].includes(action) ? note.trim() : ""}));
      saved = true; setDialog(""); setNote("");
      // Re-fetching the audit here would remount the wizard and discard unsaved inputs.
      if (requestOnly) {
        setRequested(true);
        return;
      }
      await reload!();
      toast.success(action === "submit" ? "Submitted for review" : "Draft updated");
    } catch (e) {
      if ((e as Error).message === "Payment cancelled.") return;
      const detail = (e as ApiFailure).response?.data?.detail || (e as Error).message;
      setError(saved ? "Saved. Refresh to see the latest draft." : typeof detail === "string" ? detail : "Unable to save. Refresh and retry.");
    } finally {setBusy(false);}
  }
  const act = (action: string, label: React.ReactNode, disabled=false) => <button type="button" className={button} disabled={busy || disabled}
    onClick={() => {setError(""); setNote(""); if (prompts[action]) setDialog(action); else save(action);}}>{label}</button>;
  const warning = error && <p role="alert" className="text-sm text-red-700">{error}</p>;
  if (requestOnly && requested) return <p role="status" className="cw-notice">Expert requested. Keep editing or return to the audit to track assignment.</p>;
  return <section className="my-4 space-y-3 rounded-2xl border bg-white p-4 text-sm shadow-sm" aria-label="Draft preparation">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <strong>{expert ? "Expert assistance" : "Draft preparation"}</strong>
      <span className="rounded-full bg-emerald-50 px-3 py-1 text-xs font-medium text-emerald-900">{p.draft_stage || "Not assigned"}</span>
    </div>
    {expert && <>
      <p className="text-slate-600">{assigned ? "You and the project team share this draft. Team permissions still apply." : "Request received. You and your team can continue working while an admin assigns a "+professional+"."}</p>
      {expert.note && <p className="break-words">Client brief · {expert.note}</p>}
      <Changes base={base} version={p.updated_at} reload={reload}/>
      {p.draft_reply && <div className="space-y-1 break-words rounded-xl bg-slate-50 p-3"><p>Expert · {p.draft_note}</p><p>Client · {p.draft_reply}</p></div>}
    </>}
    {waiting && <p className="break-words rounded-xl bg-amber-50 p-3">{p.draft_note}</p>}
    {role===professional && p.assignment?.instructions && <p className="break-words">Instructions · {p.assignment.instructions}</p>}
    {assigned && <p>{p.assignee?.name || p.draft_professional || "Assigned "+professional} · {edit ? "Editing enabled" : "View only"} · {edit && p.draft_submit ? "Submission allowed" : "Client controls submission"}</p>}
    <div className="flex flex-wrap items-center gap-2">
      {owner && !assigned && !expert && <button type="button" className="cw-primary" disabled={busy} onClick={()=>{setError("");setNote("");setDialog("request_expert");}}>Request Expert Assistance</button>}
      {owner && expert && waiting && act("reply","Reply to expert")}
      {!requestOnly && owner && !assigned && !expert && (p.draft_authorized ? act("cancel","Cancel authorization") : act("authorize","Authorize draft assignment"))}
      {owner && assigned && (p.draft_submit ? act("deny_submit","Disable submission") : act("allow_submit","Allow submission",!edit))}
      {role===professional && <>
        {waiting ? act("in_progress","Resume preparation") : act("awaiting_information","Request information")}
        {edit && current && !p.completed_categories?.includes(current.id) && act("complete","Complete section · "+current.name)}
        {edit && p.draft_submit && act("submit","Submit for review")}
      </>}
    </div>
    {!dialog && warning}
    {checkout.panel}
    {dialog && !checkout.panel && !checkout.processing && <Panel compact title={prompts[dialog][0]} close={() => {if (!busy) {setDialog(""); setError("");}}}>
      <div className="space-y-4 p-4">
        <p>{prompts[dialog][1]}</p>
        {["request_expert","reply","awaiting_information"].includes(dialog) && <textarea className="w-full rounded-xl border p-3" aria-label={dialog==="reply"?"Reply":dialog==="request_expert"?"Project brief":"Information needed"} placeholder={dialog==="request_expert"?"What would you like help with? (optional)":"Enter your message"} maxLength={500} value={note} onChange={e=>setNote(e.target.value)}/>}
        {warning}
        <button type="button" className="cw-primary" disabled={busy || (["reply","awaiting_information"].includes(dialog) && !note.trim())} onClick={()=>save(dialog)}>{dialog==="request_expert"?"Confirm request":dialog==="reply"?"Send reply":"Confirm"}</button>
      </div>
    </Panel>}
  </section>;
}
