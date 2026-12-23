import DraftWork from "@/workspace/DraftWork";
import AwardPanel from "./AwardPanel";
import Room from "@/portal/pages/Room";
import { DeleteDraft } from "./ProjectTools";
import React, { useCallback, useEffect, useState } from "react";
import { useParams, useNavigate, Link } from "react-router-dom";
import { MapPin, Droplets, Zap, Layers, Wind, Leaf, Loader2, Lock, CircleDot, Send, Award, AlertCircle, ArrowRight, Clock, Download, CreditCard } from "lucide-react";
import { toast } from "sonner";
import { API, api } from "@/lib/api";
import { money, openRazorpayCheckout } from "@/lib/razorpay";
import QrPaymentDialog from "@/components/payment/QrPaymentDialog";
import { apiError } from "../PortalAuthContext";
import { PageHeader, Card, StatusBadge, BandBadge, ProgressBar } from "./ui";

const sectionIcons = [MapPin, Droplets, Zap, Layers, Wind, Leaf];

export default function ProjectOverview() {
  const { id } = useParams();
  const navigate = useNavigate();
  const [historyLimit, setHistoryLimit] = useState(5);
  const [d, setD] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const [quote, setQuote] = useState(null);
  const [quoteOpen, setQuoteOpen] = useState(false);
  const [paymentMethods, setPaymentMethods] = useState(null);
  const [paymentMethod, setPaymentMethod] = useState("razorpay");
  const [qrOrder, setQrOrder] = useState(null);

  const load = useCallback(
    () => api.get(`/client/projects/${id}/assessment`).then(({ data }) => setD(data)).catch(() => setD(false)),
    [id],
  );
  useEffect(() => { setHistoryLimit(5); load(); }, [load]);

  if (d === null) return <div className="flex justify-center py-20"><Loader2 className="h-6 w-6 animate-spin text-natural-green" /></div>;
  if (d === false) return <Card className="text-center py-12"><p className="text-charcoal/60">Project not found.</p><Link to="/portal/projects" className="text-deep-forest-green hover:underline text-sm mt-3 inline-block">← Back</Link></Card>;

  const { project, score, sections, timeline, editable } = d;
  const currentSection = sections.find(s => s.state === "current") || sections.find(s => !["complete","locked"].includes(s.state)) || sections.find(s => s.state === "complete");
  const allComplete = sections.length > 0 && sections.every((s) => s.state === "complete");
  const doneCount = sections.filter((s) => s.state === "complete").length;
  const gotoSection = (slug) => navigate(`/portal/projects/${id}/assessment/${slug}`);

  const performSubmit = async () => {
    setSubmitting(true);
    try { const { data } = await api.post(`/client/projects/${id}/submit`); toast.success(`Submitted for review (v${data.version})`); load(); }
    catch (e) { toast.error(apiError(e)); } finally { setSubmitting(false); }
  };

  const prepareSubmit = async () => {
    if (d.complimentary || ["paid", "demo_waived"].includes(d.review_payment?.status)) return performSubmit();
    setSubmitting(true);
    try {
      const [{ data }, methodsResponse] = await Promise.all([api.get(`/client/projects/${id}/review-quote`), api.get("/payments/methods")]);
      const methods = methodsResponse.data || {};
      if (!methods.razorpay_enabled && !methods.qr_enabled) throw new Error("No payment method is currently available. Please contact Admin.");
      setQuote(data); setPaymentMethods(methods); setPaymentMethod(methods.razorpay_enabled ? "razorpay" : "qr"); setQuoteOpen(true);
    } catch (error) { toast.error(apiError(error.response?.data?.detail || error.message)); }
    finally { setSubmitting(false); }
  };

  const payAndSubmit = async () => {
    setSubmitting(true);
    try {
      const { data: order } = await api.post(`/client/projects/${id}/payment-order`, { method: paymentMethod });
      if (paymentMethod === "qr") { setQuoteOpen(false); setQrOrder(order); return; }
      const result = await openRazorpayCheckout(order, { description: `${project.certification_type || "Certification"} project review`, prefill: {} });
      await api.post("/payments/verify", result);
      await api.post(`/client/projects/${id}/submit`);
      toast.success("Payment verified and project submitted for review");
      setQuoteOpen(false); await load();
    } catch (error) {
      const message = error.response?.data?.detail || error.message;
      if (message !== "Payment cancelled.") toast.error(apiError(message));
    } finally { setSubmitting(false); }
  };

  const submitQrPayment = async (utr) => {
    if (!qrOrder) return;
    setSubmitting(true);
    try {
      await api.post("/payments/qr-submit", { internal_id: qrOrder.internal_id, utr });
      toast.success("Payment submitted for Admin verification");
      setQrOrder(null);
      await load();
    } catch (error) { toast.error(apiError(error.response?.data?.detail || error.message)); }
    finally { setSubmitting(false); }
  };


  return (
    <div className="cert-overview" data-testid="project-overview">
      <PageHeader title={project.name} subtitle={`${project.certification_type || "IGBC"} · ${project.project_type} · ${project.occupancy_type}-occupied`} action={<div className="flex items-center gap-2"><StatusBadge status={project.status} />
        {project.status === "draft" && !project.reviewer_id && d.review_payment?.status !== "paid" && <DeleteDraft project={project} />}
        {!editable && project.status !== "draft" && <Lock aria-label="Assessment locked" size={18} />}</div>} />
      {!d.under_configuration && <section className="studio-score">
        <div className="studio-ring" style={{"--progress": 100*score.claimed_total/(score.total_max||1)+"%"}}>
          <strong data-testid="overview-score">{score.claimed_total}<small>/{score.total_max}</small></strong>
        </div>
        <div><b>Claimed score</b><div><BandBadge band={score.band}/></div></div>
        <div className="studio-progress"><div className="cert-stage"><span>{d.evidence_stage || "Assessment"}</span><b>{doneCount} of {sections.length} sections complete</b></div>
          <ProgressBar value={doneCount} max={sections.length || 1}/></div>
      </section>}
      {!d.under_configuration && <DraftWork key={"draft"+id} project={project} role="client" reload={load}/>}
      <Room key={id} pid={id} overview={d} onUpdate={load}/>
      {project.status==="certified" && project.certification_type==="IGBC" && <AwardPanel pid={id}/>}

      {d.complimentary && <p className="mb-4 text-sm">Complimentary review · No submission fee</p>}
      {d.review_payment?.status === "paid" && (
        <div className="mb-5 inline-flex items-center gap-2 rounded-full border border-blue-200 bg-blue-50 px-3 py-1.5 text-xs font-semibold text-blue-700" data-testid="review-payment-status">
          <CreditCard className="h-3.5 w-3.5" /> Paid{d.review_payment?.transaction_id ? ` · ${d.review_payment.transaction_id}` : ""}
        </div>
      )}

      {d.review_payment?.status === "demo_waived" && <div className="mb-5 text-xs text-charcoal/60">Demonstration review · No payment collected</div>}

      {d.reviewer_comment && (
        <div className="mb-5 rounded-xl bg-amber-50 border border-amber-200 text-amber-800 px-4 py-3 text-sm" data-testid="changes-banner">
          <div className="font-medium mb-0.5">Reviewer requested changes</div>
          <div className="text-amber-700/90">{d.reviewer_comment}</div>
        </div>
      )}
      {d.official_record && (
        <div className={`mb-5 rounded-xl px-4 py-4 ${d.official_record.decision === "certified" ? "bg-turquoise/10 border border-turquoise/40" : "bg-red-50 border border-red-200"}`} data-testid="final-banner">
          <div className="flex items-center gap-2">
            {d.official_record.decision === "certified" ? <Award className="h-5 w-5 text-deep-forest-green" /> : <AlertCircle className="h-5 w-5 text-red-500" />}
            <span className="font-medium text-charcoal">{d.official_record.decision === "certified" ? `Internal assessment approved · ${d.official_record.band}` : "Internal assessment declined"}</span>
          </div>
          <div className="text-sm text-charcoal/70 mt-1.5">Final score <strong>{d.official_record.final_total}/{d.official_record.total_max}</strong>{d.official_record.certificate_number && <> · Internal reference <strong>{d.official_record.certificate_number}</strong></>}</div>
          {d.official_record.decision === "certified" &&
            <div className="mt-3 text-sm">
              <a className="inline-flex items-center gap-2 font-semibold underline" href={API+`/client/projects/${id}/handoff`} target="_blank" rel="noopener noreferrer">
                <Download size={16}/> Download submission package (ZIP)
              </a>
              <p>Includes private site details and current evidence. Check files before manual submission to the rating authority.</p>
            </div>}
          {d.official_record.decision === "certified" && (d.official_record.certificate_pdf_url || d.official_record.docket_pdf_url || d.official_record.review_report_pdf_url) && (
            <div className="flex flex-wrap gap-2.5 mt-3">
              {d.official_record.certificate_pdf_url && (
                <a href={d.official_record.certificate_pdf_url} target="_blank" rel="noreferrer" data-testid="download-certificate" className="inline-flex items-center gap-1.5 rounded-lg bg-natural-green text-deep-forest-green px-4 py-2 text-sm font-semibold hover:bg-deep-forest-green hover:text-off-white transition-colors"><Download className="h-4 w-4" /> Internal assessment (PDF)</a>
              )}
              {d.official_record.docket_pdf_url && (
                <a href={d.official_record.docket_pdf_url} target="_blank" rel="noreferrer" data-testid="download-docket" className="inline-flex items-center gap-1.5 rounded-lg border border-deep-forest-green/40 text-deep-forest-green px-4 py-2 text-sm font-medium hover:bg-deep-forest-green/5 transition-colors"><Download className="h-4 w-4" /> Assessment docket</a>
              )}
              {d.official_record.review_report_pdf_url && (
                <a href={d.official_record.review_report_pdf_url} target="_blank" rel="noreferrer" data-testid="download-review-report" className="inline-flex items-center gap-1.5 rounded-lg border border-deep-forest-green/40 text-deep-forest-green px-4 py-2 text-sm font-medium hover:bg-deep-forest-green/5 transition-colors"><Download className="h-4 w-4" /> Professional review report</a>
              )}
            </div>
          )}
        </div>
      )}

      {d.under_configuration ? (
        <Card className="text-center py-12"><AlertCircle className="h-8 w-8 text-amber-500 mx-auto mb-3" /><p className="text-charcoal font-medium">Checklist under configuration</p><p className="text-sm text-charcoal/60 mt-1">The checklist for {project.project_type} projects is being finalised.</p></Card>
      ) : (
        <section aria-labelledby="certification-heading">
          <h2 id="certification-heading" className="text-lg font-semibold text-charcoal mb-3">Certification sections</h2>
          <div className="studio-project-grid">
          <div className="cert-section-list">
            {/* Sequential stepper */}
            <div>
              <div className="studio-tiles">
                {sections.map((s,i)=>{
                  const Icon=sectionIcons[i] || CircleDot;
                  const locked=s.state==="locked";
                  const states=(s.review_keys||[]).map(k=>d.decisions?.[k]?.status||"Pending");
                  const summary=Object.entries(states.reduce((acc,k)=>({...acc,[k]:(acc[k]||0)+1}),{})).map(([k,n])=>n+" "+k).join(" · ");
                  const changes=states.filter(state=>state==="Changes requested").length;
                  const label=locked?"Locked":changes?"Changes requested":s.state==="complete"?"Completed":
                    s.required_remaining ? s.required_remaining+" mandatory remaining" : "In progress";
                  const pts=score.categories?.[s.id] || 0;
                  return <button key={s.id} data-state={locked?"locked":changes?"correction":s.state} disabled={locked} onClick={()=>gotoSection(s.slug)}
                    data-testid={`overview-section-${s.slug}`} aria-current={s.state==="current"?"step":undefined}>
                    <span className="studio-flex"><i><Icon size={19}/></i><strong>{pts}<small> / {s.max_points}</small></strong></span>
                    <b>{s.name}</b>
                    {!editable&&summary&&<small className="cert-decisions">{summary}</small>}
                    <span className="studio-flex"><small className="cert-state">{label}</small>
                      {locked?<Lock size={14}/>:<ArrowRight size={16}/>}</span>
                    <ProgressBar value={pts} max={s.max_points}/>
                  </button>;
                })}
              </div>
              {editable&&<details className="cert-ready" id="cert-readiness">
                <summary><span>Submission readiness</span>
                  <small>{allComplete&&!d.missing_evidence?.length?"Ready for review":
                    [!allComplete && (sections.length-doneCount)+" sections remaining", !!d.missing_evidence?.length && d.missing_evidence.length+" missing evidence items"].filter(Boolean).join(" · ")}</small>
                </summary>
                {sections.filter(s=>s.state!=="complete").map(s=><p key={s.id}>{s.name} · {s.state==="locked"?"Locked":s.required_remaining?s.required_remaining+" mandatory remaining":"In progress"}</p>)}
                <ul>{d.missing_evidence?.map((v,i)=><li key={i}>{v}</li>)}</ul>
                {allComplete&&!d.missing_evidence?.length&&<p>All sections and required evidence are complete.</p>}
              </details>}
              {editable && (
                <div className="cert-actions">
                  <button disabled={!currentSection || submitting} onClick={() => gotoSection(currentSection.slug)} data-testid="overview-continue-btn"
                    className="inline-flex items-center gap-2 rounded-lg bg-deep-forest-green text-off-white px-5 py-2.5 text-sm font-medium hover:bg-[#20DB72] transition-colors">
                    {doneCount === 0 ? "Start assessment" : "Continue assessment"} <ArrowRight className="h-4 w-4" />
                  </button>
                  {allComplete && !(project.expert_request && !project.reviewer_id) && (
                    <button aria-describedby="cert-readiness" onClick={prepareSubmit} disabled={submitting || !!d.missing_evidence?.length} data-testid="overview-submit-btn"
                      className="inline-flex items-center gap-2 rounded-lg bg-turquoise text-deep-forest-green px-5 py-2.5 text-sm font-semibold hover:brightness-95 transition-all">
                      {submitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Send className="h-4 w-4" />} Submit for review
                    </button>
                  )}
                </div>
              )}
            </div>
          </div>

          <aside className="cw-project-history" aria-label="Progress timeline">
            <Card>
              <h3 className="text-sm font-medium text-charcoal mb-3 flex items-center gap-2"><Clock className="h-4 w-4 text-natural-green" /> Progress timeline</h3>
              {!timeline?.length && <p className="text-sm text-slate-600">No updates yet.</p>}
              <ol data-testid="project-timeline">
                {(timeline || []).slice(-historyLimit).reverse().map((t, i) => (
                  <li key={i} className="flex gap-3" aria-current={i===0?"step":undefined}>
                    <span className="cw-event-marker" aria-hidden="true"/>
                    <div>
                      <div className="text-sm text-charcoal">{t.event}</div>
                      <div className="cw-event-meta">{t.at && <time dateTime={t.at}>{new Date(t.at).toLocaleString("en-IN",{day:"numeric",month:"short",year:"numeric",hour:"numeric",minute:"2-digit"})}</time>}{t.actor && <span>{t.actor}</span>}</div>
                      {t.note && <div className="text-xs text-charcoal/55 mt-0.5">{t.note}</div>}
                    </div>
                  </li>
                ))}
              </ol>
              {timeline?.length>historyLimit && <button type="button" className="cert-older" onClick={()=>setHistoryLimit(n=>n+10)}>
                Show {Math.min(10,timeline.length-historyLimit)} more
              </button>}
            </Card>
          </aside>
          </div>
        </section>
      )}
      {qrOrder && <QrPaymentDialog order={qrOrder} busy={submitting} onCancel={() => setQrOrder(null)} onSubmit={submitQrPayment} />}
      {quoteOpen && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center bg-black/55 p-4" onClick={() => !submitting && setQuoteOpen(false)}>
          <div className="w-full max-w-lg rounded-2xl bg-white p-6 shadow-2xl" onClick={(event) => event.stopPropagation()}>
            <div className="mb-5"><p className="text-xs font-semibold uppercase tracking-[.14em] text-[#667085]">Final submission</p><h2 className="mt-1 text-2xl font-semibold text-[#111827]">Review fee</h2><p className="mt-1 text-sm text-[#667085]">Calculated securely from certification type × project area.</p></div>
            {quote?.custom_quote ? (
              <div className="rounded-xl border border-amber-200 bg-amber-50 p-5 text-sm text-amber-800"><div className="font-semibold">Custom quotation required</div><p className="mt-1">{quote.message}</p><p className="mt-2">Project area: {Number(quote.area_sqft || 0).toLocaleString("en-IN")} sq ft</p></div>
            ) : (
              <div className="divide-y divide-[#E4E7EC] rounded-xl border border-[#E4E7EC] px-4 text-sm"><FeeRow label={`${quote?.certification_type} · ${quote?.tier_label}`} value={money(quote?.subtotal_paise)} /><FeeRow label={`GST (${quote?.gst_rate}%)`} value={money(quote?.gst_paise)} /><FeeRow label="Total payable" value={money(quote?.total_paise)} strong /><div className="py-3 text-xs text-[#667085]">Payment is processed only through an Admin-enabled production payment method.</div><div className="py-3 text-xs text-[#667085]">Area used: {Number(quote?.area_sqft || 0).toLocaleString("en-IN")} sq ft</div></div>
            )}
            {!quote?.custom_quote && paymentMethods && <div className="mt-5"><div className="mb-2 text-sm font-medium text-[#172033]">Choose payment method</div><div className="grid grid-cols-2 gap-3">{paymentMethods.razorpay_enabled && <button type="button" onClick={() => setPaymentMethod("razorpay")} className={`rounded-xl border px-4 py-3 text-sm font-semibold ${paymentMethod === "razorpay" ? "border-[#27F580] bg-[#E9FFF2] text-[#172033]" : "border-[#E4E7EC] text-[#667085]"}`}>Razorpay</button>}{paymentMethods.qr_enabled && <button type="button" onClick={() => setPaymentMethod("qr")} className={`rounded-xl border px-4 py-3 text-sm font-semibold ${paymentMethod === "qr" ? "border-[#27F580] bg-[#E9FFF2] text-[#172033]" : "border-[#E4E7EC] text-[#667085]"}`}>QR / UPI</button>}</div></div>}
            <div className="mt-5 flex gap-3"><button onClick={() => setQuoteOpen(false)} disabled={submitting} className="flex-1 rounded-lg border border-[#E4E7EC] px-4 py-3 text-sm font-semibold text-[#172033]">Cancel</button>{!quote?.custom_quote && <button onClick={payAndSubmit} disabled={submitting} className="flex flex-1 items-center justify-center gap-2 rounded-lg bg-[#27F580] px-4 py-3 text-sm font-semibold text-[#172033] hover:bg-[#20DB72] disabled:opacity-60">{submitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Send className="h-4 w-4" />} {paymentMethod === "qr" ? "Continue to QR" : "Pay & submit"}</button>}</div>
          </div>
        </div>
      )}
    </div>
  );
}

function FeeRow({ label, value, strong }) { return <div className={`flex items-center justify-between py-3 ${strong ? "font-semibold text-[#111827]" : "text-[#667085]"}`}><span>{label}</span><span>{value}</span></div>; }
