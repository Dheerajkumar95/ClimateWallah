import React, {useCallback, useEffect, useState} from "react";
import {Link} from "react-router-dom";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Btn, Details, Loader} from "@/admin/components/ui";
import {Popup} from "@/theme/Popup";
import {TableScroll} from "@/theme/TableScroll";
import PagePicture from "../PagePicture";
import {RoleFacts} from "../RoleFields";
import {History, Status} from "../parts";
import {moment, named, ROLE_NAMES, type RoleReport, type RoleRow} from "../kyc";

const PATH = "/admin/portal/professional-role-changes";

function Request({id, close}: {id: string; close: () => void}) {
  const [row, setRow] = useState<RoleReport | null>(null);
  const [comment, setComment] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => { api.get(`${PATH}/${id}`).then(r => setRow(r.data)).catch(e => setError(apiError(e))); }, [id]);
  async function send(part: "check" | "decision", body: object) {
    setBusy(true);
    try {
      setRow((await api.post(`${PATH}/${id}/${part}`, {...body, comment, version: row!.version})).data);
      setComment("");
      toast.success("Saved");
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  const waiting = row && ["requested", "checked"].includes(row.status), word = comment.trim().length >= 3;
  return <Popup title="Role change" size="large" busy={busy} close={close} subtitle={row && <>{row.person.name} · {row.person.email} · {row.person.public_id}</>}>
    {error ? <p role="alert">{error}</p> : !row ? <Loader/> : <div className="kyc-page">
      <p><strong>{ROLE_NAMES[row.from]} to {ROLE_NAMES[row.to]}</strong> <Status value={row.status}/></p>
      {row.active_work > 0 && <p className="kyc-warning">{row.active_work} assigned {row.active_work === 1 ? "project is" : "projects are"} still open. Complete or reassign the work first.</p>}
      <Details items={[["Reason", row.reason], ["Sent", moment(row.submitted_at)], ["Account", named(row.person.account_status)], ["Verification", row.kyc_status ? named(row.kyc_status) : "No form yet"]]}/>
      <h3>Details for the new role</h3><RoleFacts role={row.to} value={row.details}/>
      {!!row.files.length && <><h3>Documents</h3><div className="kyc-documents">{row.files.map(file => <div key={file.id} className="kyc-document"><strong>{file.original_name}</strong><PagePicture base={`${PATH}/${id}/files/${file.id}`} title={file.original_name}/></div>)}</div></>}
      {row.kyc_status && <p><Link to={`/admin/certification/verifications/${row.person.id}`}>Open the verification of this person</Link></p>}
      {row.recommendation && <p className="kyc-warning"><strong>{row.recommendation.approve ? "Recommended" : "Not recommended"}:</strong> {row.recommendation.comment}</p>}
      {row.agreement && <p className="kyc-note">Agreed {moment(row.agreement.at)}: {row.agreement.text}</p>}
      {(waiting || (row.status === "approved" && row.can_decide)) && <section className="kyc-box" aria-label="Your answer">
        <label className="kyc-field kyc-wide"><span>{row.can_decide ? "Message to the person (needed unless you approve)" : "Your advice for the Super Admin"}</span><textarea className="cw-input" rows={3} maxLength={2000} value={comment} onChange={e => setComment(e.target.value)}/></label>
        <div className="kyc-actions">{row.can_decide ? <>
          {waiting && <Btn disabled={busy || row.active_work > 0} onClick={() => send("decision", {decision: "approved"})}>Approve the change</Btn>}
          {waiting && <Btn variant="outline" disabled={busy || !word} onClick={() => send("decision", {decision: "changes_requested"})}>Ask for changes</Btn>}
          <Btn variant="danger" disabled={busy || !word} onClick={() => send("decision", {decision: "rejected"})}>Reject</Btn>
        </> : waiting && <>
          <Btn disabled={busy || !word} onClick={() => send("check", {recommend: true})}>Recommend</Btn>
          <Btn variant="outline" disabled={busy || !word} onClick={() => send("check", {recommend: false})}>Do not recommend</Btn>
        </>}</div>
        <p className="kyc-note">{row.can_decide ? "The role changes only after the person has read the declaration and agreed." : "A Super Admin takes the decision."}</p>
      </section>}
      <h3>History</h3><History rows={row.history}/>
    </div>}
  </Popup>;
}

export default function RoleChanges() {
  const [rows, setRows] = useState<RoleRow[] | null>(null);
  const [open, setOpen] = useState("");
  const [error, setError] = useState("");
  const load = useCallback(() => api.get(PATH).then(r => setRows(r.data)).catch(e => setError(apiError(e))), []);
  useEffect(() => { load(); }, [load]);
  if (error) return <p role="alert" className="kyc-warning">{error}</p>;
  if (!rows) return <Loader/>;
  return <section className="cw-card kyc-box" aria-label="Role changes"><h2>Role changes</h2>
    <p className="kyc-note">An administrator checks the request, a Super Admin decides, and the person agrees.</p>
    {!rows.length ? <p className="kyc-note">No requests yet.</p> : <TableScroll label="Role changes"><table><thead><tr><th>Name</th><th>Change</th><th>Sent</th><th>Status</th><th>Action</th></tr></thead><tbody>{rows.map(row => <tr key={row.id}>
      <td><strong>{row.person.name}</strong><br/>{row.person.email}</td><td>{ROLE_NAMES[row.from]} to {ROLE_NAMES[row.to]}</td><td>{moment(row.submitted_at)}</td><td><Status value={row.status}/></td>
      <td><Btn variant="outline" aria-label={`Open the request of ${row.person.name}`} onClick={() => setOpen(row.id)}>Open</Btn></td></tr>)}</tbody></table></TableScroll>}
    {open && <Request id={open} close={() => {setOpen(""); load();}}/>}
  </section>;
}
