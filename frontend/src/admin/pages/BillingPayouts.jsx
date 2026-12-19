import React, { useEffect, useMemo, useState } from "react";
import { Banknote, CheckCircle2, CreditCard, IndianRupee, Loader2, Save, Send, Settings2, Upload, WalletCards, X, XCircle, QrCode, Info } from "lucide-react";
import { toast } from "sonner";
import { api, apiError, resolveUploadUrl } from "@/lib/api";
import { money } from "@/lib/razorpay";
import { Toggle } from "@/admin/components/ui";
import "./billing.css";

const inputClass = "cw-input w-full";

function groupEarnings(earnings) {
  return Object.values(earnings.filter((item) => item.status === "approved").reduce((groups, item) => {
    const month = String(item.approved_at || item.created_at || "").slice(0, 7) || "Unscheduled";
    const key = `${item.reviewer_id}:${month}`;
    if (!groups[key]) groups[key] = { reviewer_id: item.reviewer_id, reviewer: item.reviewer, month, items: [], amount: 0 };
    groups[key].items.push(item); groups[key].amount += item.gross_paise || item.base_paise || 0; return groups;
  }, {})).sort((a, b) => String(b.month).localeCompare(String(a.month)));
}

export default function BillingPayouts() {
  const [settings, setSettings] = useState(null);
  const [gateway, setGateway] = useState(null);
  const [earnings, setEarnings] = useState([]);
  const [payouts, setPayouts] = useState([]);
  const [transactions, setTransactions] = useState([]);
  const [busy, setBusy] = useState(false);
  const [payoutReviewer, setPayoutReviewer] = useState(null);
  const [markPaid, setMarkPaid] = useState(null);
  const [utr, setUtr] = useState("");

  const load = async () => {
    try {
      const [a,b,c,d,e] = await Promise.all([
        api.get("/admin/portal/billing-settings"), api.get("/admin/portal/payment-settings"),
        api.get("/admin/portal/earnings"), api.get("/admin/portal/payouts"), api.get("/admin/portal/transactions"),
      ]);
      setSettings(a.data); setGateway(b.data); setEarnings(c.data || []); setPayouts(d.data || []); setTransactions(e.data || []);
    } catch (error) { toast.error(apiError(error.response?.data?.detail)); }
  };
  useEffect(() => { load(); }, []);
  const groups = useMemo(() => groupEarnings(earnings), [earnings]);

  const saveBilling = async () => {
    setBusy(true); try {
      const { data } = await api.put("/admin/portal/billing-settings", {
        ...settings, gst_rate: Number(settings.gst_rate), reviewer_monthly_plan_paise: Number(settings.reviewer_monthly_plan_paise),
        reviewer_project_earning_paise: Number(settings.reviewer_project_earning_paise), reviewer_plan_days: Number(settings.reviewer_plan_days),
        area_tiers: (settings.area_tiers || []).map((tier) => ({ ...tier, max_sqft: Number(tier.max_sqft), base_paise: Number(tier.base_paise) })),
      }); setSettings(data); toast.success("Billing settings saved");
    } catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  const saveGateway = async () => {
    setBusy(true); try {
      const payload = { ...gateway, key_id: gateway.key_id || undefined, key_secret: gateway.key_secret || undefined, payment_webhook_secret: gateway.payment_webhook_secret || undefined };
      const { data } = await api.put("/admin/portal/payment-settings", payload); setGateway(data); toast.success("Payment gateway settings saved");
    } catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  const testRazorpay = async () => {
    setBusy(true); try { await api.post("/admin/portal/payment-settings/test-razorpay"); toast.success("Razorpay connection successful"); await load(); }
    catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  const uploadQr = async (file) => {
    if (!file) return; setBusy(true);
    try { const body = new FormData(); body.append("file", file); const { data } = await api.post("/admin/portal/payment-settings/qr-image", body); setGateway({ ...gateway, qr_image_url: data.qr_image_url }); toast.success("QR image uploaded"); }
    catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  const createPayout = async () => {
    setBusy(true); try { const { data } = await api.post("/admin/portal/payouts", { reviewer_id: payoutReviewer.reviewer_id, earning_ids: payoutReviewer.items.map((x) => x.id), notes: "Month-end reviewer payout" }); toast.success(data.status === "awaiting_manual_transfer" ? "Manual payout batch created" : "Payout initiated"); setPayoutReviewer(null); await load(); }
    catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  const completeManual = async () => {
    if (!utr.trim()) return toast.error("Enter UTR / transaction reference"); setBusy(true);
    try { await api.post(`/admin/portal/payouts/${markPaid.id}/mark-paid`, { utr }); toast.success("Payout marked as paid"); setMarkPaid(null); setUtr(""); await load(); }
    catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  const decidePayment = async (row, decision) => {
    setBusy(true); try { await api.post(`/admin/portal/transactions/${row.id}/${decision}`, { notes: decision === "reject" ? "Transaction could not be verified." : null }); toast.success(decision === "approve" ? "Payment approved" : "Payment rejected"); await load(); }
    catch (error) { toast.error(apiError(error.response?.data?.detail)); } finally { setBusy(false); }
  };

  if (!settings || !gateway) return <div className="cw-billing-loading" role="status" aria-label="Loading billing settings"><Loader2 className="h-6 w-6 animate-spin" /></div>;
  const pendingVerification = transactions.filter((x) => x.provider === "qr_upi" && x.status === "verification_pending").length;

  return <div className="cw-billing" aria-busy={busy}>
    <header className="cw-billing-heading">
      <div><p className="cw-billing-eyebrow">Finance control</p><h1>Billing &amp; Payments</h1><p>Manage payment methods, pricing, transactions and reviewer payouts.</p></div>
      <div className="cw-billing-statuses"><StatusPill active={gateway.razorpay_enabled && gateway.razorpay_configured} label="Razorpay" /><StatusPill active={gateway.qr_enabled} label="QR / UPI" /></div>
    </header>

    <section className="cw-billing-section cw-raised" aria-labelledby="gateway-settings-title">
      <div className="cw-billing-section-heading"><span className="cw-billing-section-icon"><Settings2 size={21} /></span><div><h2 id="gateway-settings-title">Payment gateway settings</h2><p>Choose the payment methods available to your clients and reviewers.</p></div></div>
      <div className="cw-billing-gateways">
        <div className="cw-billing-gateway-card">
          <div className="cw-billing-card-heading"><div><h3>Razorpay</h3><p>Online UPI, cards and netbanking.</p></div><Toggle checked={!!gateway.razorpay_enabled} onChange={(v) => setGateway({ ...gateway, razorpay_enabled: v })} aria-label="Enable Razorpay" disabled={busy} /></div>
          <div className="cw-billing-fields">
            <Field label={`Key ID ${gateway.key_id_masked ? `(${gateway.key_id_masked})` : ""}`}><input className={inputClass} name="razorpay-key-id" autoComplete="off" value={gateway.key_id || ""} onChange={(e) => setGateway({ ...gateway, key_id: e.target.value })} placeholder="Enter your Razorpay key ID" /></Field>
            <Field label={`Key secret ${gateway.key_secret_masked ? `(${gateway.key_secret_masked})` : ""}`}><input type="password" name="razorpay-key-secret" autoComplete="new-password" className={inputClass} value={gateway.key_secret || ""} onChange={(e) => setGateway({ ...gateway, key_secret: e.target.value })} placeholder="Leave blank to keep saved secret" /></Field>
            <Field label={`Webhook secret ${gateway.webhook_secret_masked ? `(${gateway.webhook_secret_masked})` : ""}`}><input type="password" name="razorpay-webhook-secret" autoComplete="new-password" className={inputClass} value={gateway.payment_webhook_secret || ""} onChange={(e) => setGateway({ ...gateway, payment_webhook_secret: e.target.value })} placeholder="Optional but recommended" /></Field>
          </div>
          <button type="button" onClick={testRazorpay} disabled={busy || !gateway.razorpay_configured} className="cw-control cw-control-secondary cw-billing-test">Test connection</button>
        </div>
        <div className="cw-billing-gateway-card">
          <div className="cw-billing-card-heading"><div><h3>QR / UPI</h3><p>Manual verification by an administrator.</p></div><Toggle checked={!!gateway.qr_enabled} onChange={(v) => setGateway({ ...gateway, qr_enabled: v })} aria-label="Enable QR / UPI" disabled={busy} /></div>
          <div className="cw-billing-fields cw-billing-fields-pair">
            <Field label="UPI ID"><input className={inputClass} name="payment-upi-id" autoComplete="off" value={gateway.upi_id || ""} onChange={(e) => setGateway({ ...gateway, upi_id: e.target.value })} placeholder="business@bank" /></Field>
            <Field label="Payee name"><input className={inputClass} name="payment-payee" autoComplete="off" value={gateway.payee_name || ""} onChange={(e) => setGateway({ ...gateway, payee_name: e.target.value })} placeholder="Account holder name" /></Field>
          </div>
          <div className="cw-billing-qr-upload">
            <div className={`cw-billing-qr-preview ${gateway.qr_image_url ? "has-image" : ""}`}>
              {gateway.qr_image_url ? <img src={resolveUploadUrl(gateway.qr_image_url)} alt="Payment QR" /> : <><QrCode size={38} strokeWidth={1.6} /><span>QR preview</span></>}
            </div>
            <label className="cw-control cw-control-secondary cw-billing-upload-button"><Upload size={18} /> Upload QR<input type="file" className="sr-only" accept=".png,.jpg,.jpeg,.webp" disabled={busy} onChange={(e) => uploadQr(e.target.files?.[0])} /></label>
          </div>
          <p className="cw-billing-card-note">Use a clear, complete QR image with space around its edges.</p>
        </div>
      </div>
      <div className="cw-billing-save-row"><p><Info size={17} /> Changes apply after saving.</p><button type="button" onClick={saveGateway} disabled={busy} className="cw-control cw-control-primary"><Save size={18} /> Save payment settings</button></div>
    </section>

    <section className="cw-billing-section cw-raised" aria-labelledby="billing-pricing-title">
      <div className="cw-billing-section-heading"><span className="cw-billing-section-icon"><IndianRupee size={21} /></span><div><h2 id="billing-pricing-title">Pricing &amp; GST</h2><p>Set assessment pricing and reviewer plan rates.</p></div></div>
      <label className="my-4 flex items-center gap-3"><input type="checkbox" checked={settings.paid_mode!==false} onChange={e=>setSettings({...settings,paid_mode:e.target.checked})}/> Require payment for new submissions and professional assignments</label>
      <p>Save pricing to apply. Monthly limits use UTC calendar months. Zero means unlimited.</p>
      <div className="cw-billing-pricing-fields">
        {["reviewer","auditor"].map(role=><Field key={role} label={role+" monthly assignment limit"}><input className={inputClass} min="0" type="number" value={settings[role+"_monthly_limit"]??0} onChange={e=>setSettings({...settings,[role+"_monthly_limit"]:Number(e.target.value)})}/></Field>)}
        <Field label="Auditor earning per audit (₹)"><RupeeInput paise={settings.auditor_project_earning_paise||0} onChange={v=>setSettings({...settings,auditor_project_earning_paise:Number(v)})}/></Field>
        <Field label="GST rate (%)"><input className={inputClass} type="number" value={settings.gst_rate} onChange={(e) => setSettings({ ...settings, gst_rate: e.target.value })} /></Field>
        <Field label="Professional plan base (₹)"><RupeeInput paise={settings.reviewer_monthly_plan_paise} onChange={(v) => setSettings({ ...settings, reviewer_monthly_plan_paise: v })} /></Field>
        <Field label="Reviewer earning/project (₹)"><RupeeInput paise={settings.reviewer_project_earning_paise} onChange={(v) => setSettings({ ...settings, reviewer_project_earning_paise: v })} /></Field>
        <Field label="Plan days"><input className={inputClass} type="number" value={settings.reviewer_plan_days} onChange={(e) => setSettings({ ...settings, reviewer_plan_days: e.target.value })} /></Field>
      </div>
      <div className="cw-billing-tiers">{(settings.area_tiers || []).map((tier,index) => <div key={tier.id} className="cw-billing-tier">
        <input className={inputClass} aria-label={`Pricing tier ${index + 1} name`} value={tier.label} onChange={(e) => setSettings({ ...settings, area_tiers: settings.area_tiers.map((x,i) => i===index ? {...x,label:e.target.value}:x) })} />
        <Field label="Maximum sq ft"><input className={inputClass} type="number" value={tier.max_sqft} onChange={(e) => setSettings({ ...settings, area_tiers: settings.area_tiers.map((x,i) => i===index ? {...x,max_sqft:e.target.value}:x) })} /></Field>
        <Field label="Base price (₹)"><RupeeInput paise={tier.base_paise} onChange={(v) => setSettings({ ...settings, area_tiers: settings.area_tiers.map((x,i) => i===index ? {...x,base_paise:v}:x) })} /></Field>
      </div>)}</div>
      <div className="cw-billing-save-row"><p><Info size={17} /> Rates are stored in your billing settings.</p><button type="button" onClick={saveBilling} disabled={busy} className="cw-control cw-control-primary"><Save size={18} /> Save pricing</button></div>
    </section>

    <div className="cw-billing-metrics"><Metric Icon={IndianRupee} label="Approved unpaid" value={money(groups.reduce((s,g)=>s+g.amount,0))} /><Metric Icon={WalletCards} label="Transactions" value={transactions.length} /><Metric Icon={CreditCard} label="Awaiting QR verification" value={pendingVerification} /><Metric Icon={Banknote} label="Payout batches" value={payouts.length} /></div>

    <section className="cw-billing-section cw-raised" aria-labelledby="payment-transactions-title">
      <h2 id="payment-transactions-title">Payment transactions</h2><p>Razorpay payments are signature-verified automatically. QR / UPI payments require administrator approval.</p>
      <div className="cw-billing-table-scroll"><table className="cw-billing-table cw-billing-transactions"><thead><tr><th>Reference</th><th>Owner</th><th>Purpose</th><th>Method</th><th>Amount</th><th>Status</th><th>Date</th><th>Action</th></tr></thead><tbody>
        {transactions.map((row)=><tr key={row.id}><td className="cw-billing-reference">{row.transaction_id || row.provider_order_id || row.razorpay_order_id || "—"}</td><td><div>{row.owner?.name || row.owner_id}</div><small>{row.owner?.public_id || row.owner?.email}</small></td><td className="capitalize">{String(row.kind||"").replace(/_/g," ")}</td><td><MethodBadge provider={row.provider} /></td><td className="cw-billing-amount">{money(row.amount_paise)}</td><td><PaymentStatus status={row.status} /></td><td>{(row.created_at||"").slice(0,10)}</td><td>{row.provider === "qr_upi" && row.status === "verification_pending" ? <div className="cw-billing-table-actions"><button type="button" onClick={() => decidePayment(row,"approve")} disabled={busy} className="cw-control cw-billing-approve"><CheckCircle2 size={16}/> Approve</button><button type="button" onClick={() => decidePayment(row,"reject")} disabled={busy} className="cw-control cw-control-danger"><XCircle size={16}/> Reject</button></div> : "—"}</td></tr>)}
        {!transactions.length && <tr><td colSpan="8" className="cw-billing-empty">No payment transactions yet.</td></tr>}
      </tbody></table></div>
    </section>

    <PayoutGroups groups={groups} onSelect={setPayoutReviewer} />
    <section className="cw-billing-section cw-raised" aria-labelledby="payout-history-title"><h2 id="payout-history-title">Payout history</h2>
      <div className="cw-billing-table-scroll"><table className="cw-billing-table cw-billing-history"><thead><tr><th>Reviewer</th><th>Provider</th><th>Amount</th><th>Status</th><th>Reference</th><th>Created</th><th>Action</th></tr></thead><tbody>
        {payouts.map((p)=><tr key={p.id}><td>{p.reviewer?.name || p.reviewer_id}</td><td className="capitalize">{p.provider}</td><td className="cw-billing-amount">{money(p.amount_paise)}</td><td><PaymentStatus status={p.status} /></td><td className="cw-billing-reference">{p.transaction_id || p.utr || p.razorpay_payout_id || "—"}</td><td>{(p.created_at||"").slice(0,10)}</td><td>{p.status === "awaiting_manual_transfer" ? <button type="button" onClick={() => setMarkPaid(p)} className="cw-control cw-control-secondary">Mark paid</button> : "—"}</td></tr>)}
        {!payouts.length && <tr><td colSpan="7" className="cw-billing-empty">No payout history yet.</td></tr>}
      </tbody></table></div>
    </section>

    {payoutReviewer && <Modal title="Confirm payout" close={() => setPayoutReviewer(null)}><p>Create a payout batch for approved reviewer earnings.</p><div className="cw-billing-confirm-amount">{money(payoutReviewer.amount)}</div><button type="button" onClick={createPayout} disabled={busy} className="cw-control cw-control-primary w-full">Create payout</button></Modal>}
    {markPaid && <Modal title="Record manual payout" close={() => setMarkPaid(null)}><Field label="UTR / bank transaction reference"><input autoFocus value={utr} onChange={(e)=>setUtr(e.target.value)} className={inputClass}/></Field><button type="button" onClick={completeManual} disabled={busy} className="cw-control cw-control-primary mt-5 w-full">Confirm payment</button></Modal>}
  </div>;
}

function PayoutGroups({ groups, onSelect }) {
  return <section className="cw-billing-section cw-raised" aria-labelledby="payouts-due-title"><h2 id="payouts-due-title">Reviewer payouts due</h2><p>Only approved real earnings appear here.</p>
    <div className="cw-billing-table-scroll"><table className="cw-billing-table cw-billing-due"><thead><tr><th>Reviewer</th><th>Month</th><th>Projects</th><th>Payable</th><th>Action</th></tr></thead><tbody>
      {groups.map((g)=><tr key={`${g.reviewer_id}:${g.month}`}><td><div>{g.reviewer?.name || g.reviewer_id}</div><small>{g.reviewer?.email}</small></td><td>{g.month}</td><td>{g.items.length}</td><td className="cw-billing-amount">{money(g.amount)}</td><td><button type="button" onClick={()=>onSelect(g)} className="cw-control cw-control-primary"><Send size={16}/> Create payout</button></td></tr>)}
      {!groups.length&&<tr><td colSpan="5" className="cw-billing-empty">No approved unpaid earnings.</td></tr>}
    </tbody></table></div>
  </section>;
}
function StatusPill({active,label}) { return <span className={`cw-billing-status ${active ? "is-active" : ""}`}><span aria-hidden="true"/>{label}: {active ? "Active" : "Inactive"}</span>; }
function MethodBadge({provider}) { return <span className="cw-billing-method">{provider === "qr_upi" ? "QR / UPI" : provider === "razorpay" ? "Razorpay" : provider || "—"}</span>; }
function PaymentStatus({status}) {
  const tone = ["paid", "captured", "completed", "approved", "processed"].includes(status) ? "success" : ["failed", "rejected", "cancelled", "canceled"].includes(status) ? "danger" : ["verification_pending", "awaiting_manual_transfer", "pending", "processing", "created"].includes(status) ? "pending" : "neutral";
  return <span className={`cw-billing-payment-status is-${tone}`}>{String(status || "—").replace(/_/g, " ")}</span>;
}
function Field({label,children}) { return <label className="cw-billing-field"><span>{label}</span>{children}</label>; }
function RupeeInput({paise,onChange}) { return <input className={inputClass} type="number" min="0" step="0.01" value={Number(paise||0)/100} onChange={(e)=>onChange(Math.round(Number(e.target.value||0)*100))}/>; }
function Metric({Icon,label,value}) { return <div className="cw-billing-metric cw-raised"><span className="cw-billing-section-icon"><Icon size={20}/></span><strong>{value}</strong><span>{label}</span></div>; }
function Modal({title,close,children}) {
  return <div className="cw-billing-modal-backdrop" onClick={close}><div className="cw-dialog cw-billing-modal" role="dialog" aria-modal="true" aria-label={title} onClick={(e)=>e.stopPropagation()}><div className="cw-billing-modal-heading"><h2>{title}</h2><button type="button" onClick={close} aria-label="Close dialog" className="cw-control cw-control-ghost cw-control-icon"><X size={20}/></button></div>{children}</div></div>;
}
