import React, {useEffect, useState} from "react";
import {Plus} from "lucide-react";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Btn, Loader} from "@/components/panel/ui";
import {Popup} from "@/theme/Popup";
import {TableScroll} from "@/theme/TableScroll";
import {Input} from "../parts";
import {ROLE_NAMES, type KycField, type Professional} from "../kyc";

const NEW: Omit<KycField, "id" | "system"> = {label: "", help: "", kind: "document", roles: ["reviewer", "auditor"], required: false, active: true, details: true};
const PATH = "/admin/portal/professional-kyc-fields";

/** The Super Admin decides which documents and certificates each role has to give. */
export default function FormFields() {
  const [fields, setFields] = useState<KycField[] | null>(null);
  const [edit, setEdit] = useState<Partial<KycField> & typeof NEW | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => { api.get(PATH).then(r => setFields(r.data)).catch(e => setError(apiError(e))); }, []);
  if (error) return <p role="alert" className="kyc-warning">{error}</p>;
  if (!fields) return <Loader/>;
  const fixed = edit?.id === "identity";
  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (!edit!.roles.length) { toast.error("Choose reviewer, auditor or both."); return; }
    setBusy(true);
    try {
      const {label, help, kind, roles, required, active, details} = edit!;
      const body = {label, help, kind, roles, required, active, details};
      setFields((edit!.id ? await api.put(`${PATH}/${edit!.id}`, body) : await api.post(PATH, body)).data);
      setEdit(null);
      toast.success("Saved");
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  return <section className="cw-card kyc-box" aria-label="Form fields">
    <h2>Documents and certifications</h2><p className="kyc-note">Add certifications such as LEED, WELL or IGBC and decide who needs them. A change counts for forms that are sent from now on.</p>
    <div className="kyc-actions"><Btn onClick={() => setEdit(NEW)}><Plus/> Add a field</Btn></div>
    <TableScroll label="Form fields"><table><thead><tr><th>Name</th><th>Type</th><th>Role</th><th>Mandatory</th><th>Shown</th><th>Action</th></tr></thead><tbody>{fields.map(field => <tr key={field.id}>
      <td><strong>{field.label}</strong>{field.help && <><br/><small>{field.help}</small></>}</td><td>{field.kind === "text" ? "Text" : field.details ? "File with number" : "File"}</td><td>{field.roles.map(r => ROLE_NAMES[r]).join(", ")}</td>
      <td>{field.required ? "Yes" : "No"}</td><td>{field.active ? "Yes" : "No"}</td><td><Btn variant="outline" aria-label={`Edit ${field.label}`} onClick={() => setEdit(field)}>Edit</Btn></td></tr>)}</tbody></table></TableScroll>
    {edit && <Popup title={edit.id ? "Edit field" : "Add a field"} size="medium" busy={busy} close={() => setEdit(null)}><form onSubmit={save} className="kyc-page">
      <Input wide label="Name" required minLength={2} maxLength={120} placeholder="LEED AP certificate" value={edit.label} onChange={e => setEdit({...edit, label: e.target.value})}/>
      <Input wide label="Help for the person (optional)" maxLength={300} value={edit.help || ""} onChange={e => setEdit({...edit, help: e.target.value})}/>
      {!edit.id && <Input label="Type"><select className="cw-input" value={edit.kind} onChange={e => setEdit({...edit, kind: e.target.value as KycField["kind"]})}><option value="document">File (PDF or photo)</option><option value="text">Text</option></select></Input>}
      <fieldset className="kyc-choices" disabled={fixed}><legend>Who needs it</legend>{(Object.keys(ROLE_NAMES) as Professional[]).map(role => <label key={role} className="kyc-check"><input type="checkbox" checked={edit.roles.includes(role)}
        onChange={e => setEdit({...edit, roles: e.target.checked ? [...edit.roles, role] : edit.roles.filter(r => r !== role)})}/><span>{ROLE_NAMES[role]}</span></label>)}</fieldset>
      <label className="kyc-check"><input type="checkbox" disabled={fixed} checked={edit.required} onChange={e => setEdit({...edit, required: e.target.checked})}/><span>Mandatory</span></label>
      <label className="kyc-check"><input type="checkbox" disabled={fixed} checked={edit.active} onChange={e => setEdit({...edit, active: e.target.checked})}/><span>Show in the form</span></label>
      {edit.kind === "document" && !edit.system && <label className="kyc-check"><input type="checkbox" checked={edit.details} onChange={e => setEdit({...edit, details: e.target.checked})}/><span>Ask for the certificate number and expiry date</span></label>}
      {fixed && <p className="kyc-note">Proof of identity is always mandatory for both roles.</p>}
      <div className="kyc-actions"><Btn disabled={busy}>Save</Btn></div>
    </form></Popup>}
  </section>;
}
