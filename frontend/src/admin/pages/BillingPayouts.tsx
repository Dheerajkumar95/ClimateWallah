import type {AreaTier, BillingSettings, Earning, EarningGroup, Payout, PaymentSettingsView, PlanField, PlanKey, ProfessionalRole} from "@/types/admin";
import type { ApiFailure } from "@/lib/api";
import React, { useEffect, useMemo, useState } from "react";
import { Save, Info, IndianRupee, Loader2, Send, X } from "lucide-react";
import { toast } from "sonner";
import { api, apiError } from "@/lib/api";
import PaymentSettings from "./PaymentSettings";
import { money } from "@/lib/razorpay";
import "./billing.css";
import FinanceDashboard from "./FinanceDashboard";

const inputClass = "cw-input w-full";

function groupEarnings(earnings: Earning[]) {
  return Object.values(earnings.filter((item) => item.status === "approved").reduce<Record<string, EarningGroup>>((groups, item) => {
    const month = String(item.approved_at || item.created_at || "").slice(0, 7) || "Unscheduled";
    const key = `${item.reviewer_id}:${month}`;
    if (!groups[key]) groups[key] = { reviewer_id: item.reviewer_id, reviewer: item.reviewer, month, items: [], amount: 0 };
    groups[key].items.push(item); groups[key].amount += item.gross_paise || item.base_paise || 0; return groups;
  }, {})).sort((a, b) => String(b.month).localeCompare(String(a.month)));
}

