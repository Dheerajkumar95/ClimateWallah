import type {Answer, EvidenceFile} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import React, { useEffect, useRef, useState } from "react";
import {
  Upload,
  Loader2,
  X,
  FileText,
  CheckCircle2,
  XCircle,
  Clock,
} from "lucide-react";
import { toast } from "sonner";
import {
  api,
  apiError,
  resolveUploadUrl,
} from "@/lib/api";
import StageOptions from "@/components/StageOptions";
import {STAGES, documentValue, splitDocument, stageLabel} from "@/lib/stages";
import {canOpenInEditor, fileEditing} from "@/components/files/editing";
import EditedNote from "@/components/files/EditedNote";
import FileEditor from "@/components/files/FileEditor";

const STATUS = {
  pending: {
    Icon: Clock,
    className: "text-amber-700",
    label: "Pending review",
  },
  approved: {
    Icon: CheckCircle2,
    className: "text-[#246447]",
    label: "Approved",
  },
  rejected: {
    Icon: XCircle,
    className: "text-red-500",
    label: "Rejected",
  },
};

function LocalPreview({ file }: {file: File}) {
  const [url, setUrl] = useState("");
  useEffect(() => {
    const src = URL.createObjectURL(file);
    setUrl(src);
    return () => URL.revokeObjectURL(src);
  }, [file]);
  return <div className="my-2 break-all text-sm">
    {file.name} · {Math.ceil(file.size / 1024)} KB
    {url && /^image\/(jpeg|png|webp)$/.test(file.type) &&
      <img src={url} alt={file.name} className="mt-2 max-h-52 rounded-lg object-contain"/>}
    {url && file.type === "application/pdf" &&
      <a className="ml-2 underline" href={url} target="_blank" rel="noopener noreferrer">Preview PDF ↗</a>}
  </div>;
}

