import type {AdminProject, AdminProjectDetail, AssignmentForm, CertificateForm} from "@/types/admin";
import type {Answer, Answers, Reviewer, Transfer} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import {Handover,AssignmentHistory} from "@/workspace/Handover";
import {SearchField} from "@/theme/Controls";
import PortfolioInsights from "@/workspace/PortfolioInsights";
import AwardPanel from "@/portal/pages/AwardPanel";
import Room from "@/portal/pages/Room";
import React, { useEffect, useState } from "react";
import { Download, Eye, Gavel, Loader2, X } from "lucide-react";
import { toast } from "sonner";
import { useSearchParams } from "react-router-dom";
import { Btn, Field, TextInput } from "@/admin/components/ui";
import { api, apiError } from "@/lib/api";
import { Empty, InfoItem, ModalShell, Spin, Table } from "./PortalUi";

export default function PortalProjects() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [status, filterStatus] = useState("");
  const [search, find] = useState("");
  const [rows, setRows] = useState<AdminProject[] | null>(null);
  const [reviewers, setReviewers] = useState<Reviewer[]>([]);
  const [reviewId, setReviewId] = useState<string | null>(null);
  const [assignId, setAssignId] = useState<string | null>(null);
  const [detailId, setDetailId] = useState(searchParams.get("project") || null);
  useEffect(() => { setDetailId(searchParams.get("project") || null); }, [searchParams]);
  const closeDetail = () => { setDetailId(null); if (searchParams.has("project")) { const next = new URLSearchParams(searchParams); next.delete("project"); setSearchParams(next, { replace: true }); } };

  const load = () => {
    api.get("/admin/portal/certification-projects")
      .then(({ data }) => setRows(data))
      .catch(() => {toast.error("Unable to load projects");setRows([]);});
  };

  const loadReviewers = () => {
    api.get("/admin/portal/certification-projects/assignment/options")
      .then(({ data }) => setReviewers(data))
      .catch(() => setReviewers([]));
  };

  useEffect(() => {
    load();
    loadReviewers();
  }, []);

  const [onlyExperts,filterExperts]=useState(false);
  if (rows === null) return <Spin />;
  const pendingExpert=(p: AdminProject)=>p.status==="draft" && p.expert_requested && !p.reviewer_id;
  const visible=rows.filter(p=>(!onlyExperts || pendingExpert(p)) && (!status||p.status===status)&&[p.name,p.client?.name,p.reviewer?.name].some(s=>String(s||"").toLowerCase().includes(search.trim().toLowerCase())));

  return (
    <div>
      <header className="studio-hero"><div><small>ADMIN · BUILDING CERTIFICATION</small><h1>Project assignments</h1>
        <p>{rows.filter(p=>!p.reviewer && (p.status==="submitted" || (p.status==="draft" && p.draft_authorized))).length} awaiting assignment · {rows.filter(p=>p.status==="forwarded").length} ready for final review</p></div>
        <strong>{rows.length} projects</strong></header>
      <details className="studio-tools"><summary>Portfolio insights</summary><PortfolioInsights/></details>
      <div className="studio-filter cw-filter-row">
        <button type="button" className="rounded-full border px-3 py-2 text-sm aria-pressed:bg-emerald-100" aria-pressed={onlyExperts} onClick={()=>{filterExperts(!onlyExperts);filterStatus("");find("");}}>Expert requests · {rows.filter(pendingExpert).length}</button>
        <SearchField aria-label="Filter projects" placeholder="Find project, client or reviewer" value={search} onChange={e=>find(e.target.value)}/>
        <select aria-label="Project status" value={status} onChange={e=>filterStatus(e.target.value)}>
          <option value="">All statuses</option>
          {[...new Set(rows.map(p=>p.status).filter(Boolean))].map(s=><option key={s} value={s}>{s.replace(/_/g," ")}</option>)}
        </select><span>{visible.length} results</span>
      </div>
      <Table head={["Project", "Client", "Type", "Claimed", "Status", "Reviewer", "Actions"]} testid="cert-projects-table">
        {visible.length === 0 ? <Empty text={rows.length?"No projects match these filters.":"No certification projects yet."} /> : visible.map((project) => (
          <tr key={project.id} data-testid={`cert-project-row-${project.id}`}>
            <td className="px-4 py-3 font-medium text-[#172033]">{project.name}</td>
            <td className="px-4 py-3 text-[#667085]">{project.client?.name || "—"}</td>
            <td className="px-4 py-3 text-[#667085]">{project.project_type}</td>
            <td className="px-4 py-3 text-[#172033]">{project.under_configuration ? "—" : `${project.claimed_total}/${project.total_max}`}</td>
            <td className="px-4 py-3 capitalize text-[#667085]">{(project.status || "").replace(/_/g, " ")}</td>
            <td className="px-4 py-3">
              {project.reviewer && <div className="mb-1 text-[#172033]">{project.reviewer.name}</div>}
              {project.status==="draft" && <small className="block">{project.expert_requested && "Expert · "}{project.draft_stage || "Client authorization required"}</small>}
              {(project.status==="draft" && project.draft_authorized && !project.under_configuration) || ["submitted", "changes_requested", "assigned", "under_review"].includes(project.status) ? (
                <button
                  type="button"
                  onClick={() => setAssignId(project.id)}
                  data-testid={`assign-open-${project.id}`}
                  className="inline-flex items-center gap-1.5 rounded-lg border border-[#27F580] px-3 py-1.5 text-xs font-semibold text-[#172033] hover:bg-[#E9FFF2]"
                >
                  {project.reviewer ? "Reassign" : "Assign reviewer"}
                </button>
              ) : (!project.reviewer && <span className="text-[#667085]">—</span>)}
            </td>
            <td className="px-4 py-3">
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={() => setDetailId(project.id)}
                  data-testid={`project-view-${project.id}`}
                  className="inline-flex items-center gap-1.5 rounded-lg border border-[#E4E7EC] bg-white px-3 py-1.5 text-xs font-semibold text-[#172033] hover:border-[#27F580] hover:bg-[#E9FFF2]"
                >
                  <Eye className="h-3.5 w-3.5" /> View
                </button>
                {(project.status === "forwarded" || project.status === "certified" || project.status === "rejected") && !project.under_configuration && (
                  <button
                    type="button"
                    onClick={() => setReviewId(project.id)}
                    data-testid={`review-open-${project.id}`}
                    className="inline-flex items-center gap-1.5 rounded-lg bg-[#172033] px-3 py-1.5 text-xs font-medium text-white hover:bg-[#111827]"
                  >
                    <Gavel className="h-3.5 w-3.5" /> {project.status === "forwarded" ? "Review & Certify" : "View decision"}
                  </button>
                )}
              </div>
            </td>
          </tr>
        ))}
      </Table>

      {reviewId && (
        <FinalizeModal
          projectId={reviewId}
          onClose={() => setReviewId(null)}
          onDone={() => {
            setReviewId(null);
            load();
          }}
        />
      )}
      {assignId && (
        <AssignModal
          projectId={assignId}
          reviewers={reviewers}
          onClose={() => setAssignId(null)}
          onDone={() => {
            setAssignId(null);
            load();
            loadReviewers();
          }}
        />
      )}
      {detailId && <ProjectDetailModal projectId={detailId} onClose={closeDetail} />}
    </div>
  );
}