export default function BillingPayouts() {
  const [settings, setSettings] = useState<BillingSettings | null>(null);
  const [gateway, setGateway] = useState<PaymentSettingsView | null>(null);
  const [earnings, setEarnings] = useState<Earning[]>([]);
  const [payouts, setPayouts] = useState<Payout[]>([]);
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const [payoutReviewer, setPayoutReviewer] = useState<EarningGroup | null>(null);
  const [markPaid, setMarkPaid] = useState<Payout | null>(null);
  const [utr, setUtr] = useState("");

  const load = async () => {
    try {
      const [a,b,c,d] = await Promise.all([
        api.get("/admin/portal/billing-settings"), api.get("/admin/portal/payment-settings"),
        api.get("/admin/portal/earnings"), api.get("/admin/portal/payouts"),
      ]);
      setSettings(withPlanDefaults(a.data)); setGateway(b.data); setEarnings(c.data || []); setPayouts(d.data || []); setRevision(n => n+1);
    } catch (error) { toast.error(apiError((error as ApiFailure).response?.data?.detail)); }
  };
  useEffect(() => { load(); }, []);
  const groups = useMemo(() => groupEarnings(earnings), [earnings]);

  const saveBilling = async () => {
    setBusy(true); try {
      const { data } = await api.put("/admin/portal/billing-settings", {
        reviewer_project_earning_paise: settings!.reviewer_project_earning_paise,
        auditor_project_earning_paise: settings!.auditor_project_earning_paise,
        ...(settings!.can_price ? {
          ...Object.fromEntries(planKeys.map(key => [key, settings![key]])),
          gst_rate: Number(settings!.gst_rate),
          energy_standard_paise: settings!.energy_standard_paise,
          energy_expert_paise: settings!.energy_expert_paise,
          area_tiers: (settings!.area_tiers || []).map(tier => ({...tier, max_sqft: Number(tier.max_sqft)})),
        } : {}),
      }); setSettings(withPlanDefaults(data)); toast.success("Billing settings saved");
    } catch (error) { toast.error(apiError((error as ApiFailure).response?.data?.detail)); } finally { setBusy(false); }
  };

  const createPayout = async () => {
    setBusy(true); try { const { data } = await api.post("/admin/portal/payouts", { reviewer_id: payoutReviewer!.reviewer_id, earning_ids: payoutReviewer!.items.map((x) => x.id), notes: "Month-end professional payout" }); toast.success(data.status === "awaiting_manual_transfer" ? "Manual payout batch created" : "Payout initiated"); setPayoutReviewer(null); await load(); }
    catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
      setPayoutReviewer(null);
      await load();
    } finally { setBusy(false); }
  };

  const completeManual = async () => {
    if (!utr.trim()) return toast.error("Enter UTR / transaction reference"); setBusy(true);
    try { await api.post(`/admin/portal/payouts/${markPaid!.id}/mark-paid`, { utr }); toast.success("Payout marked as paid"); setMarkPaid(null); setUtr(""); await load(); }
    catch (error) { toast.error(apiError((error as ApiFailure).response?.data?.detail)); } finally { setBusy(false); }
  };


  if (!settings || !gateway) return <div className="cw-billing-loading" role="status" aria-label="Loading billing settings"><Loader2 className="h-6 w-6 animate-spin" /></div>;

  const enabled = settings.can_payout && gateway.mode === "live";
  return <div className="cw-billing" aria-busy={busy}>
    <header className="cw-billing-heading">
      <div><p className="cw-billing-eyebrow">Finance control</p><h1>Billing &amp; Payments</h1><p>Manage payment methods, pricing, transactions and professional payouts.</p></div>
      <span className="cw-billing-status is-active">{gateway.mode === "live" ? "Live Mode" : "Test Mode · Free"}</span>
    </header>

    <FinanceDashboard revision={revision}/>
    <PaymentSettings key={gateway.revision} saved={gateway} onSave={setGateway} />

    {settings.can_price && <section className="cw-billing-section cw-raised" aria-labelledby="billing-pricing-title">
      <div className="cw-billing-section-heading"><span className="cw-billing-section-icon"><IndianRupee size={21} /></span><div><h2 id="billing-pricing-title">Pricing &amp; GST</h2><p>Manage service fees and professional plans.</p></div></div>
      <div className="cw-billing-pricing-fields">
        <Field label="Auditor earning per audit (₹)"><RupeeInput paise={settings.auditor_project_earning_paise||0} onChange={v=>setSettings({...settings,auditor_project_earning_paise:Number(v)})}/></Field>
        {settings.can_price && <Field label="GST rate (%)"><input className={inputClass} type="number" value={settings.gst_rate} onChange={(e) => setSettings({ ...settings, gst_rate: e.target.value })} /></Field>}
        <Field label="Reviewer earning/project (₹)"><RupeeInput paise={settings.reviewer_project_earning_paise} onChange={(v) => setSettings({ ...settings, reviewer_project_earning_paise: v })} /></Field>
      </div>
      {settings.can_price && <>
      <PlanSettings settings={settings} setSettings={setSettings}/>
      <h3 className="mt-6 font-semibold">AI Energy Audit</h3>
      <p>Flat fee per audit before GST. Set a fee to ₹0 for complimentary access.</p>
      <div className="my-4 grid gap-4 md:grid-cols-2">
        {["standard","expert"].map(service => {
          const key = ("energy_" + service + "_paise") as "energy_standard_paise" | "energy_expert_paise";
          return <Field key={key} label={service === "standard" ? "Standard review (₹)" : "Expert assistance (₹)"}>
            <RupeeInput paise={settings[key]} onChange={value => setSettings({...settings,[key]:value})}/>
          </Field>;
        })}
      </div>
      <h3 className="mt-6 font-semibold">Building Certification</h3>
      <p>Base prices by area before the rating multiplier and GST. Expert assistance includes review.</p>
      <div className="cw-billing-tiers">{(settings.area_tiers || []).map((tier,index) => <div key={tier.id} className="cw-billing-tier">
        <input className={inputClass} aria-label={`Pricing tier ${index + 1} name`} value={tier.label} onChange={(e) => setSettings({ ...settings, area_tiers: settings.area_tiers.map((x,i) => i===index ? {...x,label:e.target.value}:x) })} />
        <Field label="Maximum sq ft"><input className={inputClass} type="number" value={tier.max_sqft} onChange={(e) => setSettings({ ...settings, area_tiers: settings.area_tiers.map((x,i) => i===index ? {...x,max_sqft:e.target.value}:x) })} /></Field>
        <Field label="Standard review (₹)"><RupeeInput paise={tier.base_paise} onChange={(v) => setSettings({ ...settings, area_tiers: settings.area_tiers.map((x,i) => i===index ? {...x,base_paise:v}:x) })} /></Field>
        <Field label="Expert assistance (₹)"><RupeeInput paise={tier.expert_paise ?? tier.base_paise}
          onChange={value => setSettings({...settings, area_tiers:settings.area_tiers.map((x,i) => i===index ? {...x,expert_paise:value} : x)})}/></Field>
      </div>)}</div>
      </>}
      <div className="cw-billing-save-row"><p><Info size={17} /> Rates are stored in your billing settings.</p><button type="button" onClick={saveBilling} disabled={busy} className="cw-control cw-control-primary"><Save size={18} /> Save pricing</button></div>
    </section>}

    <PendingEarnings rows={earnings.filter(row => row.status === "pending")} enabled={enabled} reload={load}/>
    <PayoutGroups enabled={enabled} groups={groups} onSelect={setPayoutReviewer} />
    <section className="cw-billing-section cw-raised" aria-labelledby="payout-history-title"><h2 id="payout-history-title">Payout history</h2>
      <div className="cw-billing-table-scroll" tabIndex={0} role="region" aria-label="Payout history"><table className="cw-billing-table cw-billing-history"><thead><tr><th>Professional</th><th>Provider</th><th>Amount</th><th>Status</th><th>Reference</th><th>Created</th><th>Action</th></tr></thead><tbody>
        {payouts.map((p)=><tr key={p.id}><td>{p.reviewer?.name || p.reviewer_id}</td><td className="capitalize">{p.provider}</td><td className="cw-billing-amount">{money(p.amount_paise)}</td><td><PaymentStatus status={p.status} /></td><td className="cw-billing-reference">{p.transaction_id || p.utr || p.razorpay_payout_id || p.id}</td><td>{(p.created_at||"").slice(0,10)}</td><td>{enabled && p.status === "awaiting_manual_transfer" ? <button type="button" onClick={() => setMarkPaid(p)} className="cw-control cw-control-secondary">Mark paid</button> : "—"}</td></tr>)}
        {!payouts.length && <tr><td colSpan={7} className="cw-billing-empty">No payout history yet.</td></tr>}
      </tbody></table></div>
    </section>

    {payoutReviewer && <Modal title="Confirm payout" close={() => setPayoutReviewer(null)}><p>Create a payout batch for approved professional earnings.</p><div className="cw-billing-confirm-amount">{money(payoutReviewer.amount)}</div><button type="button" onClick={createPayout} disabled={busy} className="cw-control cw-control-primary w-full">Create payout</button></Modal>}
    {markPaid && <Modal title="Record manual payout" close={() => setMarkPaid(null)}><Field label="UTR / bank transaction reference"><input autoFocus value={utr} onChange={(e)=>setUtr(e.target.value)} className={inputClass}/></Field><button type="button" onClick={completeManual} disabled={busy} className="cw-control cw-control-primary mt-5 w-full">Confirm payment</button></Modal>}
  </div>;
}