export function EvidenceUploader({
  projectId,
  criterionId,
  files = [],
  documents, stages: chosen, response, patch,
  editable = true,
  onChange,
}: {projectId: string; criterionId?: string; files?: EvidenceFile[]; documents?: Record<string, string[]>; stages?: string[]; response?: Answer; patch?: (value: Answer) => void; editable?: boolean; onChange?: (files: EvidenceFile[]) => void}) {
  // Only what the client chose for the project. Projects without a choice show both lists.
  const stages: readonly string[] = chosen?.length ? chosen : STAGES;
  const [target, setTarget] = useState(documentValue(stages[0]));
  const {stage, document: label} = splitDocument(target);
  const hasStages = stages.some(name => documents?.[name]?.length);
  const inputRef = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);

  const [pending, setPending] = useState<File[]>([]);
  const [replaceId, setReplaceId] = useState<string | null>(null);

  const [editing, setEditing] = useState<EvidenceFile | null>(null);
  const editorFile = (file: EvidenceFile) => ({id: file.id, name: file.original_name || file.filename || "", edited: file.edited});

  const choose = (id: string | null = null) => {
    const input = inputRef.current!;
    input.multiple = !id;
    input.onchange = () => {
      const selected = Array.from(input.files!);
      input.value = "";
      if (selected.length) {
        setReplaceId(id);
        setPending(selected);
        requestAnimationFrame(()=>input.parentElement?.querySelector("[data-local-selection]")?.scrollIntoView({block:"center"}));
      }
    };
    input.click();
  };

  const upload = async () => {
    if (busy || !editable) return;
    setBusy(true);
    let saved = files;
    let count = 0;
    try {
      for (const file of pending) {
        const form = new FormData();
        form.append("file", file);
        form.append("scope", criterionId ? "evidence" : "media");
        if (criterionId) form.append("criterion_id", criterionId);
        if (hasStages || chosen?.length) form.append("stage", stage);
        if (label && !replaceId) form.append("document",label);
        if (replaceId) form.append("replace_id", replaceId);
        const {data} = await api.post(`/client/projects/${projectId}/files`, form);
        saved = replaceId ? saved.map(f => f.id === replaceId ? data : f) : [...saved, data];
        count += 1;
        onChange?.(saved);
      }
      toast.success(replaceId ? "File replaced" : "Files uploaded");
      setReplaceId(null);
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail) || "Upload failed");
    } finally {
      setPending(pending.slice(count));
      setBusy(false);
    }
  };

  const remove = async (fileId: string) => {
    setBusy(true);
    try {
      await api.delete(
        `/client/projects/${projectId}/files/${fileId}`,
        {
          params: {
            criterion_id: criterionId,
          },
        }
      );

      onChange?.(
        (files || []).filter((file) => file.id !== fileId)
      );

      toast.success("Evidence removed");
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      className="mt-3"
      data-testid={`evidence-${criterionId}`}
    >
      {hasStages && stages.map(name => (
        <section key={name} className="mb-3 rounded-lg bg-[#f5f8f6] p-3" aria-label={`${stageLabel(name)} documents`} data-testid={`stage-${name}-${criterionId}`}>
          <p className="text-sm font-semibold">{stageLabel(name)} documents <small className="font-normal">({files.filter(file => file.stage===name).length} uploaded)</small></p>
          {!documents?.[name]?.length && <p className="mt-2 text-xs">No specific document is listed for this stage. Attach what supports this requirement.</p>}
          <ul className="studio-docs">{(documents?.[name] || []).map((title,i)=>{
            const count=files.filter(f=>f.stage===name&&f.document===title).length;
            return <li key={i}><div><b>{title.replace(/^[!?] /,"")}</b>
              <small>{title.startsWith("! ")?"Required":title.startsWith("? ")?"Conditional":"Supporting document"} · {count?count+" attached":"Not uploaded"}</small>
              {title.startsWith("? ")&&patch&&<input disabled={!editable} className="block w-full rounded-lg border p-2" placeholder="If inapplicable, explain why" maxLength={500} value={response!.exceptions?.[title]||""} onChange={e=>patch({exceptions:{...response!.exceptions,[title]:e.target.value}})}/>}</div>
              {editable&&<button type="button" disabled={busy||!!pending.length} onClick={()=>{setTarget(documentValue(name,title));choose();}}><Upload size={14}/>Upload</button>}
            </li>;
          })}</ul>
        </section>
      ))}
      {editable&&hasStages&&<select className="mb-2 w-full rounded-lg border p-2 text-sm" disabled={busy||!!pending.length} aria-label="Evidence type" value={target} onChange={e=>setTarget(e.target.value)}>
        <StageOptions stages={stages} documents={documents} general="Additional evidence"/></select>}
      {(files || []).length > 0 && (
        <div className="mb-3 space-y-2">
          {files.map((file) => {
            const status = STATUS[file.status as keyof typeof STATUS] || STATUS.pending;
            const StatusIcon = status.Icon;

            const fallbackUrl =
              `/api/uploads/evidence/${projectId}/${file.filename}`;

            const fileUrl = resolveUploadUrl(
              file.url || fallbackUrl
            );

            return (
              <div
                key={file.id || file.filename}
                className="flex flex-wrap items-center gap-3 rounded-xl border border-[#E4E7EC] bg-white px-3 py-2.5"
              >
                <a
                  href={fileUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="flex min-w-0 flex-1 basis-60 flex-wrap items-center gap-x-2 gap-y-1 text-sm text-[#172033] hover:text-[#246447]"
                  title="Open evidence"
                >
                  {file.stage && <span className="w-full text-xs">{[stageLabel(file.stage), file.document?.replace(/^[!?] /,"")].filter(Boolean).join(" · ")}</span>}
                  <FileText className="h-4 w-4 shrink-0" />

                  <span className="min-w-0 flex-1 truncate">
                    {file.original_name ||
                      file.filename ||
                      "Evidence file"}
                  </span>
                </a>

                <span
                  className={`inline-flex items-center gap-1 text-xs font-medium ${status.className}`}
                >
                  <StatusIcon className="h-3.5 w-3.5" />
                  {status.label}
                </span>

                {file.review?.comment && (
                  <span
                    className="max-w-xs truncate text-xs text-[#667085]"
                    title={file.review.comment}
                  >
                    “{file.review.comment}”
                  </span>
                )}

                {fileEditing && editable && !pending.length && canOpenInEditor(file.filename) && (
                  <button type="button" disabled={busy} className="text-xs font-semibold text-[#235c45]"
                    aria-label={`Edit ${file.original_name || "evidence"}`} onClick={() => setEditing(file)}>Edit</button>
                )}
                {editable && !pending.length && (
                  <button type="button" disabled={busy} className="text-xs font-semibold text-[#235c45]" onClick={() => choose(file.id)}>Replace</button>
                )}
                {editable && !pending.length && (
                  <button
                    type="button"
                    disabled={busy} onClick={() => remove(file.id)}
                    className="shrink-0 text-[#98A2B3] hover:text-red-500"
                    aria-label={`Remove ${
                      file.original_name || "evidence"
                    }`}
                    data-testid={`evidence-del-${file.id}`}
                  >
                    <X className="h-4 w-4" />
                  </button>
                )}
                <EditedNote edited={file.edited} href={change => resolveUploadUrl(change.file.url)}/>
              </div>
            );
          })}
        </div>
      )}

      {editing && <FileEditor<EvidenceFile> base={`/collaboration/${projectId}/files/${editing.id}`} file={editorFile(editing)}
        others={files.filter(f => f.id !== editing.id && canOpenInEditor(f.filename)).map(editorFile)} close={() => setEditing(null)}
        onSaved={saved => onChange?.(files.map(f => f.id === editing.id ? saved : f))}/>}

      {editable && (
        <>
          {pending.length > 0 && <div data-local-selection="" className="my-3 rounded-xl bg-[#f2f7f4] p-3">
            <strong className="text-sm">Local preview · not uploaded</strong>
            {pending.map((file, i) => <LocalPreview key={i} file={file}/>)}
            <button type="button" disabled={busy} onClick={() => choose(replaceId)}>Choose again</button>
            <button type="button" className="ml-4" disabled={busy} onClick={() => {setPending([]); setReplaceId(null);}}>Cancel</button>
          </div>}
          <input
            ref={inputRef}
            type="file"
            multiple
            hidden

            accept=".pdf,.doc,.docx,.xls,.xlsx,.csv,.png,.jpg,.jpeg,.webp,.dwg,.zip"
            data-testid={`evidence-input-${criterionId}`}
          />

          <button
            type="button"
            onClick={() => pending.length ? upload() : choose()}
            disabled={busy}
            className="inline-flex items-center gap-1.5 text-xs font-medium text-[#172033] hover:text-[#246447] disabled:cursor-not-allowed disabled:opacity-60"
            data-testid={`evidence-upload-${criterionId}`}
          >
            {busy ? (
              <Loader2 className="h-4 w-4 animate-spin" />
            ) : (
              <Upload className="h-4 w-4" />
            )}

            {busy ? "Working…" : pending.length ? (replaceId ? "Confirm replacement" : "Confirm upload") : "Upload"}
          </button>
        </>
      )}
    </div>
  );
}