function ProjectDetailModal({ projectId, onClose }: {projectId: string; onClose: () => void}) {
  const [detail, setDetail] = useState<AdminProjectDetail | null>(null);

  useEffect(() => {
    api.get<AdminProjectDetail>(`/admin/portal/certification-projects/${projectId}`)
      .then(({ data }) => setDetail(data))
      .catch((error) => {
        toast.error(apiError(error.response?.data?.detail));
        onClose();
      });
  }, [projectId, onClose]);

  return (
    <ModalShell title="Project Details" subtitle={detail?.name} onClose={onClose}>
      {!detail ? <Spin /> : (
        <div className="space-y-6">
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
            <InfoItem label="Project type" value={detail.project_type} />
            <InfoItem label="Occupancy" value={detail.occupancy_type} />
            <InfoItem label="Status" value={(detail.status || "").replace(/_/g, " ")} />
            <InfoItem label="Claimed score" value={`${detail.claimed_score?.claimed_total || 0}/${detail.claimed_score?.total_max || 0}`} />
            <InfoItem label="Client" value={detail.client?.name} />
            <InfoItem label="Client email" value={detail.client?.email} />
            <InfoItem label="Client phone" value={detail.client?.phone} />
            {detail.expert_request && <InfoItem label="Expert assistance" value={detail.expert_request.note || "Full draft preparation"}/>}
            <InfoItem label="Reviewer" value={detail.reviewer?.name} />
          </div>

          <div>
            <AssignmentHistory entries={detail.assignment_history}/>
            <h3 className="mb-3 font-semibold text-[#111827]">Building information</h3>
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
              {Object.entries(detail.building_info || {}).map(([key, value]) => (
                <InfoItem key={key} label={key.replace(/_/g, " ")} value={typeof value === "object" ? JSON.stringify(value) : value} />
              ))}
              {Object.entries(detail.location || {}).map(([key, value]) => (
                <InfoItem key={`location-${key}`} label={`Location ${key.replace(/_/g, " ")}`} value={typeof value === "object" ? JSON.stringify(value) : value} />
              ))}
            </div>
          </div>

          <div>
            <h3 className="mb-3 font-semibold text-[#111827]">Section progress</h3>
            <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
              {(detail.template?.categories || []).map((category) => (
                <div key={category.id} className="flex items-center justify-between rounded-xl border border-[#E4E7EC] bg-[#F6F8FA] px-4 py-3">
                  <span className="text-sm font-medium text-[#172033]">{category.name}</span>
                  <span className="rounded-full bg-white px-3 py-1 text-xs font-semibold text-[#172033]">
                    {detail.claimed_score?.categories?.[category.id] || 0}/{category.max_points}
                  </span>
                </div>
              ))}
            </div>
          </div>

          <Room key={projectId} pid={projectId} status={detail.status}/>
          {detail.status==="certified" && detail.certification_type==="IGBC" && <AwardPanel admin pid={projectId}/>}
          {!!detail.timeline?.length && (
            <div>
              <h3 className="mb-3 font-semibold text-[#111827]">Activity timeline</h3>
              <div className="space-y-2">
                {detail.timeline.slice().reverse().map((event, index) => (
                  <div key={`${event.at}-${index}`} className="rounded-xl border border-[#E4E7EC] px-4 py-3 text-sm">
                    <div className="font-medium text-[#172033]">{event.event}</div>
                    <div className="mt-1 text-xs text-[#667085]">{event.actor} · {event.at ? new Date(event.at).toLocaleString("en-IN") : ""}</div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>
      )}
    </ModalShell>
  );
}

function AssignModal({ projectId, reviewers, onClose, onDone }: {projectId: string; reviewers: Reviewer[]; onClose: () => void; onDone: () => void}) {
  const [detail, setDetail] = useState<AdminProjectDetail | false | null>(null);
  const [search,setSearch] = useState("");
  const [transfer,setTransfer] = useState<Transfer>({});
  const [selectedReviewer, setSelectedReviewer] = useState<string | null>(null);
  const [meta, setMeta] = useState<AssignmentForm>({ due_date: "", priority: "normal", instructions: "" });
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.get<AdminProjectDetail>(`/admin/portal/certification-projects/${projectId}`)
      .then(({ data }) => {
        setDetail(data);
        setSelectedReviewer(null);
        if (data.assignment) {
          setMeta({
            due_date: data.assignment.due_date || "",
            priority: data.assignment.priority || "normal",
            instructions: "",
          });
        }
      })
      .catch(() => setDetail(false));
  }, [projectId]);

  const assign = async () => {
    if (!selectedReviewer) {
      toast.error("Select a reviewer");
      return;
    }
    setBusy(true);
    try {
      const result = await api.post("/admin/portal/assign", {
        previous_id:(detail as AdminProjectDetail).reviewer_id || null,
        assignment_version:(detail as AdminProjectDetail).assignment_version || 0,
        ...transfer,
        project_id: projectId,
        reviewer_id: selectedReviewer,
        ...meta,
      });
      if (result.data.notifications_sent===false) toast.warning("Assigned. Some notifications could not be delivered.");
      else toast.success((detail as AdminProjectDetail).reviewer_id ? "Reviewer reassigned" : "Reviewer assigned");
      onDone();
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally {
      setBusy(false);
    }
  };

  const remove = async () => {
    setBusy(true);
    try {
      await api.post(`/admin/portal/projects/${projectId}/unassign?assignment_version=${(detail as AdminProjectDetail).assignment_version || 0}`);
      toast.success("Reviewer removed");
      onDone();
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4" onClick={onClose}>
      <div className="flex max-h-[90vh] w-full max-w-2xl flex-col rounded-2xl bg-white" onClick={(event) => event.stopPropagation()} data-testid="assign-modal">
        <div className="flex items-center justify-between border-b border-[#E4E7EC] px-6 py-4">
          <h2 className="text-lg font-medium text-[#172033]">{(detail as AdminProjectDetail | null)?.reviewer_id ? "Reassign reviewer" : "Assign reviewer"}</h2>
          <button type="button" onClick={onClose} aria-label="Close"><X className="h-5 w-5 text-[#667085]" /></button>
        </div>

        {detail === null ? <div className="p-10"><Spin /></div> : detail === false ? (
          <div className="p-10 text-center text-[#667085]">Project not found.</div>
        ) : (
          <div className="space-y-5 overflow-y-auto p-6">
            {detail.expert_request && <p className="rounded-xl bg-emerald-50 p-3 break-words">Expert assistance · {detail.expert_request.note || "Full draft preparation"}</p>}
            {detail.status==="draft" && <p>Client authorized draft editing. Submission requires separate permission.</p>}
            <input type="search" className="w-full rounded-xl border p-3" placeholder="Search by name or specialisation" aria-label="Find reviewer" value={search} onChange={e=>setSearch(e.target.value)}/>
            <div className="max-h-[38vh] space-y-2 overflow-y-auto pr-1">
              {reviewers.length === 0 && <p className="text-sm text-[#667085]">No reviewers yet — create one first.</p>}
              {reviewers.filter(r=>!!r.is_demo===!!detail.is_demo && (!detail.is_demo || detail.demo_batch_id===r.demo_batch_id) && [r.name,r.specialisation].join(" ").toLowerCase().includes(search.trim().toLowerCase())).map((reviewer) => {
                const typeMatches = !reviewer.project_types?.length || reviewer.project_types.includes(detail.project_type);
                return (
                  <button
                    key={reviewer.id}
                    aria-pressed={selectedReviewer===reviewer.id}
                    disabled={!reviewer.available||detail.reviewer_id===reviewer.id}
                    type="button"
                    onClick={() => {setSelectedReviewer(reviewer.id);setTransfer({...transfer,confirmed:false});}}
                    data-testid={`assign-reviewer-${reviewer.id}`}
                    className={`w-full rounded-xl border p-3 text-left transition-colors ${selectedReviewer === reviewer.id ? "border-[#27F580] bg-[#E9FFF2]" : "border-[#E4E7EC] hover:border-[#27F580]"}`}
                  >
                    <div className="flex items-center justify-between gap-3">
                      <div>
                        <div className="text-sm font-medium text-[#172033]">
                          <span className="studio-select" aria-hidden="true">{selectedReviewer===reviewer.id?"✓":""}</span> {reviewer.name} {detail.reviewer_id === reviewer.id && <span className="text-xs text-[#667085]">· current</span>}
                        </div>
                        <div className="text-xs text-[#667085]">{reviewer.specialisation || "General"} · {(reviewer.project_types || []).join(", ") || "all types"}</div>
                      </div>
                      <div className="text-right text-xs">
                        <div className={reviewer.available ? "text-[#172033]" : "text-amber-700"}>{reviewer.active_assignments}/{reviewer.max_workload} active</div>
                        {!reviewer.available&&<div>{reviewer.eligibility_reason||"Workload full"}</div>}
                        {!typeMatches && <div className="text-amber-700">type mismatch</div>}
                      </div>
                    </div>
                  </button>
                );
              })}
            </div>

            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              <Field label="Due date"><TextInput type="date" value={meta.due_date} onChange={(value) => setMeta({ ...meta, due_date: value })} data-testid="assign-due" /></Field>
              <Field label="Priority">
                <select className="w-full rounded-lg border border-[#E4E7EC] bg-white px-3.5 py-2.5 text-sm" value={meta.priority} onChange={(event) => setMeta({ ...meta, priority: event.target.value })} data-testid="assign-priority">
                  {["low", "normal", "high", "urgent"].map((priority) => <option key={priority} value={priority}>{priority}</option>)}
                </select>
              </Field>
              <div className="sm:col-span-2">
                <Field label="Handover instructions (optional)"><TextInput value={meta.instructions} onChange={(value) => setMeta({ ...meta, instructions: value })} data-testid="assign-instructions" /></Field>
              </div>
            </div>

            {detail.reviewer_id && <Handover from={detail.reviewer?.name || detail.reviewer_id}
              to={reviewers.find(r=>r.id===selectedReviewer)?.name} value={transfer} change={setTransfer}
              expert={detail.status==="draft" && !!detail.expert_request}/>}
            <div className="flex flex-wrap gap-2">
              {selectedReviewer && <p>Selected · {reviewers.find(r=>r.id===selectedReviewer)?.name}</p>}
              <Btn onClick={assign} disabled={busy || !selectedReviewer || (!!detail.reviewer_id && !transfer.confirmed)} data-testid="assign-confirm-btn">
                {busy && <Loader2 className="h-4 w-4 animate-spin" />} {detail.reviewer_id ? "Reassign" : "Assign"}
              </Btn>
              {detail.reviewer_id && detail.status!=="draft" && (
                <button type="button" onClick={remove} disabled={busy} data-testid="assign-remove-btn" className="rounded-lg border border-red-300 px-4 py-2.5 text-sm font-medium text-red-600 hover:bg-red-50">
                  Remove assignment
                </button>
              )}
            </div>

            <AssignmentHistory entries={detail.assignment_history}/>
          </div>
        )}
      </div>
    </div>
  );
}

function FinalizeModal({ projectId, onClose, onDone }: {projectId: string; onClose: () => void; onDone: () => void}) {
  const [detail, setDetail] = useState<AdminProjectDetail | false | null>(null);
  const [finalResponses, setFinalResponses] = useState<Answers>({});
  const [decision, setDecision] = useState("certified");
  const [certificate, setCertificate] = useState<CertificateForm>({ number: "", issued_date: "", valid_until: "", notes: "" });
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.get<AdminProjectDetail>(`/admin/portal/certification-projects/${projectId}`)
      .then(({ data }) => {
        setDetail(data);
        const recommendations = data.reviewer_recommendations || {};
        const initial: Answers = {};
        (data.template?.categories || []).forEach((category) => category.criteria.forEach((criterion) => {
          const source = (data.final_responses || {})[criterion.id]
            || recommendations[criterion.id]
            || (data.responses || {})[criterion.id]
            || {};
          initial[criterion.id] = criterion.mandatory
            ? { met: !!source.met }
            : { final_points: source.final_points ?? source.recommended_points ?? source.claimed_points ?? 0 };
        }));
        setFinalResponses(initial);
        if (data.official_record) {
          setDecision(data.official_record.decision || "certified");
          setCertificate({
            number: data.official_record.certificate_number || "",
            issued_date: data.official_record.issued_date || "",
            valid_until: data.official_record.valid_until || "",
            notes: data.official_record.notes || "",
          });
        }
      })
      .catch(() => setDetail(false));
  }, [projectId]);

  const template = (detail as AdminProjectDetail | null)?.template;
  const completed = (detail && (detail.status === "certified" || detail.status === "rejected")) as boolean;

  const finalTotal = React.useMemo(() => {
    if (!template) return 0;
    let total = 0;
    template.categories?.forEach((category) => {
      let categoryTotal = 0;
      category.criteria.forEach((criterion) => {
        if (!criterion.mandatory) {
          categoryTotal += Math.max(0, Math.min(Number(finalResponses[criterion.id]?.final_points || 0), criterion.max_points));
        }
      });
      total += Math.min(categoryTotal, category.max_points);
    });
    return Math.min(total, template.total_max);
  }, [finalResponses, template]);

  const setFinal = (criterionId: string, patch: Answer) => {
    setFinalResponses((current) => ({
      ...current,
      [criterionId]: { ...(current[criterionId] || {}), ...patch },
    }));
  };

  const submit = async () => {
    setBusy(true);
    try {
      await api.post(`/admin/portal/projects/${projectId}/finalize`, {
        final: finalResponses,
        decision,
        certificate,
      });
      toast.success(decision === "certified" ? "Project certified" : "Project rejected");
      onDone();
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4" onClick={onClose}>
      <div className="flex max-h-[90vh] w-full max-w-3xl flex-col rounded-2xl bg-white" onClick={(event) => event.stopPropagation()} data-testid="finalize-modal">
        <div className="flex items-center justify-between border-b border-[#E4E7EC] px-6 py-4">
          <h2 className="text-lg font-medium text-[#172033]">{completed ? "Certification decision" : "Final review & certification"}</h2>
          <button type="button" onClick={onClose} aria-label="Close"><X className="h-5 w-5 text-[#667085]" /></button>
        </div>

        {detail === null ? <div className="p-10"><Spin /></div> : detail === false ? (
          <div className="p-10 text-center text-[#667085]">Not found.</div>
        ) : (
          <div className="space-y-5 overflow-y-auto p-6">
            <div className="grid grid-cols-1 gap-3 text-center sm:grid-cols-3">
              <ScoreCard label="Client claimed" value={detail.claimed_score?.claimed_total || 0} />
              <ScoreCard label="Reviewer rec." value={detail.recommended_score?.claimed_total || 0} />
              <ScoreCard label="Final" value={`${finalTotal}/${template?.total_max}`} accent testid="final-total" />
            </div>

            <div className="max-h-[44vh] space-y-3 overflow-y-auto pr-1">
              {template?.categories?.map((category) => (
                <div key={category.id} className="rounded-xl border border-[#E4E7EC] p-3">
                  <div className="mb-2 text-sm font-medium text-[#172033]">{category.name} <span className="text-xs text-[#667085]">(max {category.max_points})</span></div>
                  {category.criteria.map((criterion) => (
                    <div key={criterion.id} className="studio-final">
                      <div><b>{criterion.name}</b>
                        <small>Claimed · {criterion.mandatory?(detail.responses?.[criterion.id]?.met?"Met":"Pending"):(detail.responses?.[criterion.id]?.claimed_points||0)+" / "+criterion.max_points}</small>
                        {detail.score_history?.some(h=>h.criterion===criterion.id&&h.kind==="Reviewer update")&&
                          <details><summary>Updated by reviewer</summary>
                          {detail.score_history.filter(h=>h.criterion===criterion.id&&h.kind==="Reviewer update").map((h,i)=>
                            <p key={i}>{h.actor} · {new Date(h.at).toLocaleString()} · {h.reason}</p>)}</details>}
                      </div>
                      <span className="w-24 text-right text-xs text-[#667085]">
                        Review · {criterion.mandatory
                          ? ((detail.reviewer_recommendations || {})[criterion.id]?.met ? "Met" : "—")
                          : ((detail.reviewer_recommendations || {})[criterion.id]?.recommended_points || 0)}
                      </span>
                      <span className="flex w-20 justify-end">
                        {criterion.mandatory ? (
                          <input type="checkbox" aria-label={`${criterion.name}: requirement met`} disabled={completed} checked={finalResponses[criterion.id]?.met === true} onChange={(event) => setFinal(criterion.id, { met: event.target.checked })} className="h-4 w-4 accent-[#27F580]" data-testid={`final-met-${criterion.id}`} />
                        ) : (
                          <input
                            type="number"
                            aria-label={`${criterion.name}: final points`}
                            min={0}
                            max={criterion.max_points}
                            disabled={completed}
                            value={finalResponses[criterion.id]?.final_points ?? ""}
                            onChange={(event) => setFinal(criterion.id, {
                              final_points: event.target.value === ""
                                ? ""
                                : Math.max(0, Math.min(criterion.max_points, Number(event.target.value))),
                            })}
                            className="w-16 rounded border border-[#E4E7EC] px-2 py-1 text-center outline-none focus:ring-2 focus:ring-[#27F580]"
                            data-testid={`final-points-${criterion.id}`}
                          />
                        )}
                      </span>
                    </div>
                  ))}
                </div>
              ))}
            </div>

            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              <Field label="Decision">
                <select className="w-full rounded-lg border border-[#E4E7EC] bg-white px-3.5 py-2.5 text-sm" value={decision} disabled={completed} onChange={(event) => setDecision(event.target.value)} data-testid="final-decision">
                  <option value="certified">Certify</option>
                  <option value="rejected">Reject</option>
                </select>
              </Field>
              <Field label="Certificate number"><TextInput value={certificate.number} onChange={(value) => setCertificate({ ...certificate, number: value })} disabled={completed} data-testid="cert-number" /></Field>
              <Field label="Issued date"><TextInput type="date" value={certificate.issued_date} onChange={(value) => setCertificate({ ...certificate, issued_date: value })} disabled={completed} /></Field>
              <Field label="Valid until"><TextInput type="date" value={certificate.valid_until} onChange={(value) => setCertificate({ ...certificate, valid_until: value })} disabled={completed} /></Field>
              <div className="sm:col-span-2"><Field label="Notes"><TextInput value={certificate.notes} onChange={(value) => setCertificate({ ...certificate, notes: value })} disabled={completed} /></Field></div>
            </div>

            {completed ? (
              <div className="rounded-xl border border-[#E4E7EC] bg-[#F6F8FA] px-4 py-3 text-sm text-[#667085]">
                <div>Recorded: <strong className="capitalize text-[#172033]">{detail.official_record?.decision}</strong> · Band {detail.official_record?.band} · {detail.official_record?.certificate_number || "no cert #"}</div>
                {(detail.official_record?.certificate_pdf_url || detail.official_record?.docket_pdf_url || detail.official_record?.review_report_pdf_url) && (
                  <div className="mt-3 flex flex-wrap gap-2.5">
                    {detail.official_record?.certificate_pdf_url && <DownloadLink href={detail.official_record.certificate_pdf_url} label="Certificate" testid="admin-download-certificate" />}
                    {detail.official_record?.docket_pdf_url && <DownloadLink href={detail.official_record.docket_pdf_url} label="Docket" testid="admin-download-docket" outline />}
                    {detail.official_record?.review_report_pdf_url && <DownloadLink href={detail.official_record.review_report_pdf_url} label="Review report" testid="admin-download-review-report" outline />}
                  </div>
                )}
              </div>
            ) : (
              <Btn onClick={submit} disabled={busy} className="w-full" data-testid="finalize-submit-btn">
                {busy && <Loader2 className="h-4 w-4 animate-spin" />} Record certification decision
              </Btn>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

function ScoreCard({ label, value, accent = false, testid }: {label: string; value: React.ReactNode; accent?: boolean; testid?: string}) {
  return (
    <div className={`rounded-xl border p-3 ${accent ? "border-[#27F580] bg-[#E9FFF2]" : "border-[#E4E7EC] bg-[#F6F8FA]"}`}>
      <div className="text-xs text-[#667085]">{label}</div>
      <div className="text-xl font-semibold text-[#172033]" data-testid={testid}>{value}</div>
    </div>
  );
}

function DownloadLink({ href, label, testid, outline = false }: {href: string; label: string; testid?: string; outline?: boolean}) {
  return (
    <a
      href={href}
      target="_blank"
      rel="noreferrer"
      data-testid={testid}
      className={`inline-flex items-center gap-1.5 rounded-lg px-3.5 py-2 text-xs font-semibold ${outline ? "border border-[#172033] text-[#172033] hover:bg-white" : "bg-[#27F580] text-[#172033] hover:bg-[#20DB72]"}`}
    >
      <Download className="h-3.5 w-3.5" /> {label}
    </a>
  );
}