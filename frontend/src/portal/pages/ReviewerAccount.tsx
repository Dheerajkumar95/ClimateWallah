import type {SignedInSession} from "@/lib/principal";
import type {Notice, PerformanceReport, ProfessionalAccount} from "@/types/portal";
import type {LucideIcon} from "lucide-react";
import type { ApiFailure } from "@/lib/api";
import EarningTerms from "@/workspace/EarningTerms";
import {AuditorCredentials} from "@/energy/AuditorOnboarding";
import React, { useCallback, useEffect, useMemo, useState } from "react";
import {
  AlertCircle, Banknote, Bell, CalendarClock, CheckCircle2, CreditCard, IndianRupee,
  Loader2, RefreshCw, ShieldCheck, WalletCards,
} from "lucide-react";
import { toast } from "sonner";
import { api, apiError } from "@/lib/api";
import { money, openRazorpayCheckout } from "@/lib/razorpay";
import { usePortalAuth } from "../PortalAuthContext";

const fieldClass = "w-full rounded-lg border border-[#E4E7EC] bg-white px-3.5 py-2.5 text-sm text-[#172033] outline-none focus:ring-2 focus:ring-[#27F580]";

export default function ReviewerAccount() {
  const { user } = usePortalAuth() as SignedInSession;
  const [account, setAccount] = useState<ProfessionalAccount | false | null>(null);

  const [notifications, setNotifications] = useState<Notice[]>([]);
  const [busy, setBusy] = useState(false);
  const [saving, setSaving] = useState(false);
  const [paymentMethods, setPaymentMethods] = useState<{razorpay_enabled?: boolean} | null>(null);
  const [onboardingAccepted, setOnboardingAccepted] = useState({ guidelines: false, declaration: false });
  const [onboardingBusy, setOnboardingBusy] = useState(false);
  const [payout, setPayout] = useState({
    account_holder_name: "", account_number: "", confirm_account_number: "", ifsc: "",
    upi_id: "", pan: "", gstin: "", gst_registered: false,
  });

  const load = useCallback(async () => {
    try {
      const [{ data }, noticeResponse] = await Promise.all([
        api.get("/reviewer/account"),
        api.get("/reviewer/notifications").catch(() => ({ data: [] })),
      ]);
      setAccount(data);
      setNotifications(noticeResponse.data || []);
      setPayout((current) => ({
        ...current,
        account_holder_name: data.payout_profile?.account_holder_name || data.profile?.name || "",
        ifsc: data.payout_profile?.ifsc || "",
        gstin: data.payout_profile?.gstin || "",
        gst_registered: !!data.payout_profile?.gst_registered,
      }));
      setPaymentMethods(null);
      if (data.profile?.reviewer_status === "approved" && data.profile?.requires_subscription) {
        try {
          const methods = await api.get("/payments/methods");
          setPaymentMethods(methods.data);
        } catch { toast.error("Payment options unavailable. Refresh to retry."); }
      }
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
      setAccount(false);
    }
  }, []);

  useEffect(() => { load(); }, [load]);

  const renew = async () => {
    setBusy(true);
    try {
      if (!paymentMethods?.razorpay_enabled) throw new Error("No payment method is currently available. Please contact Admin.");
      const { data: order } = await api.post((account as ProfessionalAccount | null)?.profile?.role==="auditor"?"/professional/auditor-order":"/reviewer/plan-order", {
        method: "razorpay", expected_paise: quote!.total_paise, expected_days: quote!.plan_days,
        expected_limit: quote!.limit, previous_order: subscription?.order_id || null,
      });
      const result = await openRazorpayCheckout(order, {
        description: `Professional plan · ${order.quote?.plan_days || 30} days`,
        prefill: { name: user?.name, email: user?.email, contact: (account as ProfessionalAccount | null)?.profile?.phone },
      });
      await api.post("/reviewer/payments/verify", result);
      toast.success("Professional plan activated successfully");
      await load();
    } catch (error) {
      const message = (error as ApiFailure).response?.data?.detail || (error as Error).message;
      if (message !== "Payment cancelled.") toast.error(apiError(message));
    } finally { setBusy(false); }
  };



  const uploadOnboardingDocument = async (documentType: string, file?: File) => {
    if (!file) return;
    setOnboardingBusy(true);
    try {
      const body = new FormData();
      body.append("document_type", documentType);
      body.append("file", file);
      await api.post("/reviewer/onboarding/documents", body);
      toast.success(`${documentType} document uploaded`);
      await load();
    } catch (error) { toast.error(apiError((error as ApiFailure).response?.data?.detail)); }
    finally { setOnboardingBusy(false); }
  };

  const submitOnboarding = async () => {
    if (!onboardingAccepted.guidelines || !onboardingAccepted.declaration) return toast.error("Accept the guidelines and declaration");
    setOnboardingBusy(true);
    try {
      await api.post("/reviewer/onboarding/submit", { guidelines_accepted: true, declaration_accepted: true });
      toast.success("Reviewer application submitted for verification");
      setOnboardingAccepted({ guidelines: false, declaration: false });
      await load();
    } catch (error) { toast.error(apiError((error as ApiFailure).response?.data?.detail)); }
    finally { setOnboardingBusy(false); }
  };

  const savePayout = async (event: React.FormEvent) => {
    event.preventDefault();
    setSaving(true);
    try {
      const { data } = await api.put("/reviewer/payout-profile", payout);
      setAccount((current) => ({ ...current, payout_profile: data }));
      setPayout((current) => ({ ...current, account_number: "", confirm_account_number: "" }));
      toast.success("Payout details saved securely");
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setSaving(false); }
  };

  if (account === null) return <div className="flex justify-center py-24"><Loader2 className="h-7 w-7 animate-spin text-[#27F580]" /></div>;
  if (account === false) return <div className="rounded-xl border border-red-200 bg-red-50 p-5 text-red-700">Unable to load reviewer account.</div>;

  const { profile, subscription, plan_quote: quote, earning_totals: totals, earnings = [], documents = [] } = account;
  const auditor=profile!.role==="auditor";
  const approved = profile?.reviewer_status === "approved";
  const statusTone = approved ? "border-[#27F580] bg-[#E9FFF2]" : profile?.reviewer_status === "rejected" ? "border-red-200 bg-red-50" : "border-amber-200 bg-amber-50";

  return (
    <div className="space-y-6" data-testid="reviewer-account">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        <div><p className="text-xs font-semibold uppercase tracking-[.16em] text-[#667085]">{auditor?"Auditor":"Reviewer"} account</p><h1 className="mt-1 text-3xl font-semibold text-[#111827]">Profile, plan & earnings</h1><p className="mt-1 text-sm text-[#667085]">{profile?.public_id ? `${profile.public_id} · ` : ""}Manage verification, recharge and payout details.</p></div>
        <button onClick={load} className="inline-flex items-center gap-2 self-start rounded-lg border border-[#E4E7EC] bg-white px-3 py-2 text-sm text-[#172033] hover:bg-[#F6F8FA]"><RefreshCw className="h-4 w-4" /> Refresh</button>
      </div>

      {account.portfolio&&<section className="rounded-2xl border bg-white p-5 text-emerald-950">
        <h2 className="font-semibold">My portfolio</h2>
        <p className="mb-4 text-sm text-slate-600">Current assignments and outcomes · {account.portfolio.total} projects</p>
        <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
          {[["Active",account.portfolio.active],["Awaiting changes",account.portfolio.returned],
            [auditor?"Reviews issued":"Sent for final review",account.portfolio.completed],
            ["Completion rate",account.portfolio.completion===null?"—":account.portfolio.completion+"%"]].map(([k,v])=>
              <div key={k} className="rounded-xl bg-emerald-50 p-3"><div className="text-2xl font-semibold">{v}</div>{k}</div>)}
        </div>
        <Performance report={account.portfolio} auditor={auditor}/>
        {!auditor&&<p className="mt-3 text-sm">Final decisions · {account.portfolio.finalized} approved · {account.portfolio.rejected} rejected</p>}
      </section>}
      <section className={`rounded-2xl border p-5 ${statusTone}`}>
        <div className="flex items-start gap-3">
          {approved ? <CheckCircle2 className="mt-0.5 h-6 w-6 text-[#172033]" /> : <ShieldCheck className="mt-0.5 h-6 w-6 text-amber-700" />}
          <div><div className="font-semibold text-[#172033]">Profile: {reviewerStatusLabel(profile?.reviewer_status)}</div><p className="mt-1 text-sm text-[#667085]">{approved ? (profile.complimentary ? "Admin verification complete." : "Admin verification complete. Keep your plan active to receive new assignments.") : "Your application is with the admin team. You can sign in and track its status here."}</p>{profile?.reviewer_admin_comment && <p className="mt-2 rounded-lg bg-white/80 p-3 text-sm text-[#172033]"><strong>Admin comment:</strong> {profile.reviewer_admin_comment}</p>}</div>
        </div>
      </section>

      <div className="grid grid-cols-1 gap-4 md:grid-cols-3 xl:grid-cols-5">
        <Metric Icon={IndianRupee} label="Pending approval" value={money(totals?.pending_paise || 0)} />
        <Metric Icon={Banknote} label="In transfer" value={money(totals?.processing_paise || 0)} />
        <Metric Icon={IndianRupee} label="Available earnings" value={money(totals?.available_paise)} />
        <Metric Icon={Banknote} label="Paid earnings" value={money(totals?.paid_paise)} />
        <Metric Icon={CheckCircle2} label="Earning records" value={totals?.projects_completed || 0} />
      </div>

      <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
        <section className="rounded-2xl border border-[#E4E7EC] bg-white p-5 shadow-sm">
          <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
            <h2 className="flex items-center gap-2 font-semibold"><CreditCard size={19}/>{auditor ? "Auditor" : "Reviewer"} plan</h2>
            {!profile!.complimentary && <PlanBadge status={subscription?.status}/>}
          </div>
          {profile!.complimentary ? <p className="rounded-xl bg-emerald-50 p-4">Complimentary access · No payment required</p> :
            <div className="rounded-2xl bg-slate-50 p-4 text-sm">
              {subscription?.active ? <>
                <strong>{subscription.days_remaining} days remaining</strong>
                <p>Active until {formatDate(subscription.ends_at)}. Renewing adds time after this date.</p>
              </> : <p>{subscription?.ends_at ? "Expired on "+formatDate(subscription.ends_at)+". " : ""}Activate a plan to receive new assignments. Your current work and earnings remain available.</p>}
            </div>}
          {account.limits_enabled && <div className="my-4 space-y-2 text-sm">
            <div className="flex flex-wrap justify-between gap-2"><span>Monthly assignments</span><strong>{account.usage} / {account.limit || "Unlimited"}</strong></div>
            {account.limit! > 0 && <progress aria-label="Monthly assignment usage" className="h-2 w-full accent-emerald-700" max={account.limit} value={Math.min(account.usage!,account.limit!)}/>}
            <p className="text-xs text-slate-600">{account.period} · UTC calendar month. Renewing does not reset usage.</p>
            {account.limit! > 0 && account.usage! >= account.limit! && <p className="text-amber-800">Monthly limit reached. New projects can be assigned next month.</p>}
          </div>}
          {!profile!.complimentary && !approved && <div className="mb-4 rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-800">Plan purchase becomes available after admin approval.</div>}
          {!profile!.complimentary && quote && <div className="divide-y divide-[#E4E7EC] rounded-xl border border-[#E4E7EC] px-4 text-sm"><PriceRow label={`Plan (${quote.plan_days} days)`} value={money(quote.subtotal_paise)} /><PriceRow label={`GST (${quote.gst_rate}%)`} value={money(quote.gst_paise)} /><PriceRow label="Total payable" value={money(quote.total_paise)} strong /></div>}
          {approved && profile.requires_subscription && paymentMethods && <p className="mt-4 text-sm">{paymentMethods.razorpay_enabled ? "One-time Razorpay payment · Manual renewal" : "Razorpay is unavailable. Contact support."}</p>}
          {approved && profile?.requires_subscription && <button onClick={renew} disabled={busy||!quote||!paymentMethods?.razorpay_enabled} className="mt-4 inline-flex w-full items-center justify-center gap-2 rounded-lg bg-[#27F580] px-4 py-3 font-semibold text-[#172033] hover:bg-[#20DB72] disabled:opacity-60">{busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <CalendarClock className="h-4 w-4" />} {subscription?.active ? "Extend plan" : "Activate plan"}</button>}
        </section>

        {auditor?<AuditorCredentials/>:        <section className="rounded-2xl border border-[#E4E7EC] bg-white p-5 shadow-sm">
          <h2 className="flex items-center gap-2 font-semibold text-[#111827]"><ShieldCheck className="h-5 w-5 text-[#7C5CFC]" /> Verification documents</h2>
          <div className="mt-4 space-y-2">{documents.length ? documents.map((document) => <div key={document.id} className="flex items-center justify-between rounded-xl border border-[#E4E7EC] px-4 py-3"><div><div className="text-sm font-medium capitalize text-[#172033]">{document.document_type}</div><div className="max-w-[230px] truncate text-xs text-[#667085]">{document.original_name}</div></div><span className="rounded-full bg-amber-50 px-2.5 py-1 text-xs font-semibold capitalize text-amber-700">{document.status || "pending"}</span></div>) : <p className="rounded-xl border border-dashed border-[#E4E7EC] p-6 text-center text-sm text-[#667085]">No documents uploaded.</p>}</div>
          {["pending_documents", "changes_requested"].includes(profile?.reviewer_status!) && <div className="mt-5 rounded-xl border border-[#E4E7EC] bg-[#F6F8FA] p-4"><p className="text-sm font-semibold text-[#172033]">Continue reviewer onboarding</p><p className="mt-1 text-xs text-[#667085]">Upload only missing/corrected files. Existing uploaded files are kept.</p><div className="mt-3 grid grid-cols-1 gap-3 sm:grid-cols-2"><label className="cursor-pointer rounded-lg border border-dashed border-[#98A2B3] bg-white px-3 py-3 text-center text-sm font-medium text-[#172033]">Upload / replace Identity<input type="file" accept=".pdf,.png,.jpg,.jpeg,.webp" className="hidden" disabled={onboardingBusy} onChange={(e) => uploadOnboardingDocument("identity", e.target.files?.[0])} /></label><label className="cursor-pointer rounded-lg border border-dashed border-[#98A2B3] bg-white px-3 py-3 text-center text-sm font-medium text-[#172033]">Upload / replace Qualification<input type="file" accept=".pdf,.png,.jpg,.jpeg,.webp" className="hidden" disabled={onboardingBusy} onChange={(e) => uploadOnboardingDocument("qualification", e.target.files?.[0])} /></label></div><label className="mt-4 flex items-start gap-2 text-xs text-[#172033]"><input type="checkbox" className="mt-0.5 accent-[#27F580]" checked={onboardingAccepted.guidelines} onChange={(e) => setOnboardingAccepted({ ...onboardingAccepted, guidelines: e.target.checked })} /> I have read and accept the reviewer guidelines.</label><label className="mt-2 flex items-start gap-2 text-xs text-[#172033]"><input type="checkbox" className="mt-0.5 accent-[#27F580]" checked={onboardingAccepted.declaration} onChange={(e) => setOnboardingAccepted({ ...onboardingAccepted, declaration: e.target.checked })} /> I confirm that my submitted information and documents are accurate.</label><button type="button" onClick={submitOnboarding} disabled={onboardingBusy} className="mt-4 inline-flex w-full items-center justify-center gap-2 rounded-lg bg-[#27F580] px-4 py-2.5 text-sm font-semibold text-[#172033] hover:bg-[#20DB72] disabled:opacity-60">{onboardingBusy && <Loader2 className="h-4 w-4 animate-spin" />} Submit / resubmit application</button></div>}
        </section>}
      </div>

      <form onSubmit={savePayout} className="rounded-2xl border border-[#E4E7EC] bg-white p-5 shadow-sm">
        <div className="mb-5"><h2 className="flex items-center gap-2 font-semibold text-[#111827]"><WalletCards className="h-5 w-5 text-[#27F580]" /> Payout account</h2><p className="mt-1 text-sm text-[#667085]">Your sensitive bank details are encrypted. Enter either bank details or a UPI ID.</p></div>
        {account.payout_profile?.updated_at && <div className="mb-4 rounded-xl bg-[#F6F8FA] p-3 text-sm text-[#667085]">Saved account: {account.payout_profile.bank_last4 ? `•••• ${account.payout_profile.bank_last4}` : account.payout_profile.upi_masked || "configured"} · {account.payout_profile.verified ? "Verified" : "Pending admin verification"}</div>}
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
          <Field label="Account holder name"><input required className={fieldClass} value={payout.account_holder_name} onChange={(e) => setPayout({ ...payout, account_holder_name: e.target.value })} /></Field>
          <Field label="Bank account number"><input className={fieldClass} value={payout.account_number} onChange={(e) => setPayout({ ...payout, account_number: e.target.value })} /></Field>
          <Field label="Confirm account number"><input className={fieldClass} value={payout.confirm_account_number} onChange={(e) => setPayout({ ...payout, confirm_account_number: e.target.value })} /></Field>
          <Field label="IFSC"><input className={fieldClass} value={payout.ifsc} onChange={(e) => setPayout({ ...payout, ifsc: e.target.value.toUpperCase() })} /></Field>
          <Field label="UPI ID (bank alternative)"><input className={fieldClass} value={payout.upi_id} onChange={(e) => setPayout({ ...payout, upi_id: e.target.value })} placeholder="name@bank" /></Field>
          <Field label="PAN"><input className={fieldClass} value={payout.pan} onChange={(e) => setPayout({ ...payout, pan: e.target.value.toUpperCase() })} /></Field>
          <Field label="GSTIN"><input className={fieldClass} value={payout.gstin} onChange={(e) => setPayout({ ...payout, gstin: e.target.value.toUpperCase() })} disabled={!payout.gst_registered} /></Field>
        </div>
        <label className="mt-4 flex items-center gap-2 text-sm text-[#172033]"><input type="checkbox" checked={payout.gst_registered} onChange={(e) => setPayout({ ...payout, gst_registered: e.target.checked })} className="h-4 w-4 accent-[#27F580]" /> I am GST registered (18% GST is added to eligible earnings only when this is enabled).</label>
        <button disabled={saving} className="mt-5 inline-flex items-center gap-2 rounded-lg bg-[#172033] px-5 py-2.5 text-sm font-semibold text-white hover:bg-[#111827] disabled:opacity-60">{saving && <Loader2 className="h-4 w-4 animate-spin" />} Save payout details</button>
      </form>

      <section className="rounded-2xl border border-[#E4E7EC] bg-white p-5 shadow-sm">
        <h2 className="font-semibold text-[#111827]">Earnings ledger</h2>
        <EarningTerms/>
        <div className="mt-4 overflow-x-auto" tabIndex={0} role="region" aria-label="Earnings"><table className="w-full min-w-[680px] text-left text-sm"><thead><tr className="border-b border-[#E4E7EC] text-xs uppercase tracking-wide text-[#667085]"><th className="py-3">Project</th><th>Completed</th><th>Base</th><th>GST</th><th>Total</th><th>Status</th></tr></thead><tbody>{earnings.map((item) => <tr key={item.id} className="border-b border-[#E4E7EC] last:border-0"><td className="py-3 font-medium text-[#172033]">{item.project_name || item.project_id}</td><td className="text-[#667085]">{formatDate(item.created_at)}</td><td>{money(item.base_paise)}</td><td>{money(item.gst_paise)}</td><td className="font-semibold">{money(item.gross_paise || item.base_paise)}</td><td><span className="capitalize text-[#667085]">{item.status}</span></td></tr>)}{!earnings.length && <tr><td colSpan={6} className="py-10 text-center text-[#667085]">Earnings appear after Admin finalizes your completed projects.</td></tr>}</tbody></table></div>
      </section>

      <section className="rounded-2xl border bg-white p-5 shadow-sm">
        <h2 className="font-semibold">Payout history</h2>
        {!account.payouts?.length && <p className="mt-3 text-sm text-slate-500">No transfers yet.</p>}
        {account.payouts?.map(p => <div key={p.id} className="flex flex-wrap justify-between gap-3 border-b py-3 text-sm">
          <div>{formatDate(p.paid_at || p.created_at)}<p className="break-all text-slate-500">{p.utr || p.id}</p></div>
          <div className="text-right">{money(p.amount_paise)}<p className="capitalize">{p.status!.replace(/_/g, " ")}</p></div>
        </div>)}
      </section>

      {!!notifications.length && <section className="rounded-2xl border border-[#E4E7EC] bg-white p-5 shadow-sm"><h2 className="flex items-center gap-2 font-semibold text-[#111827]"><Bell className="h-5 w-5 text-[#F59E0B]" /> Notifications</h2><div className="mt-4 space-y-2">{notifications.slice(0, 8).map((notice) => <div key={notice.id} className="flex items-start gap-3 rounded-xl bg-[#F6F8FA] p-3"><AlertCircle className="mt-0.5 h-4 w-4 shrink-0 text-[#3B82F6]" /><div><div className="text-sm font-medium text-[#172033]">{notice.title}</div><div className="text-xs text-[#667085]">{notice.message}</div></div></div>)}</div></section>}
    </div>
  );
}

