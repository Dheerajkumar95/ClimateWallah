import type {EnergyAudit, EnergyDocument, Run} from '@/types/energy';
import {canEdit, documentsSection} from './auditRights';
import React, {useState} from 'react';
import {ask} from '@/theme/ask';
import {FileText, Paperclip, Trash2} from 'lucide-react';
import {API, api} from '@/lib/api';
import {canOpenInEditor, fileEditing} from '@/components/files/editing';
import EditedNote from '@/components/files/EditedNote';
import FileEditor from '@/components/files/FileEditor';
import {dateLabel, download} from './energyUi';

export default function EnergyDocuments({audit, role, run, busy}: {audit: EnergyAudit; role: string; run: Run; busy?: boolean}) {
  const [label, setLabel] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [error, setError] = useState('');
  const [reset, setReset] = useState(0);
  const [editing, setEditing] = useState<EnergyDocument | null>(null);
  const base = `/energy/audits/${audit.id}`;
  const documents = audit.documents || [];
  return <section className="ea-document-panel"><div className="ea-group-heading"><h3>Supporting documents</h3><p>Attach the drawings, equipment sheets and evidence listed in your checklist.</p></div>
    {error && <p className="cw-error" role="alert">{error}</p>}
    {canEdit(audit,role,documentsSection) && <form className="ea-document-upload" onSubmit={async event => {
      event.preventDefault(); setError('');
      if (!file || file.size > 10000000 || !/\.(pdf|png|jpe?g)$/i.test(file.name)) {setError('Choose a PDF, PNG or JPEG file of 10 MB or less.'); return;}
      const body = new FormData(); body.append('file', file); body.append('label', label.trim() || file.name);
      const result = await run(() => api.post(`${base}/documents`, body), true, 'Document attached.');
      if (result?.ok) {setFile(null); setLabel(''); setReset(value => value + 1);}
    }}><label>Document name<input value={label} onChange={e => setLabel(e.target.value)} maxLength={150} placeholder="For example, architectural floor plan"/></label>
      <label>PDF or image<input key={reset} type="file" accept=".pdf,.png,.jpg,.jpeg" onChange={e => setFile(e.target.files![0] || null)} required/></label>
      <button disabled={!file || busy}><Paperclip size={16}/> Attach document</button></form>}
    {!documents.length ? <p>No supporting documents attached yet.</p> : <ul className="ea-document-list">{documents.map(document => <li key={document.id}>
      <FileText size={19}/><div><strong>{document.label || document.filename}</strong><p>{document.filename} · {dateLabel(document.created_at)}</p></div>
      <button type="button" disabled={busy} onClick={() => run(async () => download((await api.get(`${base}/documents/${document.id}/file`, {responseType: 'blob'})).data, document.filename || 'supporting-document.pdf'), false, '')}>Open / download</button>
      {fileEditing && canEdit(audit,role,documentsSection) && canOpenInEditor(document.filename) && <button type="button" disabled={busy} aria-label={`Edit ${document.label || document.filename}`} onClick={() => setEditing(document)}>Edit</button>}
      {canEdit(audit,role,'remove_documents') && <button type="button" className="ea-icon-button" aria-label={`Remove ${document.label || document.filename}`} disabled={busy} onClick={async () => {if (await ask({title: 'Remove this document?', message: `${document.label || document.filename} will be removed from the audit.`, action: 'Remove document', danger: true})) run(() => api.delete(`${base}/documents/${document.id}`), true, 'Document removed.');}}><Trash2 size={16}/></button>}
      <EditedNote edited={document.edited} href={(_, version) => `${API}${base}/documents/${document.id}/file?version=${version}`}/>
    </li>)}</ul>}
    {editing && <FileEditor base={`${base}/documents/${editing.id}`} file={{id: editing.id, name: editing.filename, edited: editing.edited}} close={() => setEditing(null)}
      others={documents.filter(d => d.id !== editing.id && canOpenInEditor(d.filename)).map(d => ({id: d.id, name: d.filename}))}
      onSaved={() => {run(async () => undefined, true, '');}}/>}
  </section>;
}
