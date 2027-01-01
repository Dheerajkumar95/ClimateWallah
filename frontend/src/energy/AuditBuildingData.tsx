import type {AuditForm, EnergyAudit, FormSchema, Run} from '@/types/energy';
import {canEdit} from './auditRights';
import React, {useEffect, useState} from 'react';
import {CheckCircle2, Pencil, Circle} from 'lucide-react';
import {api} from '@/lib/api';
import EnergyFormFields from './EnergyFormFields';
import EnergyDocuments from './EnergyDocuments';
import {errorMessage} from './energyUi';

export default function AuditBuildingData({audit, schema, role, onEdit, run, busy}: {audit: EnergyAudit; schema: FormSchema; role: string; onEdit: (sectionId: string) => void; run: Run; busy?: boolean}) {
  const [form, setForm] = useState<AuditForm | null>(null);
  const [active, setActive] = useState(schema.sections?.[0]?.id);
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    let live = true; setError('');
    api.get(`/energy/audits/${audit.id}/form`).then(({data}) => {if (live) setForm(data);}).catch(e => {if (live) setError(errorMessage(e));});
    return () => {live = false;};
  }, [audit.id, audit.form?.revision, retry]);
  const section = schema.sections.find(item => item.id === active) || schema.sections[0];
  const saved = form?.sections?.[section?.id];
  if (error) return <div className="cw-card"><p role="alert" className="cw-error">{error}</p><button type="button" onClick={() => setRetry(value => value + 1)}>Retry building data</button></div>;
  if (!form || !section) return <p role="status">Loading building data…</p>;
  return <div className="ea-building-layout"><label className="ea-step-jump">Go to section
      <select value={section.id} onChange={event => setActive(event.target.value)}>{schema.sections.map((item, index) =>
        <option key={item.id} value={item.id}>{index + 1}. {item.title}{form.sections?.[item.id]?.complete ? ' ✓' : ''}</option>)}</select></label>
    <nav aria-label="Building data sections" className="ea-building-nav">{schema.sections.map(item => <button key={item.id} className={section.id === item.id ? 'is-current' : ''} aria-pressed={section.id === item.id} onClick={() => setActive(item.id)}>
    {form.sections?.[item.id]?.complete ? <CheckCircle2 size={16}/> : <Circle size={16}/>}<span>{item.title}</span></button>)}</nav>
    <section className="cw-card ea-building-section"><div className="ea-panel-heading"><div><span className="ea-status">{saved?.complete ? 'Complete' : 'In progress'} · Section {schema.sections.indexOf(section) + 1} of {schema.sections.length}</span><h2>{section.title}</h2><p>{section.description}</p></div>{canEdit(audit,role,section.id) && <button onClick={() => onEdit(section.id)}><Pencil size={15}/> Edit section</button>}</div>
      {saved?.not_applicable ? <div className="ea-inline-info"><span><strong>Not applicable to this building</strong><p>{saved.notes}</p></span></div>
        : <EnergyFormFields key={section.id} section={section} cells={saved?.cells || {}} calculated={form.calculated?.[section.id]} readOnly periods={form.expected || audit.expected} bills={audit.bills}/>}
      {!saved?.not_applicable && saved?.notes && <div className="ea-section-notes"><h3>Section notes</h3><p>{saved.notes}</p></div>}
      {section.id === '12_Document_Checklist' && <EnergyDocuments audit={audit} role={role} run={run} busy={busy}/>}
    </section>
  </div>;
}
