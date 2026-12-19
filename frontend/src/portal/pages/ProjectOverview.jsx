import AwardPanel from "./AwardPanel";
import Room from "@/portal/pages/Room";
import { DeleteDraft, ProjectTools } from "./ProjectTools";
import React, { useCallback, useEffect, useState } from "react";
import { useParams, useNavigate, Link } from "react-router-dom";
import { Loader2, Lock, Check, CircleDot, ShieldCheck, Send, Award, AlertCircle, ArrowRight, Clock, Download, CreditCard } from "lucide-react";
import { toast } from "sonner";
import { API, api } from "@/lib/api";
import { money, openRazorpayCheckout } from "@/lib/razorpay";
import QrPaymentDialog from "@/components/payment/QrPaymentDialog";
import { apiError } from "../PortalAuthContext";
import { PageHeader, Card, StatusBadge, BandBadge, ProgressBar } from "./ui";

const STATE_ICON = { complete: Check, current: CircleDot, unlocked: CircleDot, locked: Lock };

export default function ProjectOverview() {
  const { id } = useParams();
  const navigate = useNavigate();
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
  useEffect(() => { load(); }, [load]);

  if (d === null) return <div className="flex justify-center py-20"><Loader2 className="h-6 w-6 animate-spin text-natural-green" /></div>;
  if (d === false) return <Card className="text-center py-12"><p className="text-charcoal/60">Project not found.</p><Link to="/portal/projects" className="text-deep-forest-green hover:underline text-sm mt-3 inline-block">← Back</Link></Card>;

  const { project, score, sections, timeline, editable } = d;
  const currentSection = sections.find((s) => s.state === "current") || sections.find((s) => s.state !== "complete") || sections[0];
  const allComplete = sections.length > 0 && sections.every((s) => s.state === "complete");
  const doneCount = sections.filter((s) => s.state === "complete").length;
  const gotoSection = (slug) => navigate(`/portal/projects/${id}/assessment/${slug}`);

  const performSubmit = async () => {
    setSubmitting(true);
    try { const { data } = await api.post(`/client/projects/${id}/submit`); toast.success(`Submitted for review (v${data.version})`); load(); }
    catch (e) { toast.error(apiError(e.response?.data?.detail)); } finally { setSubmitting(false); }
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
    <div data-testid="project-overview">
      <PageHeader title={project.name} subtitle={`${project.certification_type || "IGBC"} · ${project.project_type} · ${project.occupancy_type}-occupied`} action={<div className="flex items-center gap-2"><StatusBadge status={project.status} />
        {project.status === "draft" && d.review_payment?.status !== "paid" && <DeleteDraft project={project} />}
        {!editable && project.status !== "draft" && <Lock aria-label="Assessment locked" size={18} />}</div>} />
      <Room key={id} pid={id}/>
      {project.status==="certified" && project.certification_type==="IGBC" && <AwardPanel pid={id}/>}
      <ProjectTools key={project.id} data={d} />
      {!!d.missing_evidence?.length && <details className="cw-room"><summary>{d.evidence_stage} · {d.missing_evidence.length} evidence gaps</summary><ul>{d.missing_evidence.map((v,i)=><li key={i}>{v}</li>)}</ul></details>}

      {d.complimentary && <p className="mb-4 text-sm">Complimentary review · No submission fee</p>}
      {d.review_payment?.status === "paid" && (
        <div className="mb-5 inline-flex items-center gap-2 rounded-full border border-blue-200 bg-blue-50 px-3 py-1.5 text-xs font-semibold text-blue-700" data-testid="review-payment-status">
          <CreditCard className="h-3.5 w-3.5" /> Paid{d.review_payment?.transaction_id ? ` · ${d.review_payment.transaction_id}` : ""}
        </div>
      )}

      {d.review_payment?.status === "demo_waived" && <div className="mb-5 text-xs text-charcoal/60">Demonstration review · No payment collected</div>}
      <div className="rounded-xl bg-warm-beige/60 border border-border px-4 py-2.5 text-xs text-charcoal/70 flex items-center gap-2 mb-5">
        <ShieldCheck className="h-4 w-4 text-natural-green" /> ClimateWallah internal assessment · Official certification is issued separately.
      </div>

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
        <div className="grid grid-cols-1 lg:grid-cols-[1fr_320px] gap-6">
          <div className="space-y-6">
            {/* Score summary */}
            <Card>
              <div className="flex items-end justify-between mb-2">
                <div><div className="text-xs text-charcoal/55">Claimed score</div><div className="text-3xl font-semibold text-deep-forest-green" data-testid="overview-score">{score.claimed_total}<span className="text-base text-charcoal/50">/{score.total_max}</span></div></div>
                <BandBadge band={score.band} />
              </div>
              <ProgressBar value={score.claimed_total} max={score.total_max} />
              <div className="mt-3 text-xs text-charcoal/55">{doneCount} of {sections.length} sections completed</div>
            </Card>

            {/* Sequential stepper */}
            <div>
              <h2 className="text-lg font-medium text-charcoal mb-3">Certification sections</h2>
              <div className="space-y-2">
                {sections.map((s, i) => {
                  const Icon = STATE_ICON[s.state] || CircleDot;
                  const clickable = s.state !== "locked";
                  return (
                    <button key={s.id} disabled={!clickable} onClick={() => clickable && gotoSection(s.slug)} data-testid={`overview-section-${s.slug}`}
                      className={`w-full flex items-center justify-between rounded-xl border px-4 py-3.5 text-left transition-colors ${clickable ? "bg-white hover:border-turquoise" : "bg-off-white opacity-60 cursor-not-allowed"} ${s.state === "current" ? "border-turquoise ring-1 ring-turquoise/40" : "border-border"}`}>
                      <div className="flex items-center gap-3">
                        <span className={`h-8 w-8 rounded-full flex items-center justify-center text-xs font-semibold ${s.state === "complete" ? "bg-natural-green text-deep-forest-green" : s.state === "current" ? "bg-turquoise text-deep-forest-green" : s.state === "locked" ? "bg-warm-beige text-charcoal/40" : "bg-deep-forest-green/10 text-deep-forest-green"}`}>
                          <Icon className="h-4 w-4" />
                        </span>
                        <div>
                          <div className="text-sm font-medium text-charcoal">{i + 1}. {s.name}</div>
                          <div className="text-xs text-charcoal/50">{s.state === "locked" ? "Locked — complete previous section" : s.state === "complete" ? "Completed" : `${s.required_remaining} mandatory item(s) remaining`}</div>
                        </div>
                      </div>
                      <div className="flex items-center gap-3 text-xs text-charcoal/60">
                        <span>{score.categories?.[s.id] || 0}/{s.max_points}</span>
                        {clickable && <ArrowRight className="h-4 w-4 text-charcoal/30" />}
                      </div>
                    </button>
                  );
                })}
              </div>

              {editable && (
                <div className="mt-5 flex flex-wrap gap-3">
                  <button onClick={() => gotoSection(currentSection.slug)} data-testid="overview-continue-btn"
                    className="inline-flex items-center gap-2 rounded-lg bg-deep-forest-green text-off-white px-5 py-2.5 text-sm font-medium hover:bg-[#20DB72] transition-colors">
                    {doneCount === 0 ? "Start assessment" : "Continue assessment"} <ArrowRight className="h-4 w-4" />
                  </button>
                  {allComplete && (
                    <button onClick={prepareSubmit} disabled={submitting || !!d.missing_evidence?.length} data-testid="overview-submit-btn"
                      className="inline-flex items-center gap-2 rounded-lg bg-turquoise text-deep-forest-green px-5 py-2.5 text-sm font-semibold hover:brightness-95 transition-all">
                      {submitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Send className="h-4 w-4" />} Submit for review
                    </button>
                  )}
                </div>
              )}
            </div>
          </div>

          {/* Timeline */}
          <div>
            <Card>
              <h3 className="text-sm font-medium text-charcoal mb-3 flex items-center gap-2"><Clock className="h-4 w-4 text-natural-green" /> Progress timeline</h3>
              <ol className="space-y-3" data-testid="project-timeline">
                {(timeline || []).slice().reverse().map((t, i) => (
                  <li key={i} className="flex gap-3">
                    <span className="mt-1 h-2 w-2 rounded-full bg-turquoise shrink-0" />
                    <div>
                      <div className="text-sm text-charcoal">{t.event}</div>
                      <div className="text-xs text-charcoal/45">{new Date(t.at).toLocaleString("en-IN")} · {t.actor}</div>
                      {t.note && <div className="text-xs text-charcoal/55 mt-0.5">{t.note}</div>}
                    </div>
                  </li>
                ))}
              </ol>
            </Card>
          </div>
        </div>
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
