import type {Answer, Answers, EvidenceFile, PublishDecision, ReviewProject} from "@/types/portal";
import {useLocation} from "react-router-dom";
import {Difference} from "./Updates";
import React, { useEffect, useRef, useState } from "react";
import {
  Check,
  Eye,
  Paperclip,
  X,
  ExternalLink,
  Download,
  MessageSquare,
  ChevronRight,
  FileText,
} from "lucide-react";
import { resolveUploadUrl, BACKEND } from "@/lib/api";
import ReviewerClaim from "./ReviewerClaim";
import Worksheet from "./Worksheet";
import EditedNote from "@/components/files/EditedNote";

function Preview({ file, close }: {file: EvidenceFile; close: () => void}) {
  const ref = useRef<HTMLDialogElement>(null);
  const url = resolveUploadUrl(file.url);
  const [source, setSource] = useState<{url: string; pdf: boolean} | "" | null>("");
  const [message, setMessage] = useState("Loading preview…");
  useEffect(() => {
    ref.current!.showModal();
    const controller = new AbortController();
    let objectUrl: string | undefined;
    async function open() {
      try {
        const target = new URL(url!, window.location.href);
        if (
          !url ||
          target.origin !== new URL(BACKEND, window.location.href).origin ||
          !target.pathname.startsWith("/api/uploads/")
        ) {
          setMessage("Open the original file to view this attachment.");
          return;
        }
        if (!/\.(pdf|jpe?g|png|webp)$/i.test(file.original_name!)) {
          setMessage("Open this file in its original application.");
          return;
        }
        const response = await fetch(url, {
          credentials: "include",
          signal: controller.signal,
        });
        if (!response.ok) throw new Error();
        const blob = await response.blob();
        if (controller.signal.aborted) return;
        if (!/^(application\/pdf|image\/(png|jpeg|webp))$/.test(blob.type)) {
          setMessage("Preview unavailable. Use Open original.");
          return;
        }
        objectUrl = URL.createObjectURL(blob);
        setSource({ url: objectUrl, pdf: blob.type === "application/pdf" });
      } catch (e) {
        if (!controller.signal.aborted)
          setMessage("Could not load this file. Check your access and retry.");
      }
    }
    open();
    return () => {
      controller.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [file, url]);
  return (
    <dialog
      className="studio-preview"
      ref={ref}
      onCancel={close}
      aria-label="Attachment preview"
    >
      <div className="studio-flex">
        <b>{file.original_name}</b>
        <button aria-label="Close preview" onClick={close}>
          <X size={18} />
        </button>
      </div>
      {!source ? (
        <p role="status">{message}</p>
      ) : source.pdf ? (
        <iframe title={file.original_name} src={source.url} />
      ) : (
        <img alt={file.original_name} src={source.url} />
      )}
      <div className="studio-flex">
        <a href={url} target="_blank" rel="noopener noreferrer">
          <ExternalLink size={16} />
          Open original
        </a>
        {source && (
          <a href={source.url} download={file.original_name}>
            <Download size={16} />
            Download
          </a>
        )}
      </div>
    </dialog>
  );
}

export default function ReviewDesk({
  p,
  editable,
  busy,
  recs,
  setRec,
  reviewEvidence,
  onSaved,
  publish,
}: {p: ReviewProject; editable: boolean; busy: boolean; recs: Answers; setRec: (criterionId: string, patch: Answer) => void; reviewEvidence: (criterionId: string, fileId: string, status: string) => void; onSaved: (criterionId: string) => void; publish: PublishDecision}) {
  const [category, setCategory] = useState(0);
  const [index, select] = useState(0);
  const [preview, show] = useState<EvidenceFile | null>(null);
  const panel = useRef<HTMLDivElement>(null);
  const [touched, mark] = useState<Record<string, string | boolean | null>>({});
  const location=useLocation();
  const groups = p.template?.categories || [];
  useEffect(()=>{
    const target=new URLSearchParams(location.search).get("credit");
    if(!target)return;
    p.template?.categories?.forEach((g,i)=>{
      const n=g.criteria.findIndex(c=>c.id===target);
      if(n>=0){setCategory(i);select(n);}
    });
  },[location.key,location.search,p.template]);
  const section = groups[category];
  const item = section?.criteria?.[index];
  if (!item) return <p role="status">Assessment criteria unavailable.</p>;
  const claim = p.responses?.[item.id] || {};
  const files = p.evidence?.[item.id] || [];
  const rec = recs[item.id] || {};
  const mandatory = item.mandatory;
  const amount = Number(claim.claimed_points || 0);
  const decision=p.decisions?.[item.id];
  const canEdit = editable && !busy && decision?.status!=="Changes requested" && !!(mandatory||amount);
  const selected=touched[item.id];
  const change = (patch: Answer) => setRec(item.id, patch);

  const award = (n: number | string | boolean) => {
    mark((old) => ({ ...old, [item.id]: n===""?null:!n?"reject":mandatory||n===amount?"approve":"partial" }));
    change(mandatory ? { met: !!n } : { recommended_points: n as number | string });
  };
  const decided = selected!=="request" && !!selected;
  const full = mandatory
    ? rec.met
    : amount > 0 && rec.recommended_points === amount;
  const partial =
    !mandatory && (rec.recommended_points as number) > 0 && (rec.recommended_points as number) < amount;
  const zero = mandatory ? !rec.met : rec.recommended_points === 0;
  return (
    <section className="studio-desk">
      <nav className="studio-groups" aria-label="Certification categories">
        {groups.map((g, i) => (
          <button
            key={g.id}
            aria-pressed={i === category}
            disabled={p.status==="draft" && i > (p.current_category_index || 0)}
            onClick={() => {
              setCategory(i);
              select(0);
            }}
          >
            {g.name}
            <small>
              {p.score?.categories?.[g.id] ?? 0} / {g.max_points}
            </small>
          </button>
        ))}
      </nav>
      <div className="studio-duo">
        <nav aria-label="Review items" className="studio-list">
          <h2>{section.name}</h2>
          {section.criteria.map((cr, i) => {
            const answer = p.responses?.[cr.id];
            return (
              <button
                key={cr.id}
                aria-pressed={index === i}
                onClick={() => {
                  select(i);
                  if (window.innerWidth < 901)
                    panel.current?.scrollIntoView({ block: "start" });
                }}
              >
                <span>
                  <small>{cr.code}</small>
                  {cr.name}
                  <small>{p.decisions?.[cr.id]?.status||(cr.mandatory||answer?.claimed_points?"Pending review":"Unclaimed")}</small>
                </span>
                <b>
                  {cr.mandatory
                    ? answer?.met
                      ? "✓ Compliant"
                      : "Pending"
                    : (answer?.claimed_points || 0) + "/" + cr.max_points}
                </b>
                <ChevronRight size={14} />
              </button>
            );
          })}
        </nav>
        <div ref={panel} className="studio-sheet">
          <div key={item.id} data-testid={"review-crit-" + item.id}>
            <div className="studio-flex">
              <small>
                {mandatory ? "Mandatory requirement" : "Credit"} · {item.code}
              </small>
              <strong className="studio-role">
                {mandatory
                  ? claim.met
                    ? "✓ Compliant"
                    : "Pending"
                  : amount + " / " + item.max_points + " claimed"}
              </strong>
            </div>
            <h2>{item.name}</h2>
            <ReviewerClaim
              project={p}
              item={item}
              editable={(!decision && (editable || (p.status==="draft" && p.draft_authorized && category <= (p.current_category_index || 0)))) as boolean}
              busy={busy}
              onSaved={(id) => {
                mark((old) => ({ ...old, [id]: false }));
                onSaved(id);
              }}
            />
            {claim.notes && <p className="studio-note">{claim.notes}</p>}
            <h3>
              <Paperclip size={16} /> Supporting evidence · {files.length}
            </h3>
            <div data-testid={"review-evidence-" + item.id}>
              {!files.length && (
                <p className="studio-note">No attachments for this item.</p>
              )}
              {files.map((f) => (
                <div className="studio-file" key={f.id}>
                  <FileText size={19} />
                  <div>
                    <b>{f.original_name}</b>
                    <small>
                      {[
                        f.stage,
                        f.document?.replace(/^[!?] /, ""),
                        f.uploaded_role === "reviewer" ? "Reviewer" : null,
                        f.status,
                      ]
                        .filter(Boolean)
                        .join(" · ")}
                    </small>
                  </div>
                  <button
                    onClick={() =>
                      show({
                        ...f,
                        url:
                          f.url ||
                          "/api/uploads/evidence/" + p.id + "/" + f.filename,
                      })
                    }
                  >
                    <Eye size={15} /> View
                  </button>
                  {editable && (
                    <div className="studio-file-actions">
                      {["approved", "rejected"].map((s, i) => (
                        <button
                          key={s}
                          disabled={busy}
                          title={i ? "Reject evidence" : "Approve evidence"}
                          aria-label={
                            (i ? "Reject " : "Approve ") + f.original_name
                          }
                          data-testid={
                            (i ? "ev-reject-" : "ev-approve-") + f.id
                          }
                          aria-pressed={f.status === s}
                          onClick={() => reviewEvidence(item.id, f.id, s)}
                        >
                          {i ? <X size={16} /> : <Check size={16} />}
                        </button>
                      ))}
                    </div>
                  )}
                  <EditedNote edited={f.edited} href={change => resolveUploadUrl(change.file.url)}/>
                </div>
              ))}
            </div>
            <Worksheet
              item={item}
              response={claim}
              disabled
              expanded
              tenant={p.occupancy_type === "tenant"}
            />
            <h3>Review decision</h3>
            {decision&&<div className="studio-note"><span className="cw-pill" data-state={decision.status}>{decision.status}</span> {decision.recommended_points!=null&&decision.recommended_points+" pts"}
              <p>{decision.feedback}</p>{decision.reply&&<><p>{decision.author} · {decision.reply}</p><Difference before={decision.previous} after={claim}/></>}
            </div>}
            {editable && (
              <div className="studio-decisions">
                <button
                  disabled={!canEdit || (!mandatory && !amount)}
                  aria-pressed={decided && full}
                  onClick={() => award(mandatory ? 1 : amount)}
                >
                  Approve
                </button>
                {!mandatory && amount > 1 && (
                  <button
                    disabled={!canEdit}
                    aria-pressed={decided && partial}
                    onClick={() => award(amount - 1)}
                  >
                    Partial
                  </button>
                )}
                <button
                  disabled={!canEdit}
                  aria-pressed={selected==="request"} onClick={()=>mark(old=>({...old,[item.id]:"request"}))}
                >
                  <MessageSquare size={14} /> Ask changes
                </button>
                <button
                  disabled={!canEdit}
                  aria-pressed={decided && zero}
                  onClick={() => award(0)}
                >
                  Reject
                </button>
              </div>
            )}
            <label className="studio-flex">
              {mandatory ? "Recommend as met" : "Recommended points"}
              {mandatory ? (
                <input
                  type="checkbox"
                  data-testid={"rec-met-" + item.id}
                  checked={!!rec.met}
                  disabled={!canEdit}
                  onChange={(e) => award(e.target.checked)}
                />
              ) : (
                <input
                  type="number"
                  min="0"
                  max={amount}
                  data-testid={"rec-points-" + item.id}
                  disabled={!canEdit}
                  value={rec.recommended_points ?? ""}
                  onChange={(e) =>
                    award(
                      e.target.value === ""
                        ? ""
                        : Math.max(
                            0,
                            Math.min(amount, Number(e.target.value)),
                          ),
                    )
                  }
                />
              )}
            </label>
            <textarea
              rows={2}
              aria-label={"Feedback for " + item.name}
              maxLength={2000}
              disabled={!canEdit}
              value={rec.feedback || ""}
              placeholder="Explain your recommendation or missing evidence"
              onChange={(e) => change({ feedback: e.target.value })}
            />
            {editable && (
              <div className="cw-stack mt-2">
                <small>{selected&&selected!=="approve"?"Explain the decision before confirming.":"Only confirmed decisions are shared with the client."}</small>
                <button className="cw-primary" disabled={!canEdit||!selected||(selected!=="approve"&&!rec.feedback?.trim())}
                  onClick={async()=>{
                    if(await publish(item,selected as string,rec))mark(old=>({...old,[item.id]:null}));
                  }}>{({approve:"Confirm approval",partial:"Confirm partial approval",request:"Send correction request",reject:"Confirm rejection"} as Record<string, string>)[selected as string]||"Select a decision"}</button>
              </div>
            )}
          </div>
        </div>
      </div>
      {preview && <Preview file={preview} close={() => show(null)} />}
    </section>
  );
}