function PendingEarnings({rows, enabled, reload}: {rows: Earning[]; enabled?: boolean; reload: () => Promise<void>}) {
  const [limit, setLimit] = useState(10);
  const [selected, select] = useState<Earning | null>(null);
  const [amount, setAmount] = useState("");
  const [reason, setReason] = useState("");
  const [saving, setSaving] = useState(false);
  const base = Math.round(Number(amount) * 100);
  const changed = selected && base !== selected.base_paise;
  async function approve(event: React.FormEvent) {
    event.preventDefault();
    if (!enabled || saving) return;
    setSaving(true);
    try {
      await api.post("/admin/portal/payouts/earnings/" + selected!.id + "/approve", {base_paise: base, reason: changed ? reason : ""});
      select(null);
      toast.success("Earning approved");
      await reload();
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setSaving(false); }
  }
  return <section className="cw-billing-section cw-raised">
    <h2>Pending earnings · {rows.length}</h2>
    <p>{enabled ? "Confirm the fee for the final professional before creating a payout." : "Approval requires Live Mode and payout access."}</p>
    {rows.slice(0,limit).map(row => <div key={row.id} className="flex flex-wrap items-center justify-between gap-3 border-b py-4">
      <div className="min-w-0 break-words"><strong>{row.project_name || row.project_id}</strong>
        <p>{row.reviewer?.name || row.reviewer_id} · {row.kind === "energy_audit" ? "Auditor" : "Reviewer"}</p></div>
      <div className="flex flex-wrap items-center gap-3"><strong>{money(row.gross_paise)}</strong>
        <button disabled={!enabled} className="cw-control cw-control-secondary"
          onClick={() => {select(row); setReason(""); setAmount(String(row.base_paise/100));}}>Review earning</button></div>
    </div>)}
    {rows.length > limit && <button className="cw-control mx-auto mt-4" onClick={() => setLimit(limit+10)}>Show 10 more</button>}
    {selected && <Modal title="Approve earning" close={() => !saving && select(null)}>
      <form onSubmit={approve} className="space-y-4">
        <p>{selected.project_name} · {selected.reviewer?.name}</p>
        <Field label="Base earning (₹)"><input className={inputClass} required type="number" step="0.01" min="0.01" max="1000000"
          value={amount} onChange={e => setAmount(e.target.value)}/></Field>
        {changed && <Field label="Reason for adjustment"><textarea className={inputClass} required maxLength={500}
          value={reason} onChange={e => setReason(e.target.value)}/></Field>}
        <p>Including {selected.gst_rate}% GST · <strong>{money(base + Math.round(base*selected.gst_rate/100))}</strong></p>
        <button className="cw-control cw-control-primary" disabled={saving || !enabled || (changed! && !reason.trim())}>Approve earning</button>
      </form>
    </Modal>}
  </section>;
}

