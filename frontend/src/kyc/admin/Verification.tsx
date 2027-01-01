import React, {useCallback, useEffect, useState} from "react";
import {Link, useParams} from "react-router-dom";
import {AlertTriangle, CheckCircle2, Eye, RotateCcw} from "lucide-react";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Btn, Details, Loader, PageHead} from "@/components/panel/ui";
import {askText} from "@/theme/ask";
import {Popup} from "@/theme/Popup";
import PagePicture from "../PagePicture";
import {Box, History, Status} from "../parts";
import {day, DETAIL_KEYS, DETAIL_LABELS, GENDERS, identityNumber, moment, ROLE_NAMES, type FullBank, type KycDocument, type KycReport} from "../kyc";
import "../kyc.css";

type Facts = [string, React.ReactNode][];
type Decision = "approved" | "changes_requested" | "rejected";
const DECISIONS: Record<Decision, {title: string; words: string; action: string}> = {
  approved: {title: "Approve this person?", words: "The account is approved and the bank details count as verified.", action: "Approve"},
  changes_requested: {title: "Ask for changes?", words: "The person gets your message together with the notes on the marked documents. Accepted documents stay as they are.", action: "Ask for changes"},
  rejected: {title: "Reject this person?", words: "The person gets your reason and cannot send the form again unless you ask for changes later.", action: "Reject"},
};

/** One document: its picture, and next to it every value it has to prove. */
function Check({person, paper, facts, closed, mark}: {person: string; paper: KycDocument; facts: Facts; closed: boolean; mark: (paper: KycDocument, mark: string, note?: string) => Promise<void>}) {
  return <section className={`cw-card kyc-compare${paper.mark === "redo" ? " kyc-redo" : ""}`} aria-label={paper.label}>
    <PagePicture base={`/admin/portal/professional-kyc/${person}/documents/${paper.id}`} title={paper.label}/>
    <div><h3>{paper.label} {paper.mark === "ok" && <span className="kyc-status kyc-good"><CheckCircle2 size={14}/> Correct</span>}</h3>
      <Details items={facts}/>
      {paper.mark === "redo" && <p className="kyc-warning">New copy needed: {paper.note}</p>}
      {!closed && <div className="kyc-actions">
        <Btn variant={paper.mark === "ok" ? "primary" : "outline"} aria-pressed={paper.mark === "ok"} aria-label={`Correct: ${paper.label}`} onClick={() => mark(paper, paper.mark === "ok" ? "" : "ok")}><CheckCircle2/> Correct</Btn>
        <Btn variant="outline" aria-label={`Ask again for ${paper.label}`} onClick={async () => {
          const note = await askText({title: `Ask again for: ${paper.label}`, message: "The person sees your words next to this document.", field: "What is wrong with it?", action: "Mark for a new copy"});
          if (note) await mark(paper, "redo", note);
        }}><RotateCcw/> New copy</Btn>
      </div>}
    </div>
  </section>;
}

