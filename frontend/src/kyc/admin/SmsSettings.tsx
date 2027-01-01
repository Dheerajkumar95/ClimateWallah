import React, {useCallback, useEffect, useState} from "react";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Btn, Loader, Toggle} from "@/admin/components/ui";
import {Input} from "../parts";
import type {SmsView} from "../kyc";

const PATH = "/admin/portal/professional-sms";

/** Codes by SMS stay off until the Super Admin has stored the key of an SMS company. */
export default function SmsSettings() {
  const [view, setView] = useState<SmsView | null>(null);
  const [provider, setProvider] = useState("");
  const [values, setValues] = useState<Record<string, string>>({});
  const [enabled, setEnabled] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const show = useCallback((data: SmsView) => {
    const chosen = data.providers.find(p => p.id === data.provider) || data.providers[0];
    setView(data);
    setEnabled(data.enabled);
    setProvider(chosen?.id || "");
    setValues(Object.fromEntries((chosen?.settings || []).map(s => [s.key, s.value || ""])));
  }, []);
  useEffect(() => { api.get(PATH).then(r => show(r.data)).catch(e => setError(apiError(e))); }, [show]);
  if (error) return <p role="alert" className="kyc-warning">{error}</p>;
  if (!view) return <Loader/>;
  const company = view.providers.find(p => p.id === provider);
  async function save(event: React.FormEvent) {
    event.preventDefault();
    setBusy(true);
    try { show((await api.put(PATH, {enabled, provider, values})).data); toast.success("Saved"); }
    catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  return <form onSubmit={save} className="cw-card kyc-box" aria-label="Mobile verification">
    <h2>Mobile verification by SMS <span className={`kyc-status ${view.enabled ? "kyc-good" : "kyc-wait"}`}>{view.enabled ? "On" : "Off"}</span></h2>
    <p className="kyc-note">While this is off, people type their mobile number without a code. When it is on, a Verify button appears and the number must be confirmed before the form can be sent.</p>
    <div className="kyc-grid">
      <Input label="SMS company"><select className="cw-input" value={provider} onChange={e => {setProvider(e.target.value); setValues({});}}>{view.providers.map(p => <option key={p.id} value={p.id}>{p.label}</option>)}</select></Input>
      {company?.settings.map(s => <Input key={s.key} label={s.label} type={s.secret ? "password" : "text"} autoComplete="off" maxLength={256} value={values[s.key] || ""} placeholder={s.secret && s.saved ? "Saved. Type a new one to replace it." : ""}
        onChange={e => setValues({...values, [s.key]: e.target.value})}/>)}
    </div>
    <Toggle checked={enabled} onChange={setEnabled} label="Ask for a code by SMS"/>
    <div className="kyc-actions"><Btn disabled={busy || !provider}>Save</Btn></div>
  </form>;
}
