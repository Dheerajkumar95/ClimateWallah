import React, {useState} from "react";
import {api} from "@/lib/api";
import {Panel} from "@/theme/Controls";
import {toast} from "sonner";

const button = "rounded-full border bg-white px-4 py-2 text-sm font-medium text-emerald-900 hover:bg-emerald-50 disabled:opacity-50";

export default function DraftWork({project:p, energy=false, role, reload}) {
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
  const waiting = p.draft_stage === "Awaiting information";
  const prompts = {
    authorize: ["Authorize draft assignment", "An administrator can assign a " + professional + " to view and edit this draft and upload evidence. Submission needs separate permission. Draft editing ends at submission."],
    allow_submit: ["Allow submission", "The assigned " + professional + " can submit the completed draft on your behalf. Existing submission requirements still apply."],
    submit: ["Submit for review", "This ends shared draft preparation and starts formal review."],
    awaiting_information: ["Request information", "Tell the client which details or files you need."]
  };
  async function save(action) {
    if (busy) return;
    setBusy(true); setError("");
    let saved = false;
    try {
      if (action === "submit") await api.post(energy ? base+"/submit" : "/reviewer/projects/"+p.id+"/submit-draft");
      else if (action === "complete") await api.post(base+"/complete-section/"+encodeURIComponent(current.id));
      else await api.put(base+"/draft-work", {action, note:action==="awaiting_information" ? note.trim() : ""});
      saved = true; setDialog(""); setNote("");
      await reload();
      toast.success(action === "submit" ? "Submitted for review" : "Draft updated");
    } catch (e) {
      const detail = e.response?.data?.detail;
      setError(saved ? "Saved. Refresh to see the latest draft." : typeof detail === "string" ? detail : "Unable to save. Refresh and retry.");
    } finally {setBusy(false);}
  }
  const act = (action, label, disabled=false) => <button type="button" className={button} disabled={busy || disabled}
    onClick={() => {setError(""); if (prompts[action]) setDialog(action); else save(action);}}>{label}</button>;
  const warning = error && <p role="alert" className="text-sm text-red-700">{error}</p>;
  return <section className="my-4 space-y-3 rounded-2xl border bg-white p-4 text-sm shadow-sm" aria-label="Draft preparation">
    <strong>Draft preparation · {p.draft_stage || "Not assigned"}</strong>
    {waiting && <p className="break-words rounded-xl bg-amber-50 p-3">{p.draft_note}</p>}
    {role===professional && p.assignment?.instructions && <p className="break-words">Instructions · {p.assignment.instructions}</p>}
    {assigned && <p>{p.assignee?.name || p.draft_professional || "Assigned "+professional} · {edit ? "Editing enabled" : "View only"} · {edit && p.draft_submit ? "Submission allowed" : "Client controls submission"}</p>}
    <div className="flex flex-wrap items-center gap-2">
      {owner && !assigned && (p.draft_authorized ? act("cancel","Cancel authorization") : act("authorize","Authorize draft assignment"))}
      {owner && assigned && (p.draft_submit ? act("deny_submit","Disable submission") : act("allow_submit","Allow submission",!edit))}
      {role===professional && <>
        {waiting ? act("in_progress","Resume preparation") : act("awaiting_information","Request information")}
        {edit && current && !p.completed_categories?.includes(current.id) && act("complete","Complete section · "+current.name)}
        {edit && p.draft_submit && act("submit","Submit for review")}
      </>}
    </div>
    {!dialog && warning}
    {dialog && <Panel compact title={prompts[dialog][0]} close={() => {if (!busy) {setDialog(""); setError("");}}}>
      <div className="space-y-4 p-4">
        <p>{prompts[dialog][1]}</p>
        {dialog==="awaiting_information" && <textarea className="w-full rounded-xl border p-3" aria-label="Information needed" maxLength={500} value={note} onChange={e=>setNote(e.target.value)}/>}
        {warning}
        <button type="button" className="cw-primary" disabled={busy || (dialog==="awaiting_information" && !note.trim())} onClick={()=>save(dialog)}>Confirm</button>
      </div>
    </Panel>}
  </section>;
}