function PayoutGroups({ enabled, groups, onSelect }: {enabled?: boolean; groups: EarningGroup[]; onSelect: (group: EarningGroup) => void}) {
  return <section className="cw-billing-section cw-raised" aria-labelledby="payouts-due-title"><h2 id="payouts-due-title">Professional payouts due</h2><p>Only approved real earnings appear here.</p>
    <div className="cw-billing-table-scroll" tabIndex={0} role="region" aria-label="Amounts due"><table className="cw-billing-table cw-billing-due"><thead><tr><th>Professional</th><th>Month</th><th>Projects</th><th>Payable</th><th>Action</th></tr></thead><tbody>
      {groups.map((g)=><tr key={`${g.reviewer_id}:${g.month}`}><td><div>{g.reviewer?.name || g.reviewer_id}</div><small>{g.reviewer?.email}</small></td><td>{g.month}</td><td>{g.items.length}</td><td className="cw-billing-amount">{money(g.amount)}</td><td><button type="button" disabled={!enabled} onClick={()=>onSelect(g)} className="cw-control cw-control-primary"><Send size={16}/> Create payout</button></td></tr>)}
      {!groups.length&&<tr><td colSpan={5} className="cw-billing-empty">No approved unpaid earnings.</td></tr>}
    </tbody></table></div>
  </section>;
}
function PaymentStatus({status}: {status: string}) {
  const tone = ["paid", "captured", "completed", "approved", "processed"].includes(status) ? "success" : ["failed", "rejected", "cancelled", "canceled"].includes(status) ? "danger" : ["verification_pending", "awaiting_manual_transfer", "pending", "processing", "created"].includes(status) ? "pending" : "neutral";
  return <span className={`cw-billing-payment-status is-${tone}`}>{String(status || "—").replace(/_/g, " ")}</span>;
}
function Field({label,children}: {label: string; children: React.ReactNode}) { return <label className="cw-billing-field"><span>{label}</span>{children}</label>; }
function RupeeInput({paise,onChange}: {paise?: number; onChange: (paise: number) => void}) { return <input className={inputClass} type="number" min="0" step="0.01" value={Number(paise||0)/100} onChange={(e)=>onChange(Math.round(Number(e.target.value||0)*100))}/>; }
function Modal({title,close,children}: {title: string; close: () => void; children: React.ReactNode}) {
  return <div className="cw-billing-modal-backdrop" onClick={close}><div className="cw-dialog cw-billing-modal" role="dialog" aria-modal="true" aria-label={title} onClick={(e)=>e.stopPropagation()}><div className="cw-billing-modal-heading"><h2>{title}</h2><button type="button" onClick={close} aria-label="Close dialog" className="cw-control cw-control-ghost cw-control-icon"><X size={20}/></button></div>{children}</div></div>;
}

const roles: ProfessionalRole[] = ["reviewer", "auditor"];
const planKeys = roles.flatMap(role => (["monthly_plan_paise", "plan_days", "monthly_limit"] as const).map(field => (role+"_"+field) as PlanKey));
function withPlanDefaults(data: Partial<BillingSettings>): BillingSettings {
  return {
    reviewer_monthly_plan_paise: 29900, reviewer_plan_days: 30,
    auditor_monthly_plan_paise: data.reviewer_monthly_plan_paise ?? 29900,
    auditor_plan_days: data.reviewer_plan_days ?? 30,
    reviewer_monthly_limit: 0, auditor_monthly_limit: 0, ...data,
  } as BillingSettings;
}

function PlanSettings({settings, setSettings}: {settings: BillingSettings; setSettings: React.Dispatch<React.SetStateAction<BillingSettings | null>>}) {
  return <section className="mt-6" aria-label="Professional plans">
    <h3 className="font-semibold">Professional plans</h3>
    <p>Fees exclude GST. ₹0 means free access. Limits reset each calendar month at 00:00 UTC. Use 0 for unlimited assignments.</p>
    <div className="mt-4 grid gap-4 lg:grid-cols-2">
      {roles.map(role => {
        const set = (field: PlanField, value: number) => setSettings(current => ({...current!, [role+"_"+field]:value}));
        const title = role === "auditor" ? "Auditor" : "Reviewer";
        return <fieldset key={role} className="min-w-0 space-y-3 rounded-2xl border bg-slate-50 p-4">
          <legend className="px-2 font-semibold">{title} plan</legend>
          <Field label={title+" fee (₹)"}><RupeeInput paise={settings[(role+"_monthly_plan_paise") as PlanKey]} onChange={v=>set("monthly_plan_paise",v)}/></Field>
          <Field label="Validity in days"><input className={inputClass} type="number" min="1" max="366"
            value={settings[(role+"_plan_days") as PlanKey]} onChange={e=>set("plan_days",Number(e.target.value))}/></Field>
          <Field label="Monthly assignment limit"><input className={inputClass} type="number" min="0"
            value={settings[(role+"_monthly_limit") as PlanKey]} onChange={e=>set("monthly_limit",Number(e.target.value))}/></Field>
        </fieldset>;
      })}
    </div>
    <p className="mt-3 text-sm">New fees and validity apply at checkout. Saved limits apply to new assignments immediately.</p>
  </section>;
}
