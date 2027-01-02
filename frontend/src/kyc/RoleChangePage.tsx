import React, {useCallback, useEffect, useRef, useState} from "react";
import {Paperclip, Trash2} from "lucide-react";
import {toast} from "sonner";
import {API, api, apiError} from "@/lib/api";
import {Btn, Loader, PageHead} from "@/components/panel/ui";
import {ask} from "@/theme/ask";
import {Popup} from "@/theme/Popup";
import {complete, RoleFacts, RoleFields} from "./RoleFields";
import {Box, History, Status} from "./parts";
import {day, ROLE_NAMES, type RoleDetails, type RoleState} from "./kyc";
import "./kyc.css";

const STEPS = ["You send the request", "An administrator checks it", "The Super Admin decides", "You read the declaration and agree"];
const PLACE: Record<string, number> = {draft: 0, changes_requested: 0, requested: 1, checked: 2, approved: 3, completed: 4};

export default function RoleChangePage() {
  const [state, setState] = useState<RoleState | null>(null);
  const [reason, setReason] = useState("");
  const [details, setDetails] = useState<RoleDetails>({});
  const [agree, setAgree] = useState(false);
  const [done, setDone] = useState<{message: string; public_id: string} | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const input = useRef<HTMLInputElement>(null);

  const load = useCallback(async () => {
    try {
      const data: RoleState = (await api.get("/professional/role-change")).data;
      setState(data);
      setReason(data.request?.reason || "");
      setDetails(data.request?.details || data.known);
      setError("");
    } catch (e) { setError(apiError(e)); }
  }, []);
  useEffect(() => { load(); }, [load]);

  async function run(work: () => Promise<void>) {
    setBusy(true);
    try { await work(); } catch (e) { toast.error(apiError(e)); } finally { setBusy(false); }
  }
  if (error) return <div className="cw-card" role="alert"><p>{error}</p><Btn variant="outline" onClick={load}>Try again</Btn></div>;
  if (!state) return <Loader/>;
  const request = state.request, open = !request || ["draft", "changes_requested"].includes(request.status);
  const ready = reason.trim().length >= 10 && complete(state.target, details);
  const from = ROLE_NAMES[state.role], to = ROLE_NAMES[state.target], place = request ? PLACE[request.status] ?? 0 : 0;
  const store = async () => setState((await api.put("/professional/role-change", {reason, details})).data);

  const attach = (file?: File) => run(async () => {
    if (input.current) input.current.value = "";
    if (!file) return;
    await store();
    const body = new FormData();
    body.append("file", file);
    setState((await api.post("/professional/role-change/files", body)).data);
  });
  const send = (event: React.FormEvent) => {
    event.preventDefault();
    run(async () => {
      await store();
      if (!await ask({title: `Ask to become ${state.target === "auditor" ? "an Auditor" : "a Reviewer"}?`, message: "The ClimateWallah team checks your request. Your account stays as it is until you agree at the end.", action: "Send request"})) return;
      setState((await api.post("/professional/role-change/submit")).data);
      toast.success("Your request was sent");
    });
  };
  const withdraw = () => run(async () => {
    if (!await ask({title: "Withdraw your request?", message: `You stay ${from}. You can ask again later.`, action: "Withdraw request", danger: true})) return;
    setState((await api.post("/professional/role-change/withdraw")).data);
  });
  const finish = () => run(async () => setDone((await api.post("/professional/role-change/agree", {agree: true})).data));

  return <div className="kyc-page" data-testid="role-change">
    <PageHead eyebrow={`${from} account`} title="Role change" subtitle={`Registered as ${from} but you work as ${to}? One email address holds one role, so the account itself is corrected.`}>{request && <Status value={request.status}/>}</PageHead>
    <ol className="kyc-steps" aria-label="Steps">{STEPS.map((step, i) => <li key={step} className={i < place ? "is-done" : i === place ? "is-now" : ""} aria-current={i === place ? "step" : undefined}><b>{i + 1}</b>{step}</li>)}</ol>
    {state.active_work > 0 && <p className="kyc-warning" role="alert">{state.active_work} assigned {state.active_work === 1 ? "project is" : "projects are"} still open. They must be completed or given to someone else before your role can change.</p>}
    {request?.comment && <p className="kyc-warning kyc-lines"><strong>Message from ClimateWallah:</strong> {request.comment}</p>}

    {request?.status === "approved" && <Box title="Declaration">
      <p>{request.agreement_text}</p>
      <label className="kyc-check"><input type="checkbox" checked={agree} onChange={e => setAgree(e.target.checked)}/><span>I have read this and I agree.</span></label>
      <div className="kyc-actions"><Btn disabled={busy || !agree || state.active_work > 0} onClick={finish}>Agree and change my role to {to}</Btn></div>
      <p className="kyc-note">You are signed out after this. Sign in again with the same email and password.</p>
    </Box>}

    {open ? <form onSubmit={send} className="kyc-page" aria-label="Role change request">
      <Box title={`From ${from} to ${to}`}>
        <label className="kyc-field kyc-wide"><span>Why is the present role wrong? <b aria-hidden="true">*</b></span>
          <textarea className="cw-input" required minLength={10} maxLength={2000} rows={4} value={reason} onChange={e => setReason(e.target.value)}/></label>
        <h3>Your details as {to}</h3>
        <RoleFields role={state.target} value={details} change={setDetails}/>
        <h3>Documents that support your request (optional, up to 5)</h3>
        {request?.files.map(file => <p key={file.id} className="kyc-file"><Paperclip size={16}/><a href={`${API}/professional/role-change/files/${file.id}`} target="_blank" rel="noreferrer">{file.original_name}</a>
          <button type="button" className="cw-control cw-control-ghost" disabled={busy} aria-label={`Remove ${file.original_name}`} onClick={() => run(async () => setState((await api.delete(`/professional/role-change/files/${file.id}`)).data))}><Trash2/></button></p>)}
        <div className="kyc-actions"><Btn type="button" variant="outline" disabled={busy || !ready || (request?.files.length || 0) >= 5} onClick={() => input.current?.click()}><Paperclip/> Attach a document</Btn>
          <input ref={input} type="file" hidden data-testid="role-file" accept=".pdf,.png,.jpg,.jpeg,.webp" onChange={e => attach(e.target.files?.[0])}/></div>
      </Box>
      <div className="kyc-actions"><Btn disabled={busy || !ready || state.active_work > 0}>Send request</Btn>{request && <Btn type="button" variant="ghost" disabled={busy} onClick={withdraw}>Withdraw request</Btn>}</div>
    </form> : request && <Box title={`From ${from} to ${to}`}>
      <p className="kyc-lines">{request.reason}</p>
      <RoleFacts role={request.to} value={request.details}/>
      {request.files.map(file => <p key={file.id} className="kyc-file"><Paperclip size={16}/><a href={`${API}/professional/role-change/files/${file.id}`} target="_blank" rel="noreferrer">{file.original_name}</a></p>)}
      <div className="kyc-actions"><Btn variant="ghost" disabled={busy} onClick={withdraw}>Withdraw request</Btn></div>
    </Box>}
    {request && !!request.history.length && <Box title="History"><History rows={request.history}/></Box>}
    {!!state.past.length && <Box title="Earlier requests">{state.past.map(row => <details key={row.id} className="kyc-past"><summary>{ROLE_NAMES[row.from]} to {ROLE_NAMES[row.to]} · {day(row.created_at)} <Status value={row.status}/></summary><History rows={row.history}/></details>)}</Box>}
    {/* The sign-in of the old role has ended, so the only way on is the sign-in page. */}
    {done && <Popup title="Your role has changed" size="small" close={() => window.location.assign("/portal/login")} closeLabel="Sign in again"
      footer={<Btn onClick={() => window.location.assign("/portal/login")}>Sign in again</Btn>}><p>{done.message}</p><p>Your new ID: <strong>{done.public_id}</strong></p></Popup>}
  </div>;
}
