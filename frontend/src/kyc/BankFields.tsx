import React, {useState} from "react";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Details} from "@/admin/components/ui";
import {Input} from "./parts";
import type {KycBank} from "./kyc";

const EMPTY = {account_holder_name: "", account_number: "", confirm_account_number: "", ifsc: "", upi_id: "", pan: ""};

/** PAN and bank numbers are stored encrypted, so they are never shown again and have to be typed again for a change. */
export default function BankFields({bank, name, indian, locked, saved}: {bank: KycBank; name: string; indian: boolean; locked: boolean; saved: () => void}) {
  const complete = !!bank.bank_last4 && (!indian || !!bank.pan_last4);
  const [edit, setEdit] = useState(!complete);
  const [form, setForm] = useState({...EMPTY, account_holder_name: bank.account_holder_name || name, ifsc: bank.ifsc || ""});
  const [busy, setBusy] = useState(false);
  const put = (key: keyof typeof EMPTY, upper = false) => (e: React.ChangeEvent<HTMLInputElement>) => setForm({...form, [key]: upper ? e.target.value.toUpperCase() : e.target.value});

  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (form.account_number !== form.confirm_account_number) { toast.error("The two account numbers are different."); return; }
    setBusy(true);
    try {
      await api.put("/reviewer/payout-profile", {...form, gst_registered: false});
      setForm({...EMPTY, account_holder_name: form.account_holder_name, ifsc: form.ifsc});
      setEdit(false);
      toast.success("PAN and bank details saved");
      saved();
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  if (!edit || locked) return <>
    <Details items={[["Account holder", bank.account_holder_name], ["Bank account", bank.bank_last4 && `•••• ${bank.bank_last4}`], ["IFSC", bank.ifsc], ["UPI ID", bank.upi_masked], ["PAN", bank.pan_last4 && `•••••• ${bank.pan_last4}`]]}/>
    {!locked && <div className="kyc-actions"><button type="button" className="cw-control cw-control-secondary" onClick={() => setEdit(true)}>Change PAN and bank details</button></div>}
  </>;
  return <form onSubmit={save} className="kyc-form" aria-label="PAN and bank details">
    <div className="kyc-grid">
      <Input label="PAN number" required={indian} maxLength={10} pattern="[A-Z]{5}[0-9]{4}[A-Z]" title="Five letters, four digits and one letter" autoComplete="off" value={form.pan} onChange={put("pan", true)}/>
      <Input label="Account holder name" required minLength={2} maxLength={150} value={form.account_holder_name} onChange={put("account_holder_name")}/>
      <Input label="Bank account number" required inputMode="numeric" pattern="[0-9 ]{8,24}" title="8 to 20 digits" autoComplete="off" value={form.account_number} onChange={put("account_number")}/>
      <Input label="Type the account number again" required inputMode="numeric" autoComplete="off" value={form.confirm_account_number} onChange={put("confirm_account_number")}/>
      <Input label="IFSC" required maxLength={11} pattern="[A-Z]{4}0[A-Z0-9]{6}" title="Four letters, a zero and six characters" value={form.ifsc} onChange={put("ifsc", true)}/>
      <Input label="UPI ID (optional)" maxLength={128} placeholder="name@bank" autoComplete="off" value={form.upi_id} onChange={put("upi_id")}/>
    </div>
    <div className="kyc-actions"><button className="cw-control cw-control-primary" disabled={busy}>Save PAN and bank details</button>
      {complete && <button type="button" className="cw-control cw-control-ghost" onClick={() => setEdit(false)}>Cancel</button>}</div>
  </form>;
}
