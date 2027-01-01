import React, {useRef, useState} from "react";
import {CheckCircle2, FileText, Loader2, Trash2, UploadCloud} from "lucide-react";
import {toast} from "sonner";
import {API, api, apiError} from "@/lib/api";
import {Input} from "./parts";
import MaskPhoto from "./MaskPhoto";
import {day, IDENTITIES, identityNumber, spaced, validAadhaar, type KycDocument, type KycField, type KycForm} from "./kyc";

const DOCUMENTS = ".pdf,.png,.jpg,.jpeg,.webp";

/** One document of the form: the values that belong to it, the file and what the administrator said about it. */
export default function DocumentCard({field, paper, locked, needed, changed}: {field: KycField; paper?: KycDocument; locked: boolean; needed: boolean; changed: (form: KycForm) => void}) {
  const input = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);
  const [type, setType] = useState(paper?.identity_type || "aadhaar");
  const [number, setNumber] = useState(paper?.number || "");
  const [expiry, setExpiry] = useState(paper?.expires_on || "");
  const [hidden, setHidden] = useState(false);
  const [mask, setMask] = useState<File | null>(null);
  const identity = field.id === "identity", aadhaar = identity && type === "aadhaar";
  const kept = locked || paper?.mark === "ok";

  function ready() {
    if (aadhaar && !validAadhaar(number)) return "Type all 12 digits of the Aadhaar number. Check them for a typing mistake.";
    if (identity && !aadhaar && number.replace(/[^A-Za-z0-9]/g, "").length < 4) return "Type the number of the document first.";
    if (field.details && !number.trim()) return "Type the certificate number first.";
    return "";
  }
  async function send(file: File, masked: boolean) {
    setBusy(true);
    try {
      const body = new FormData();
      body.append("field", field.id);
      body.append("file", file);
      if (identity) {
        // The full number never leaves the browser.
        body.append("identity_type", type);
        body.append("number", number.replace(/[^A-Za-z0-9]/g, "").slice(-4));
        body.append("masked", String(masked));
      } else if (field.details) {
        body.append("number", number.trim());
        body.append("expires_on", expiry);
      }
      changed((await api.post("/professional/kyc/documents", body)).data);
      toast.success(`${field.label} uploaded`);
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  function choose(file?: File) {
    if (input.current) input.current.value = "";
    if (!file) return;
    if (file.size > 15728640) { toast.error("The file is larger than 15 MB."); return; }
    if (aadhaar && !hidden && /\.pdf$/i.test(file.name)) {
      toast.error("Tick the box first: a PDF must already have the first 8 digits hidden. A photo can be covered here.");
      return;
    }
    if (aadhaar && !hidden) setMask(file); else send(file, aadhaar);
  }
  async function remove() {
    setBusy(true);
    try { changed((await api.delete(`/professional/kyc/documents/${field.id}`)).data); }
    catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }

  return <div className={`kyc-document${paper?.mark === "redo" ? " kyc-redo" : ""}`} role="group" aria-label={field.label}>
    <div className="kyc-document-head"><strong>{field.label}{needed && <b aria-label="mandatory"> *</b>}</strong>
      {paper?.mark === "ok" && <span className="kyc-status kyc-good"><CheckCircle2 size={14}/> Accepted</span>}</div>
    {field.help && !kept && <p className="kyc-note">{field.help}</p>}
    {paper?.mark === "redo" && <p role="alert" className="kyc-warning">New copy needed: {paper.note}</p>}
    {!kept && identity && <div className="kyc-grid">
      <Input label="Document"><select className="cw-input" value={type} onChange={e => {setType(e.target.value); setNumber(""); setHidden(false);}}>
        {Object.entries(IDENTITIES).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></Input>
      <Input label={aadhaar ? "Aadhaar number, all 12 digits" : "Document number"} inputMode={aadhaar ? "numeric" : "text"} autoComplete="off" value={number} maxLength={aadhaar ? 14 : 30}
        onChange={e => setNumber(aadhaar ? spaced(e.target.value) : e.target.value.toUpperCase())}
        aria-invalid={aadhaar && number.length === 14 && !validAadhaar(number)}
        help={aadhaar && number.length === 14 && !validAadhaar(number) ? "This number has a typing mistake." : "Only the last 4 characters are sent and stored."}/>
    </div>}
    {!kept && aadhaar && <label className="kyc-check"><input type="checkbox" checked={hidden} onChange={e => setHidden(e.target.checked)}/>
      <span>My file already shows only the last 4 digits. Without this tick you can cover the first 8 digits of a photo here.</span></label>}
    {!kept && field.details && <div className="kyc-grid">
      <Input label="Certificate number" value={number} maxLength={80} onChange={e => setNumber(e.target.value)}/>
      <Input label="Valid until (if it expires)" type="date" value={expiry} onChange={e => setExpiry(e.target.value)}/>
    </div>}
    {paper && <p className="kyc-file"><FileText size={16}/> <a href={`${API}/professional/kyc/documents/${paper.id}`} target="_blank" rel="noreferrer">{paper.original_name}</a>
      <small>{[paper.identity_label && `${paper.identity_label} ${identityNumber(paper)}`, paper.number && `No. ${paper.number}`, paper.expires_on && `Valid until ${day(paper.expires_on)}`].filter(Boolean).join(" · ")}</small></p>}
    {!kept && <div className="kyc-actions">
      <button type="button" className="cw-control cw-control-secondary" disabled={busy} aria-label={`${paper ? "Replace" : "Upload"} ${field.label}`}
        onClick={() => {const missing = ready(); if (missing) toast.error(missing); else input.current?.click();}}>
        {busy ? <Loader2 className="animate-spin"/> : <UploadCloud/>} {paper ? "Replace file" : "Choose file"}</button>
      {paper && !needed && <button type="button" className="cw-control cw-control-ghost" disabled={busy} aria-label={`Remove ${field.label}`} onClick={remove}><Trash2/> Remove</button>}
      <input ref={input} type="file" hidden data-testid={`file-${field.id}`} accept={field.id === "photo" ? ".png,.jpg,.jpeg,.webp" : DOCUMENTS} onChange={e => choose(e.target.files?.[0])}/>
    </div>}
    {!paper && kept && <p className="kyc-note">Not uploaded.</p>}
    {mask && <MaskPhoto file={mask} close={() => setMask(null)} done={file => {setMask(null); send(file, true);}}/>}
  </div>;
}