export default function Verification() {
  const {id} = useParams();
  const [report, setReport] = useState<KycReport | null>(null);
  const [bank, setBank] = useState<FullBank | null>(null);
  const [choice, choose] = useState<Decision | null>(null);
  const [comment, setComment] = useState("");
  const [erase, setErase] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const path = `/admin/portal/professional-kyc/${id}`;
  const load = useCallback(() => api.get(path).then(r => {setReport(r.data); setError("");}).catch(e => setError(apiError(e))), [path]);
  useEffect(() => { load(); }, [load]);
  if (error) return <div className="cw-card" role="alert"><p>{error}</p><Link to="/admin/certification/verifications">Back to the list</Link></div>;
  if (!report) return <Loader/>;

  const {details: d, documents} = report;
  const waiting = report.status === "under_review", closed = report.status === "draft" || report.status === "changes_requested";
  const again = documents.filter(p => p.mark === "redo");
  const open = documents.filter(p => p.mark !== "ok" && p.mark !== "redo").length;
  const address = [d.address_line1, d.address_line2, d.city, d.state, d.postal_code, d.country].filter(Boolean).join(", ");
  const pan = bank ? bank.pan : report.bank.pan_last4 && `•••••• ${report.bank.pan_last4}`;
  const account: Facts = [["Account holder", bank ? bank.account_holder_name : report.bank.account_holder_name], ["Account number", bank ? bank.account_number : report.bank.bank_last4 && `•••• ${report.bank.bank_last4}`],
    ["IFSC", report.bank.ifsc], ["UPI ID", bank ? bank.upi_id : report.bank.upi_masked], ["PAN", pan]];
  const person: Facts = [["Name on the ID", d.legal_name], ["Date of birth", day(d.date_of_birth)]];
  const facts = (paper: KycDocument): Facts => {
    if (paper.document_type === "identity") return [["Document", paper.identity_label], ["Number", identityNumber(paper)], ...person, ["Gender", GENDERS[d.gender || ""]], ["Address", address]];
    if (paper.document_type === "pan") return [["PAN", pan], ...person];
    if (paper.document_type === "bank_proof") return account;
    if (paper.document_type === "photo") return [...person, ["Gender", GENDERS[d.gender || ""]]];
    const own: Facts = paper.number ? [["Certificate number", paper.number], ["Valid until", paper.expires_on ? day(paper.expires_on) : "No expiry date given"]] : [];
    return [["Name on the ID", d.legal_name], ...own, ...(paper.document_type === "class_10" ? [["Date of birth", day(d.date_of_birth)]] as Facts : [])];
  };
  const mark = async (paper: KycDocument, value: string, note = "") => {
    try { setReport((await api.put(`${path}/documents/${paper.id}/mark`, {mark: value, note})).data); }
    catch (e) { toast.error(apiError(e)); }
  };
  async function reveal() {
    try { setBank((await api.post(`${path}/bank`)).data); } catch (e) { toast.error(apiError(e)); }
  }
  function start(next: Decision) { setComment(""); setErase([]); choose(next); }
  async function decide(event: React.FormEvent) {
    event.preventDefault();
    setBusy(true);
    try {
      setReport((await api.post(`${path}/decision`, {decision: choice, comment, submitted_at: report!.submitted_at, erase})).data);
      toast.success("Your decision is saved and the person was informed");
      choose(null);
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }

  return <div className="kyc-page" data-testid="verification">
    <PageHead eyebrow={`${ROLE_NAMES[report.role!]} · ${report.public_id || ""}`} title={report.name || "Verification"} subtitle={<>{report.email} · Sent {moment(report.submitted_at)}</>}>
      <Status value={report.status}/><Link className="cw-control cw-control-secondary" to="/admin/certification/verifications">Back to the list</Link></PageHead>
    {report.role_change && <p className="kyc-warning"><AlertTriangle size={16}/> This person asked for another role. <Link to="/admin/certification/verifications?tab=roles">Look at the request</Link> before you decide.</p>}
    {closed && <p className="kyc-warning">The person is correcting the form now. You can decide again after it was sent.</p>}

    {!!(report.similar.length + report.hints.length) && <Box title="Please check" note="The software found these points. They are hints, you decide.">
      <ul className="kyc-hints">{report.similar.map((row, i) => <li key={i}><AlertTriangle size={16}/><span><strong>{row.text}</strong>: {row.account.name} · {row.account.email} · {row.account.public_id}</span></li>)}
        {report.hints.map(text => <li key={text}><AlertTriangle size={16}/><span>{text}</span></li>)}</ul></Box>}

    <Box title="Details typed by the person"><Details items={DETAIL_KEYS.filter(key => d[key]).map(key => [DETAIL_LABELS[key] + (key === "phone" ? report.phone_verified ? " (verified by SMS)" : " (not verified)" : ""),
      key === "gender" ? GENDERS[d.gender!] : key === "date_of_birth" ? day(d[key]) : d[key]])}/></Box>
    <Box title="PAN and bank account" note="Each look at the full numbers is recorded."><Details items={account}/>
      {!bank && <div className="kyc-actions"><Btn variant="outline" onClick={reveal}><Eye/> Show full numbers</Btn></div>}</Box>
    {report.fields.some(f => f.kind === "text" && report.answers[f.id]) && <Box title="Other answers"><Details items={report.fields.filter(f => f.kind === "text").map(f => [f.label, report.answers[f.id]])}/></Box>}

    <h2 className="kyc-heading">Documents</h2>
    {documents.map(paper => <Check key={paper.id} person={report.id!} paper={paper} facts={facts(paper)} closed={closed || !waiting} mark={mark}/>)}
    {!documents.length && <p className="kyc-note">No documents.</p>}

    {(waiting || report.status === "rejected" || report.status === "approved") && <Box title="Decision" note={waiting ? open ? `${open} ${open === 1 ? "document is" : "documents are"} not marked yet.` : again.length ? `${again.length} marked for a new copy.` : "All documents are marked as correct." : undefined}>
      <div className="kyc-actions">
        {waiting && <Btn disabled={!!open || !!again.length} onClick={() => start("approved")}>Approve</Btn>}
        <Btn variant="outline" onClick={() => start("changes_requested")}>Ask for changes</Btn>
        {waiting && <Btn variant="danger" onClick={() => start("rejected")}>Reject</Btn>}
      </div></Box>}
    {!!report.role_history.length && <Box title="Role changes"><Details items={report.role_history.map(row => [moment(row.at), `${ROLE_NAMES[row.from]} (${row.old_id}) to ${ROLE_NAMES[row.to]} (${row.new_id})`])}/></Box>}
    <Box title="History"><History rows={report.history}/></Box>

    {choice && <Popup title={DECISIONS[choice].title} size="medium" busy={busy} close={() => choose(null)}>
      <form onSubmit={decide}><p>{DECISIONS[choice].words}</p>
        {choice === "changes_requested" && !!again.length && <ul className="kyc-list">{again.map(p => <li key={p.id}>{p.label}: {p.note}</li>)}</ul>}
        <label className="kyc-field kyc-wide"><span>Message to the person{choice === "approved" || (choice === "changes_requested" && again.length) ? " (optional)" : ""}</span>
          <textarea className="cw-input" rows={4} maxLength={2000} minLength={3} required={choice === "rejected" || (choice === "changes_requested" && !again.length)} value={comment} onChange={e => setComment(e.target.value)}/></label>
        {choice === "changes_requested" && <fieldset className="kyc-choices"><legend>Delete a file now, for example because it shows a full Aadhaar number</legend>
          {documents.map(p => <label key={p.id} className="kyc-check"><input type="checkbox" checked={erase.includes(p.id)} onChange={e => setErase(e.target.checked ? [...erase, p.id] : erase.filter(x => x !== p.id))}/><span>{p.label}</span></label>)}</fieldset>}
        <div className="kyc-actions"><Btn variant={choice === "rejected" ? "danger" : "primary"} disabled={busy} data-testid="decide">{DECISIONS[choice].action}</Btn><Btn type="button" variant="outline" disabled={busy} onClick={() => choose(null)}>Cancel</Btn></div>
      </form></Popup>}
  </div>;
}