function Field({ label, children }: {label: string; children: React.ReactNode}) { return <label className="block"><span className="mb-1.5 block text-sm font-medium text-[#172033]">{label}</span>{children}</label>; }
function Metric({ Icon, label, value }: {Icon: LucideIcon; label: string; value: React.ReactNode}) { return <div className="rounded-2xl border border-[#E4E7EC] bg-white p-5 shadow-sm"><span className="mb-4 flex h-10 w-10 items-center justify-center rounded-xl bg-[#E9FFF2]"><Icon className="h-5 w-5 text-[#172033]" /></span><div className="text-2xl font-semibold text-[#111827]">{value}</div><div className="mt-1 text-sm text-[#667085]">{label}</div></div>; }
function PlanBadge({ status }: {status?: string}) { const active = status === "active"; return <span className={`rounded-full px-3 py-1 text-xs font-semibold capitalize ${active ? "bg-[#E9FFF2] text-[#172033]" : status === "expired" ? "bg-red-50 text-red-700" : "bg-amber-50 text-amber-700"}`}>{(status || "not started").replace(/_/g, " ")}</span>; }
function PriceRow({ label, value, strong }: {label: string; value: string; strong?: boolean}) { return <div className={`flex justify-between py-3 ${strong ? "font-semibold text-[#111827]" : "text-[#667085]"}`}><span>{label}</span><span>{value}</span></div>; }
function formatDate(value?: string) { if (!value) return "—"; const date = new Date(value); return Number.isNaN(date.getTime()) ? value : date.toLocaleDateString("en-IN"); }

