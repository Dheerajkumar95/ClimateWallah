import ReviewDesk from "./ReviewDesk";
import Room from "@/portal/pages/Room";
import React, { useCallback, useEffect, useMemo, useState } from "react";
import { useParams, Link } from "react-router-dom";
import { Loader2, ShieldCheck, ChevronLeft, Save, Send, MessageSquareWarning, Download } from "lucide-react";
import { toast } from "sonner";
import { api } from "@/lib/api";
import { apiError } from "../PortalAuthContext";
import { PageHeader, Card, StatusBadge, BandBadge, ProgressBar, inpCls } from "./ui";
const EDITABLE = ["assigned", "submitted", "under_review"];

function bandFor(total, thresholds) {
  const t = thresholds?.find((x) => total >= x.min && total <= x.max);
  return t ? t.band : "Uncertified";
}

export default function ReviewerProject() {
  const { id } = useParams();
  const [p, setP] = useState(null);
  const [recs, setRecs] = useState({});
  const [chatRequest, requestChat] = useState(0);
  const [comment, setComment] = useState("");
  const [busy, setBusy] = useState(false);

  const load = useCallback(async (changed) => {
    const { data } = await api.get(`/reviewer/projects/${id}`);
    setP(data);
    const existing = data.reviewer_recommendations || {};
    // seed from client responses if reviewer hasn't started
    const edited = new Set((data.score_history || []).filter(h => h.kind === "Reviewer update").map(h => h.criterion));
    const seed = {};
    (data.template?.categories || []).forEach((c) => c.criteria.forEach((cr) => {
      const r = existing[cr.id] || (edited.has(cr.id) ? {} : data.responses?.[cr.id]) || {};
      seed[cr.id] = {feedback:r.feedback || "", ...(cr.mandatory ? {met: !!r.met} : {recommended_points:r.recommended_points ?? r.claimed_points ?? 0})};
    }));
    if (changed) {
      setRecs(old => ({...old, [changed]: seed[changed]}));
      return;
    }
    setRecs(seed);
    setComment(data.reviewer_comment || "");
  }, [id]);

  useEffect(() => { load().catch(() => setP(false)); }, [load]);

  const editable = p && EDITABLE.includes(p.status);
  const tpl = p?.template;

  const recScore = useMemo(() => {
    if (!tpl || tpl.under_configuration) return { total: 0, max: 0, band: "Pending" };
    let total = 0;
    for (const c of tpl.categories) {
      let sum = 0;
      for (const cr of c.criteria) {
        if (cr.mandatory) continue;
        sum += Math.max(0, Math.min(Number(recs[cr.id]?.recommended_points || 0), cr.max_points));
      }
      total += Math.min(sum, c.max_points);
    }
    total = Math.min(total, tpl.total_max);
    return { total, max: tpl.total_max, band: bandFor(total, tpl.thresholds) };
  }, [recs, tpl]);

  const setRec = (critId, patch) => setRecs((r) => ({ ...r, [critId]: { ...(r[critId] || {}), ...patch } }));

  const reviewEvidence = async (criterionId, fileId, status) => {
    setBusy(true);
    try {
      await api.put(`/reviewer/projects/${id}/recommendations`, { recommendations: recs, reviewer_comment: comment });
      await api.post(`/reviewer/projects/${id}/evidence/${fileId}/review`, { criterion_id: criterionId, status });
      toast.success(`Evidence ${status}`);
      await load();
    } catch (e) { toast.error(apiError(e.response?.data?.detail)); } finally { setBusy(false); }
  };

  const saveRecs = async () => {
    setBusy(true);
    try { await api.put(`/reviewer/projects/${id}/recommendations`, { recommendations: recs, reviewer_comment: comment }); toast.success("Recommendation saved"); await load(); }
    catch (e) { toast.error(apiError(e.response?.data?.detail)); } finally { setBusy(false); }
  };
  const requestChanges = async () => {
    if (!comment.trim() || comment.split("\n").some(line=>line.trimEnd().endsWith(" —"))) { toast.error("Add a comment describing the changes required."); return; }
    setBusy(true);
    try {
      await api.put(`/reviewer/projects/${id}/recommendations`, { recommendations: recs, reviewer_comment: comment });
      await api.post(`/reviewer/projects/${id}/request-changes`, { comment }); toast.success("Changes requested — sent back to client"); await load(); }
    catch (e) { toast.error(apiError(e.response?.data?.detail)); } finally { setBusy(false); }
  };
  const forward = async () => {
    setBusy(true);
    try { await api.put(`/reviewer/projects/${id}/recommendations`, { recommendations: recs, reviewer_comment: comment });
      await api.post(`/reviewer/projects/${id}/forward`, { comment }); toast.success("Forwarded to admin for final decision"); await load(); }
    catch (e) { toast.error(apiError(e.response?.data?.detail)); } finally { setBusy(false); }
  };

  if (p === null) return <div className="flex justify-center py-20"><Loader2 className="h-6 w-6 animate-spin text-natural-green" /></div>;
  if (p === false) return <Card className="text-center py-12"><p className="text-charcoal/60">Assignment not found.</p></Card>;

  return (
    <div data-testid="reviewer-project">
      <Link to="/reviewer/assignments" className="inline-flex items-center gap-1 text-sm text-charcoal/60 hover:text-natural-green mb-3"><ChevronLeft className="h-4 w-4" /> Back to assignments</Link>
      <PageHeader title={p.name} subtitle={`${p.project_type} · ${p.occupancy_type}-occupied · ${p.client?.name || ""}`} action={
        <div className="flex flex-wrap items-center gap-2">
          <StatusBadge status={p.status} />
          <button type="button" className="rounded-xl bg-white border px-4 py-2 text-sm" onClick={()=>requestChat(n=>n+1)}>Chat</button>
          <button type="button" className="studio-primary" onClick={()=>document.getElementById("review-summary")?.scrollIntoView({block:"start"})}>Review summary</button>
        </div>
      } />
      <Room key={id} pid={id} chatRequest={chatRequest}/>
      {editable && !p.assisted && <p className="my-3 rounded-xl bg-slate-50 p-3 text-sm">
        To edit claims, ask the client to enable reviewer assistance in Project collaboration → Access. Refresh after permission is granted.
      </p>}


      <div className="rounded-xl bg-warm-beige/60 border border-border px-4 py-2.5 text-xs text-charcoal/70 flex items-center gap-2 mb-5">
        <ShieldCheck className="h-4 w-4 text-natural-green" /> Your recommendation goes to the administrator for internal review. The rating authority issues official certification.
      </div>

      {!editable && (
        <div className="mb-5 rounded-xl bg-blue-50 border border-blue-200 text-blue-800 px-4 py-3 text-sm">This project is {p.status.replace(/_/g, " ")} and is read-only for review.</div>
      )}

      {p.official_record?.review_report_pdf_url && (
        <div className="mb-5 flex flex-col gap-2 rounded-xl border border-border bg-white p-4 sm:flex-row sm:items-center sm:justify-between">
          <div><div className="text-sm font-semibold text-charcoal">Professional review report</div><div className="text-xs text-charcoal/55">Final report generated from your scorecard, evidence review and administrator decision.</div></div>
          <a href={p.official_record.review_report_pdf_url} target="_blank" rel="noreferrer" className="inline-flex items-center justify-center gap-2 rounded-lg bg-deep-forest-green px-4 py-2 text-sm font-medium text-off-white"><Download className="h-4 w-4" /> Download report</a>
        </div>
      )}

      <ReviewDesk key={"desk-"+id} p={p} editable={editable} busy={busy} recs={recs} setRec={setRec}
        reviewEvidence={reviewEvidence}
        onSaved={key=>{setBusy(true);load(key).catch(()=>{setP(false);toast.error("Saved. Refresh to reload the project.");}).finally(()=>setBusy(false));}}
        onAsk={(item,feedback)=>{
          const prefix=item.code+" · "+item.name+" — ";
          setComment(prev=>prev.includes(prefix)?prev:[prev,prefix+(feedback||"")].filter(Boolean).join("\n"));
          document.getElementById("review-note")?.focus();
        }}/>
      <div id="review-summary" style={{scrollMarginTop:90}} className="studio-summary">
        <div className="space-y-4">
          <h2>Review summary</h2>
          <Card>
            <label className="text-sm font-medium text-charcoal/80 flex items-center gap-1.5 mb-2"><MessageSquareWarning className="h-4 w-4 text-natural-green" /> Reviewer comment</label>
            <textarea id="review-note" rows={3} disabled={!editable} className={inpCls + " resize-y"} value={comment} onChange={(e) => setComment(e.target.value)} placeholder="Notes for the client / admin…" data-testid="review-comment" />
          </Card>
        </div>

        <div className="studio-totals">
          <Card>
            <div className="text-xs text-charcoal/55 mb-1">Client claimed</div>
            <div className="flex items-end justify-between mb-1">
              <div className="text-2xl font-semibold text-charcoal/70">{p.score?.claimed_total || 0}<span className="text-sm text-charcoal/40">/{p.score?.total_max}</span></div>
              <BandBadge band={p.score?.band} />
            </div>
            <div className="h-px bg-border my-3" />
            <div className="text-xs text-charcoal/55 mb-1">Your recommendation</div>
            <div className="flex items-end justify-between mb-2">
              <div className="text-3xl font-semibold text-deep-forest-green" data-testid="rec-total">{recScore.total}<span className="text-base text-charcoal/50">/{recScore.max}</span></div>
              <BandBadge band={recScore.band} />
            </div>
            <ProgressBar value={recScore.total} max={recScore.max} />
          </Card>

          {editable && (
            <Card className="space-y-2">
              <button onClick={saveRecs} disabled={busy} data-testid="review-save-btn" className="w-full inline-flex items-center justify-center gap-2 rounded-lg border border-border px-4 py-2.5 text-sm font-medium text-charcoal/80 hover:bg-warm-beige transition-colors">{busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <Save className="h-4 w-4" />} Save recommendation</button>
              <button onClick={requestChanges} disabled={busy} data-testid="review-request-btn" className="w-full inline-flex items-center justify-center gap-2 rounded-lg bg-amber-500 text-white px-4 py-2.5 text-sm font-medium hover:bg-amber-600 transition-colors"><MessageSquareWarning className="h-4 w-4" /> Request changes</button>
              <button onClick={forward} disabled={busy} data-testid="review-forward-btn" className="w-full inline-flex items-center justify-center gap-2 rounded-lg bg-deep-forest-green text-off-white px-4 py-2.5 text-sm font-medium hover:bg-[#20DB72] transition-colors"><Send className="h-4 w-4" /> Forward to admin</button>
            </Card>
          )}
        </div>
      </div>
    </div>
  );
}
