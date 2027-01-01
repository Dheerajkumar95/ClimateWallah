import React, {useEffect, useState} from "react";
import {CheckCircle2} from "lucide-react";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Popup} from "@/theme/Popup";
import {Input} from "./parts";
import type {KycForm} from "./kyc";

/** The button next to the mobile number. It appears only while the Super Admin has switched codes by SMS on. */
export default function PhoneCheck({phone, verified, done}: {phone: string; verified: boolean; done: (form: KycForm) => void}) {
  const [sent, setSent] = useState("");
  const [code, setCode] = useState("");
  const [wait, setWait] = useState(0);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (!wait) return undefined;
    const timer = window.setTimeout(() => setWait(wait - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [wait]);

  async function send() {
    setBusy(true);
    try {
      const {data} = await api.post("/professional/kyc/phone/code", {phone});
      setSent(data.phone);
      setCode("");
      setWait(data.wait_seconds);
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  async function confirm(event: React.FormEvent) {
    event.preventDefault();
    setBusy(true);
    try {
      done((await api.post("/professional/kyc/phone/confirm", {phone: sent, code})).data);
      setSent("");
      toast.success("Mobile number verified");
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  if (verified) return <span className="kyc-status kyc-good"><CheckCircle2 size={14}/> Verified</span>;
  return <><button type="button" className="cw-control cw-control-secondary" disabled={busy || !phone.trim()} onClick={send}>Verify</button>
    {sent && <Popup title="Verify your mobile number" size="small" busy={busy} close={() => setSent("")} subtitle={`We sent a 6-digit code to ${sent}.`}>
      <form onSubmit={confirm} className="kyc-form">
        <Input label="Code from the SMS" required autoFocus inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} value={code} onChange={e => setCode(e.target.value.replace(/\D/g, ""))}/>
        <div className="kyc-actions"><button className="cw-control cw-control-primary" disabled={busy || code.length !== 6}>Confirm</button>
          <button type="button" className="cw-control cw-control-ghost" disabled={busy || wait > 0} onClick={send}>{wait ? `New code in ${wait} s` : "Send a new code"}</button></div>
      </form>
    </Popup>}</>;
}