function reviewerStatusLabel(status?: string) { return ({ pending_documents: "Pending Documents", pending_review: "Under Review", changes_requested: "Changes Requested", approved: "Approved", rejected: "Rejected", suspended: "Suspended" } as Record<string, string>)[status!] || "Pending"; }

function Performance({report:r,auditor}: {report: PerformanceReport; auditor: boolean}){
  if(!r.months?.length)return null;
  const peak=Math.max(1,...r.months.map(m=>m.count));
  const current=r.months.at(-1), previous=r.months.at(-2);
  const values=[
    ["Median turnaround",r.timed?r.median_hours+" h":"—",r.timed+" dated reviews"],
    ...(auditor?[
      ["Information requests resolved",r.requests?r.resolved+" / "+r.requests:"—","Requests you raised"]
    ]:[
      ["On-time handoffs",r.dated?r.on_time+" / "+r.dated:"—",r.overdue+" active past due"],
      ["Mean score adjustment",r.compared?r.mean_change+" pts":"—",r.compared+" final decisions"]
    ])
  ];
  return <div className="mt-5 grid gap-5 border-t pt-4 lg:grid-cols-2">
    <div>
      <h3 className="font-semibold">Review performance</h3>
      {values.map(([k,v,hint])=><div key={k} className="flex items-center justify-between gap-3 border-b py-2">
        <div className="text-sm">{k}<small className="block text-slate-500">{hint}</small></div><strong>{v}</strong>
      </div>)}
    </div>
    <div className="rounded-xl bg-slate-50 p-4">
      <h3 className="font-semibold">Completed reviews</h3>
      <p className="text-xs text-slate-600">{current!.count} this month so far · {previous!.count} last month</p>
      <ol className="mt-3 flex items-end gap-2">
        {r.months.map(m=><li key={m.month} className="min-w-0 flex-1 text-center text-xs" aria-label={m.month+" · "+m.count}>
          {m.count}<div className="mx-auto my-1 w-3/4 rounded-t bg-emerald-700" style={{height:Math.max(1,68*m.count/peak)}}/>
          {new Date(m.month+"-01T12:00:00Z").toLocaleDateString("en-IN",{month:"short",timeZone:"UTC"})}
        </li>)}
      </ol>
      <p className="mt-3 text-xs text-slate-600">Calendar months in India. Missing dates are excluded from time metrics.</p>
    </div>
  </div>;
}
