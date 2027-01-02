import {projectStages} from "@/lib/stages";
import type {Answer, Answers, Evidence, SectionAssessment, SectionCriterion} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import {ItemHistory} from "@/collaboration/Updates";
import Worksheet from "@/collaboration/Worksheet";
import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";

import {
  ArrowLeft,
  Check,
  ChevronLeft,
  ChevronRight,
  CircleDot,
  Cloud,
  CloudOff,
  Loader2,
  Lock,
  Save,
} from "lucide-react";

import {
  Link,
  useNavigate,
  useParams,
} from "react-router-dom";

import { toast } from "sonner";
import { API, api } from "@/lib/api";
import { apiError } from "../PortalAuthContext";

import {
  BandBadge,
  Card,
  inpCls,
  ProgressBar,
  StatusBadge,
} from "./ui";

import { EvidenceUploader } from "./EvidenceUploader";

export default function AssessmentSection() {
  const { id, slug } = useParams();
  const navigate = useNavigate();

  const [data, setData] = useState<SectionAssessment | null>(null);
  const [responses, setResponses] = useState<Answers>({});
  const [evidence, setEvidence] = useState<Evidence>({});
  const [saveState, setSaveState] = useState("idle");
  const [busy, setBusy] = useState(false);

  const debounceRef = useRef<ReturnType<typeof setTimeout> | undefined>(null as unknown as undefined);
  const dirtyRef = useRef(false);
  const revision = useRef(0);
  const sectionVersion = useRef<{value?: number}>({});
  const writes = useRef<Promise<unknown>>(Promise.resolve());
  useEffect(() => {
    function warn(event: BeforeUnloadEvent) {
      if (dirtyRef.current) {
        event.preventDefault();
        event.returnValue = "";
      }
    }
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, []);

  /*
   * Load section data from MongoDB using backend API.
   */
  const load = useCallback(async () => {
    try {
      const response = await api.get(
        `/client/projects/${id}/assessment/${slug}`
      );

      const result = response.data;
      const savedResponses: Answers = {};
      const savedEvidence: Evidence = {};



      result.section.criteria.forEach(
        (criterion: SectionCriterion) => {
          const criterionFiles =
            criterion.evidence || [];

          const criterionResponse = {
            ...(criterion.response || {}),
          };

          savedEvidence[criterion.id] =
            criterionFiles;

          savedResponses[criterion.id] =
            criterionResponse;
        }
      );

      dirtyRef.current = false;

      sectionVersion.current = {value:result.section_revision};
      setData(result);
      setResponses(savedResponses);
      setEvidence(savedEvidence);

      window.scrollTo({
        top: 0,
        behavior: "smooth",
      });
    } catch (error) {
      toast.error(
        apiError(error) ||
          "Cannot open section"
      );

      navigate(`/portal/projects/${id}`, {
        replace: true,
      });
    }
  }, [id, slug, navigate]);

  useEffect(() => {
    setData(null);
    load();
  }, [load]);

  const editable = data?.editable;
  const section = data?.section;

  /*
   * Current section live score.
   */
  const localScore = useMemo(() => {
    if (!section) return 0;

    let calculatedScore = 0;

    section.criteria.forEach((criterion) => {
      if (criterion.mandatory) return;

      const claimedPoints = Number(
        responses[criterion.id]
          ?.claimed_points || 0
      );

      calculatedScore += Math.max(
        0,
        Math.min(
          claimedPoints,
          criterion.max_points
        )
      );
    });

    return Math.min(
      calculatedScore,
      section.max_points
    );
  }, [responses, section]);

  /*
   * Previously saved score of current section.
   */
  const savedSectionScore = Number(
    data?.score?.categories?.[section?.id!] || 0
  );

  /*
   * Instant overall claimed score.
   */
  const liveClaimedTotal = useMemo(() => {
    if (!data?.score || !section) return 0;

    const savedTotal = Number(
      data.score.claimed_total || 0
    );

    const totalMaximum = Number(
      data.score.total_max || 100
    );

    const calculatedTotal =
      savedTotal -
      savedSectionScore +
      localScore;

    return Math.max(
      0,
      Math.min(
        totalMaximum,
        Number(calculatedTotal.toFixed(1))
      )
    );
  }, [
    data?.score,
    section,
    savedSectionScore,
    localScore,
  ]);

  /*
   * Save responses and score in MongoDB.
   */
  const saveDraft = useCallback(
    async (showToast = false) => {
      clearTimeout(debounceRef.current);
      const version = revision.current;
      setSaveState("saving");

      try {
        const saved = sectionVersion.current;
        const request = writes.current.then(() => api.put(
          `/client/projects/${id}/assessment/${slug}`, {responses,section_revision:saved.value}
        )).then(result => {
          saved.value = result.data.section_revision;
          return result;
        });
        writes.current = request.catch(() => undefined);
        const response = await request;
        if (version !== revision.current) return false;

        const result = response.data;

        setData((current) => {
          if (!current) return current;

          return {
            ...current,
            score:
              result.score || current.score,
            sections:
              result.sections ||
              current.sections,
          };
        });

        dirtyRef.current = false;
        setSaveState("saved");

        if (showToast) {
          toast.success(
            "Draft and claimed score saved"
          );
        }
        return true;
      } catch (error) {
        if (version !== revision.current) return false;
        setSaveState("error");

        if ((error as ApiFailure).response?.status===409) {
          toast.error(apiError(error) || "Project changed. Copy your edits and reload.");
        } else if (showToast) {
          toast.error(
            apiError(
              (error as ApiFailure).response?.data?.detail
            ) || "Unable to save draft"
          );
        }
      }
    },
    [id, slug, responses]
  );

  /*
   * Update criterion response.
   */
  const setCriterion = (
    criterionId: string,
    patch: Answer
  ) => {
    if (!editable) return;

    revision.current += 1;
    dirtyRef.current = true;

    setResponses((current) => ({
      ...current,

      [criterionId]: {
        ...(current[criterionId] || {}),
        ...patch,
      },
    }));

    setSaveState("idle");
  };

  /*
   * Auto-save after 1.3 seconds.
   */
  useEffect(() => {
    if (!editable || !dirtyRef.current) {
      return;
    }

    if (debounceRef.current) {
      clearTimeout(debounceRef.current);
    }

    debounceRef.current = setTimeout(() => {
      saveDraft(false);
    }, 1300);

    return () => {
      if (debounceRef.current) {
        clearTimeout(debounceRef.current);
      }
    };
  }, [responses, editable, saveDraft]);

  /*
   * Save section and open next section.
   */
  const saveAndContinue = async () => {
    const mandatoryCriteria =
      section!.criteria.filter(
        (criterion) => criterion.mandatory
      );

    const mandatoryCompleted =
      mandatoryCriteria.every(
        (criterion) =>
          responses[criterion.id]?.met === true
      );

    if (!mandatoryCompleted) {
      toast.error(
        "Complete all mandatory requirements before continuing."
      );

      return;
    }

    clearTimeout(debounceRef.current);
    setBusy(true);

    try {
      await writes.current;
      const response = await api.put(
        `/client/projects/${id}/assessment/${slug}`,
        {
          responses,
          section_revision: sectionVersion.current.value,
          completed_categories: ["_"],
        }
      );

      const result = response.data;

      dirtyRef.current = false;

      if (result.next_slug) {
        toast.success("Section saved");

        navigate(
          `/portal/projects/${id}/assessment/${result.next_slug}`
        );
      } else {
        toast.success(
          "All sections completed — review and submit"
        );

        navigate(`/portal/projects/${id}`);
      }
    } catch (error) {
      toast.error(
        apiError(error) ||
          "Unable to save section"
      );
    } finally {
      setBusy(false);
    }
  };

  if (!data) {
    return (
      <div className="flex justify-center py-20">
        <Loader2 className="h-6 w-6 animate-spin text-[#27F580]" />
      </div>
    );
  }

  const mandatoryCriteria =
    section!.criteria.filter(
      (criterion) => criterion.mandatory
    );

  const optionalCredits =
    section!.criteria.filter(
      (criterion) => !criterion.mandatory
    );

  const SaveStateIcon =
    saveState === "saving"
      ? Loader2
      : saveState === "error"
      ? CloudOff
      : Cloud;

  async function leaveSection(destination: string) {
    if (busy) return;
    if (editable && dirtyRef.current) {
      setBusy(true);
      const saved = await saveDraft(true);
      setBusy(false);
      if (!saved) return;
    }
    navigate(destination);
  }

  return (
    <div data-testid="assessment-section">
      <Link
        onClick={event => {event.preventDefault(); leaveSection(`/portal/projects/${id}`);}}
        to={`/portal/projects/${id}`}
        className="mb-3 inline-flex items-center gap-1 text-sm text-[#667085] transition-colors hover:text-[#172033]"
      >
        <ArrowLeft className="h-4 w-4" />
        Return to project
      </Link>

      <div className="studio-assess">
        {/* Left-side summary */}
        <div className="space-y-4 lg:sticky lg:top-24 lg:self-start">
          <Card className="!p-4 cw-section-score">
            <div className="text-xs text-[#667085]">
              {data.summary.name}
            </div>

            <div className="mt-1 flex flex-wrap items-center gap-2 justify-between">
              <span className="text-sm font-medium text-[#111827]">
                {data.summary.project_type}
              </span>

              <StatusBadge
                status={data.summary.status}
              />
            </div>

            <div className="cw-score-row">
              <div
                className="text-2xl font-semibold text-[#172033]"
                data-testid="section-total-score"
              >
                {liveClaimedTotal}

                <span className="text-sm text-[#667085]">
                  /{data.score.total_max}
                </span>
              </div>

              <BandBadge band={data.score.band} />
            </div>

            <ProgressBar
              value={liveClaimedTotal}
              max={data.score.total_max}
            />
          </Card>

          {/* Section navigation */}
          <div className="space-y-1.5">
            {data.sections.map(
              (sectionItem, index) => {
                const SectionIcon =
                  sectionItem.state === "complete"
                    ? Check
                    : sectionItem.state === "locked"
                    ? Lock
                    : CircleDot;

                const clickable =
                  sectionItem.state !== "locked";

                const active =
                  sectionItem.slug === slug;

                const sectionScore =
                  sectionItem.id === section!.id
                    ? localScore
                    : Number(
                        data.score.categories?.[
                          sectionItem.id
                        ] || 0
                      );

                return (
                  <button
                    key={sectionItem.id}
                    type="button"
                    disabled={!clickable}
                    onClick={() => {
                      if (clickable) {
                        leaveSection(
                          `/portal/projects/${id}/assessment/${sectionItem.slug}`
                        );
                      }
                    }}
                    data-testid={`stepper-${sectionItem.slug}`}
                    className={`flex w-full items-center gap-2.5 rounded-lg px-3 py-2 text-left text-sm transition-colors ${
                      active
                        ? "bg-[#E9FFF2] font-medium text-[#172033]"
                        : clickable
                        ? "text-[#667085] hover:bg-[#F6F8FA]"
                        : "cursor-not-allowed text-[#667085]/40"
                    }`}
                  >
                    <span
                      className={`flex h-6 w-6 shrink-0 items-center justify-center rounded-full text-[11px] ${
                        sectionItem.state ===
                          "complete" || active
                          ? "bg-[#27F580] text-[#172033]"
                          : "bg-[#F6F8FA] text-[#667085]"
                      }`}
                    >
                      <SectionIcon className="h-3.5 w-3.5" />
                    </span>

                    <span className="min-w-0 flex-1">
                      {index + 1}.{" "}
                      {sectionItem.name}
                    </span>

                    <span className="shrink-0 text-xs text-[#667085]">
                      {sectionScore}/
                      {sectionItem.max_points}
                    </span>
                  </button>
                );
              }
            )}
          </div>
        </div>

        {/* Current section */}
        <div>
          <div className="mb-1 flex items-center justify-between">
            <h1
              className="text-2xl font-serif text-[#172033]"
              data-testid="section-title"
            >
              {section!.name}
            </h1>

            {editable && (
              <span
                className="inline-flex items-center gap-1.5 text-xs text-[#667085]"
                data-testid="autosave-status"
              >
                <SaveStateIcon
                  className={`h-3.5 w-3.5 ${
                    saveState === "saving"
                      ? "animate-spin"
                      : ""
                  }`}
                />

                {saveState === "saving"
                  ? "Saving…"
                  : saveState === "saved"
                  ? "Saved"
                  : saveState === "error"
                  ? "Save failed"
                  : "Auto-save on"}
              </span>
            )}
          </div>

          <p className="mb-4 text-xs text-[#667085]">
            Claimed {localScore}/
            {section!.max_points} points · Section{" "}
            {data.sections.findIndex(
              (item) => item.slug === slug
            ) + 1}{" "}
            of {data.sections.length}
          </p>

          {!editable && <span className="inline-flex items-center gap-2 rounded-lg bg-slate-100 px-3 py-1 mb-3 text-xs" title="Editing unavailable"><Lock size={14}/> Locked</span>}
          {[
            ["Mandatory requirements", mandatoryCriteria] as const,
            ["Credits", optionalCredits] as const,
          ].map(([label, rows]) => rows.length > 0 && (
            <section key={label} className="mb-6">
              <h2 className="mb-2 text-xs font-semibold uppercase tracking-wide text-[#546b62]">{label}</h2>
              {rows.map((item) => {
                const response = responses[item.id] || {};
                const files = evidence[item.id] || [];
                const guide = item.guide_id ? API+"/checklist-guides/"+item.guide_id :
                  item.id.startsWith("gnb4-") ? "https://d1yox9jz2qmsla.cloudfront.net/website-assets/frontend-assets/images/65b4e86a-eed4-4261-8970-172a4cb011d6_IGBC_Green_New_Buildings_Raiting_System_Version_4.0_November_25.pdf" : "";
                const patch = (value: Answer) => setCriterion(item.id, value);
                return (
                  <details key={item.id} className="cw-requirement" data-testid={`criterion-${item.id}`}>
                    <summary>
                      <span className="text-xs text-[#35624e]">{item.code}</span>
                      <span className="flex-1">{item.name}</span>
                      {!editable&&(item.decision||item.mandatory||!!response.claimed_points)&&<span className="cw-pill" data-state={item.decision?.status||"pending"}>{item.decision?.status||"Pending review"}</span>}
                      <span className="text-xs">{item.mandatory ? (response.met ? <span className="cw-pill">✓ Compliant</span> : "Pending") : `${response.claimed_points || 0} / ${item.max_points} pts`}</span>
                    </summary>
                    <div className="px-4 pb-4">
                      <div className="mb-3 flex flex-wrap items-center justify-end gap-4 text-xs font-semibold text-[#236143]">
                        <ItemHistory items={[...(item.history||[])].reverse()} files={files} pid={id!}/>
                        {guide && <a href={guide} target="_blank" rel="noopener noreferrer">Guideline{item.id.startsWith("gnb4-") ? " v4.0" : ""} · PDF ↗</a>}
                        {/^https:\/\/((www\.|m\.)?youtube\.com|youtu\.be)\//.test(item.tutorial_url || "") &&
                          <a href={item.tutorial_url} target="_blank" rel="noopener noreferrer">Watch tutorial ↗</a>}
                      </div>
                      {item.decision && <div className="mb-3 rounded-lg bg-[#eff6f2] p-3 text-sm">
                        <strong>Reviewer · {item.decision.status}</strong>
                        {item.decision.status==="Changes requested"&&<button className="cw-primary ml-2" onClick={()=>navigate("/portal/projects/"+id+"?credit="+encodeURIComponent(item.id))}>Update this item →</button>}
                        {!item.mandatory && item.decision.recommended_points!=null && <span> · {item.decision.recommended_points} pts recommended</span>}
                        {item.decision.feedback && <p className="mt-1 break-words">{item.decision.feedback}</p>}
                      </div>}
                      {item.final && <p className="mb-2 font-medium text-sm">Internal decision · {describeScore(item.final)}</p>}
                      {item.description && <p className="mb-3 text-sm">{item.description}</p>}
                      <Worksheet item={item} response={response} patch={patch} tenant={data.summary.occupancy_type==="tenant"} disabled={!editable||busy}/>
                      {item.mandatory ? (
                        <label className="flex items-center gap-3 text-sm">
                          <input type="checkbox" className="w-4 h-4 accent-[#226345]" disabled={!editable || busy}
                            data-testid={`met-${item.id}`} checked={response.met === true}
                            onChange={e => patch({met: e.target.checked})}/>
                          I confirm compliance with this requirement
                        </label>
                      ) : (
                        <label className="flex items-center gap-3 text-sm">
                          Points claimed
                          <select className="rounded-lg border px-3 py-2" disabled={!editable || busy}
                            value={response.claimed_points || 0}
                            onChange={e => patch({claimed_points: Number(e.target.value)})}>
                            {[...new Set([...Array.from({length: Math.floor(item.max_points)+1}, (_, i) => i), item.max_points, response.claimed_points ?? 0])].map(n =>
                              <option key={n} value={n}>{n}</option>)}
                          </select>
                          of {item.max_points}
                        </label>
                      )}
                      <input className={`${inpCls} mt-3 text-sm`} aria-label={`Notes for ${item.name}`}
                        placeholder="Notes or evidence reference" disabled={!editable || busy}
                        value={response.notes ?? ""} onChange={e => patch({notes:e.target.value})}/>
                      <details className="cw-evidence">
                        <summary>Supporting evidence ({files.length})</summary>
                        <div><EvidenceUploader projectId={id!} criterionId={item.id} documents={item.documents} stages={projectStages(data)} response={response} patch={patch} files={files}
                          editable={editable && !busy} onChange={updated => setEvidence(current => ({...current, [item.id]: updated}))}/></div>
                      </details>
                    </div>
                  </details>
                );
              })}
            </section>
          ))}

          {/* Actions */}
          {editable && (
            <div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t border-[#E4E7EC] pt-4">
              <div className="flex flex-wrap items-center gap-2">
                {data.prev_slug && (
                  <button
                    type="button"
                    onClick={() =>
                      leaveSection(
                        `/portal/projects/${id}/assessment/${data.prev_slug}`
                      )
                    }
                    className="inline-flex items-center gap-1 text-sm text-[#667085] hover:text-[#172033]"
                    data-testid="section-prev"
                  >
                    <ChevronLeft className="h-4 w-4" />
                    Previous
                  </button>
                )}

                <button
                  type="button"
                  disabled={busy || saveState === "saving"}
                  onClick={() => saveDraft(true)}
                  data-testid="section-save-draft"
                  className="inline-flex items-center gap-1.5 rounded-lg border border-[#E4E7EC] bg-white px-3.5 py-2 text-sm font-medium text-[#172033] transition-colors hover:bg-[#F6F8FA]"
                >
                  <Save className="h-4 w-4" />
                  Save Draft
                </button>
              </div>

              <button
                type="button"
                onClick={saveAndContinue}
                disabled={busy}
                data-testid="section-continue"
                className="inline-flex items-center gap-1.5 rounded-lg bg-[#27F580] px-4 py-2.5 text-sm font-semibold text-[#172033] transition-colors hover:bg-[#20DB72] disabled:cursor-not-allowed disabled:opacity-60"
              >
                {busy && (
                  <Loader2 className="h-4 w-4 animate-spin" />
                )}

                {data.is_last
                  ? "Review project"
                  : "Complete section"}

                <ChevronRight className="h-4 w-4" />
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
function describeScore(entry?: Answer & {file?: string}) {
  if (!entry) return "No previous entry";
  if (entry.file) return entry.file;
  const points = entry.final_points ?? entry.recommended_points ?? entry.claimed_points;
  const value = points != null ? points + " pts" : entry.met ? "Compliant" : "Unmet";
  return [value, entry.feedback, entry.notes].filter(Boolean).join(" · ");
}
