import type {PaymentSettingsView} from "@/types/admin";
import type { ApiFailure } from "@/lib/api";
import React, { useState } from "react";
import { ShieldCheck } from "lucide-react";
import { toast } from "sonner";
import { api, apiError } from "@/lib/api";

const modes = [
  ["test", "Test Mode", "Free access. No checkout or subscription payment."],
  ["live", "Live Mode", "Collect real payments through Razorpay for applicable fees."],
];
const fields: [string, string, "key_id_masked" | "key_secret_masked" | "webhook_secret_masked"][] = [
  ["key_id", "Live Key ID", "key_id_masked"],
  ["key_secret", "Key secret", "key_secret_masked"],
  ["payment_webhook_secret", "Webhook secret", "webhook_secret_masked"],
];

export default function PaymentSettings({ saved, onSave }: {saved: PaymentSettingsView; onSave: (settings: PaymentSettingsView) => void}) {
  const [mode, setMode] = useState(saved.mode);
  const [keys, setKeys] = useState<Record<string, string>>({});
  const [confirmed, setConfirmed] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const live = mode === "live";

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if (busy || !saved.can_manage || (live && !confirmed)) return;
    setBusy(true);
    setError("");
    try {
      const { data } = await api.put("/admin/portal/payment-settings", {
        mode, revision: saved.revision, confirm_live: live && confirmed, ...keys,
      });
      onSave({ ...data, can_manage: saved.can_manage });
      toast.success(live ? "Live Mode saved" : "Test Mode saved · Payments off");
    } catch (err) {
      setError(apiError((err as ApiFailure).response?.data?.detail || "Could not save payment settings. Try again."));
    } finally {
      setBusy(false);
    }
  }

  return <form onSubmit={submit} className="cw-billing-section cw-raised" aria-labelledby="payment-title">
    <div className="cw-billing-section-heading">
      <span className="cw-billing-section-icon"><ShieldCheck size={21} /></span>
      <div><h2 id="payment-title">Payment settings</h2><p>One mode applies to clients, reviewers and auditors.</p></div>
    </div>
    {saved.mode === "live" && !saved.razorpay_enabled && <p role="alert" className="my-3 text-amber-800">Checkout unavailable. Verify the live keys and webhook secret.</p>}
    <fieldset disabled={busy || !saved.can_manage} className="min-w-0">
      <legend className="sr-only">Payment mode</legend>
      <div className="my-4 grid gap-3 md:grid-cols-2">
        {modes.map(([id, title, detail]) => <label key={id} className={`flex items-start gap-3 rounded-2xl border p-4 ${mode === id ? "border-emerald-700 bg-emerald-50" : "border-slate-200"}`}>
          <input type="radio" name="payment-mode" className="mt-1 h-4 w-4 flex-none accent-emerald-800"
            checked={mode === id} onChange={() => {setMode(id); setConfirmed(false); setError("");}} />
          <span><strong>{title}</strong><span className="mt-1 block text-sm text-slate-600">{detail}</span></span>
        </label>)}
      </div>
      {saved.can_manage && <>
        <details className="mb-4 rounded-2xl bg-slate-50 p-4" open={live}>
          <summary className="cursor-pointer font-medium">Razorpay credentials</summary>
          <p className="my-3 text-sm">Leave saved fields blank to keep their values. Live Mode checks the API keys without creating an order.</p>
          <div className="grid gap-4 lg:grid-cols-3">
            {fields.map(([name, label, mask]) => <label key={name} className="min-w-0 text-sm">{label}
              <input className="cw-input mt-1 w-full" type={name === "key_id" ? "text" : "password"}
                autoComplete="new-password" placeholder={saved[mask] || label} value={keys[name] || ""}
                onChange={event => {setKeys({...keys, [name]: event.target.value}); setConfirmed(false);}} />
            </label>)}
          </div>
        </details>
        {live && <label className="my-4 flex items-start gap-2 text-sm">
          <input className="mt-0.5 h-4 w-4 flex-none appearance-none rounded-full border border-emerald-800 checked:bg-emerald-800 checked:ring-2 checked:ring-inset checked:ring-white" type="checkbox"
            checked={confirmed} onChange={e => setConfirmed(e.target.checked)} />
          I confirm that Live Mode enables real payments.
        </label>}
        {error && <p role="alert" className="mb-3 text-red-700">{error}</p>}
        <button className="cw-control cw-control-primary" disabled={busy || (live && !confirmed)}>
          {busy ? "Saving…" : "Save payment settings"}
        </button>
      </>}
    </fieldset>
    {!saved.can_manage && <p>Read only · Contact your Super Admin to change payment settings.</p>}
  </form>;
}
