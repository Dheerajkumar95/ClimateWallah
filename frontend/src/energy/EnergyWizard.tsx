import {askDiscard} from '@/theme/ask';
import type {SectionEntry, AuditForm, Cells, EnergyAudit, FormSchema, Run} from '@/types/energy';
import type { ApiFailure } from "@/lib/api";
import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {Check, CheckCircle2, Save, Circle, AlertCircle} from 'lucide-react';
import {api} from '@/lib/api';
import EnergyFormFields from './EnergyFormFields';
import MonthlyBills from './MonthlyBills';
import EnergyDocuments from './EnergyDocuments';
import {errorMessage} from './energyUi';

export default function EnergyWizard({audit, schema, user, role, run, busy, onClose, onFinish, onDirtyChange, initialStep}: {audit: EnergyAudit; schema: FormSchema; user?: {is_demo?: boolean} | null; role: string; run: Run; busy?: boolean; onClose: () => void; onFinish: () => void; onDirtyChange?: (dirty: boolean) => void; initialStep?: string}) {
  const [form, setForm] = useState<AuditForm | null>(null);
  const [sectionId, setSectionId] = useState('');
  const [cells, setCells] = useState<Cells>({});
  const [notes, setNotes] = useState('');
  const [notApplicable, setNotApplicable] = useState(false);
  const [period, setPeriod] = useState(audit.start || '');
  const [dirty, setDirty] = useState(false);
  const [billDirty, setBillDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [loadVersion, setLoadVersion] = useState(0);
  const heading = useRef<HTMLHeadingElement>(null);
  const sections = useMemo(() => schema?.sections || [], [schema]);
  const index = sections.findIndex(section => section.id === sectionId);
  const section = sections[index];
  const locked = busy || saving;
  const base = `/energy/audits/${audit.id}`;
  const loadSection = useCallback((nextForm: AuditForm, id: string) => {
    const saved = nextForm.sections?.[id] || {};
    setSectionId(id); setCells({...sections.find(item => item.id === id)?.defaults, ...saved.cells}); setNotApplicable(!!saved.not_applicable); setNotes(saved.notes || ''); setDirty(false); setBillDirty(false);
  }, [sections]);
  useEffect(() => {
    let live = true; setError(''); setForm(null);
    api.get(`${base}/form`).then(({data}) => {
      if (!live) return;
      setForm(data); setPeriod(data.start || '');
      const target = sections.some(item => item.id === initialStep) ? initialStep : sections.find(item => item.id === data.current_section)?.id || sections[0]?.id;
      loadSection(data, target!);
    }).catch(e => {if (live) setError(errorMessage(e));});
    return () => {live = false;};
  }, [base, loadVersion, initialStep, loadSection, sections]);
  useEffect(() => {onDirtyChange?.(dirty || billDirty); return () => onDirtyChange?.(false);}, [dirty, billDirty, onDirtyChange]);
  const changeCells = (updates: Cells) => {setCells(current => ({...current, ...updates})); setDirty(true); setNotice('');};
  async function navigate(id: string) {
    if (locked || id === sectionId) return;
    if ((dirty || billDirty) && !await askDiscard('This section has unsaved changes. Leave without saving?')) return;
    setError(''); setNotice(''); loadSection(form!, id); heading.current?.focus();
  }
  async function save(complete?: boolean) {
    if (saving || busy || !section) return;
    if (billDirty) {setError('Confirm or discard the unsaved bill edits before saving this step.'); return;}
    setSaving(true); setError(''); setNotice('');
    const nextId = complete && index < sections.length - 1 ? sections[index + 1].id : sectionId;
    try {
      const payload: SectionEntry & {revision: number; current_section: string; start?: string | null} = {cells: notApplicable ? {} : cells, notes, not_applicable: notApplicable, complete, revision: form!.revision, current_section: nextId};
      if (section.id === '1_Project_Site') payload.start = period || null;
      const {data} = await api.put(`${base}/form/${encodeURIComponent(section.id)}`, payload);
      setForm(data); setDirty(false); onDirtyChange?.(false);
      if (complete && index === sections.length - 1) {await onFinish(); return;}
      loadSection(data, nextId); setNotice(complete ? 'Section saved. Continue with the next step.' : 'Draft saved. You can return to it later.');
      if (complete) heading.current?.focus();
    } catch (e) {
      setError((e as ApiFailure).response?.status === 409 ? 'This audit changed in another session. Your entries are still here. Copy any unsaved changes, then reload the latest draft before saving again.' : errorMessage(e));
    } finally {setSaving(false);}
  }
  if (!form) return <div className="cw-card">{error ? <><p role="alert" className="cw-error">{error}</p><button onClick={() => setLoadVersion(value => value + 1)}>Retry loading draft</button></> : <p role="status">Loading your saved draft…</p>}</div>;
  if (!section) return <p className="cw-error" role="alert">The saved section could not be opened. Return to the audit and try again.</p>;
  const count = sections.filter(item => form.sections?.[item.id]?.complete).length;
  const finalStep = section.id === '11_Energy_Bills';
  return <div className="ea-wizard">
    <aside className="ea-step-sidebar"><div className="ea-step-summary"><span>Audit details</span><strong>{count} of {sections.length} complete</strong><progress max={sections.length} value={count}/></div>
      <label className="ea-step-jump">Go to step
        <select disabled={locked} value={sectionId} onChange={event => navigate(event.target.value)}>{sections.map((item, itemIndex) =>
          <option key={item.id} value={item.id}>{itemIndex + 1}. {item.title}{form.sections?.[item.id]?.complete ? ' ✓' : ''}</option>)}</select></label>
      <nav aria-label="Audit form steps"><ol>{sections.map((item, itemIndex) => {
        const complete = form.sections?.[item.id]?.complete;
        return <li key={item.id}><button type="button" disabled={locked} className={sectionId === item.id ? 'is-current' : ''} aria-current={sectionId === item.id ? 'step' : undefined} onClick={() => navigate(item.id)}>
          <span className={`ea-step-number ${complete ? 'is-complete' : ''}`}>{complete ? <Check size={14}/> : String(itemIndex + 1).padStart(2, '0')}</span><span>{item.title}</span>
        </button></li>;
      })}</ol></nav>
      <p>Save each section as you go. Completed sections can be edited later.</p>
    </aside>
    <div className="ea-wizard-content">
      <header className="ea-step-heading"><div><span className="cw-eyebrow">Step {index + 1} of {sections.length}</span><h2 ref={heading} tabIndex={-1}>{section.title}</h2><p>{section.description}</p></div>
        <span className={`ea-status ${dirty || billDirty ? 'is-pending' : form.sections?.[sectionId]?.complete ? 'is-complete' : ''}`}>{dirty || billDirty ? <><Circle size={12}/> Unsaved changes</> : form.sections?.[sectionId]?.complete ? <><CheckCircle2 size={14}/> Complete</> : 'Draft'}</span></header>
      {error && <div className="cw-error" role="alert"><AlertCircle size={17}/><span>{error}</span>{error.startsWith('This audit changed') && <button type="button" onClick={async () => {if (await askDiscard('Reload the latest draft? Your unsaved changes will be discarded.', 'Reload draft')) setLoadVersion(value => value + 1);}}>Reload draft</button>}</div>}
      {notice && <p className="cw-notice" role="status">{notice}</p>}
      {form.migration_notes?.filter(item => item.section_id === sectionId).map((item,index) => <p className="ea-warning" key={index}>{item.message}</p>)}
      {section.id === '1_Project_Site' && <div className="ea-period-field"><label><span>First month of the 12-month audit period <span className="ea-required">*</span></span><input type="month" aria-label="First month of audit period" value={period} disabled={locked || form.bill_period_locked || !!audit.bills?.length} onChange={event => {setPeriod(event.target.value); setDirty(true);}}/></label><p>{form.bill_period_locked || audit.bills?.length ? 'The audit period is fixed once bill upload begins. Retry uploads for this period, or create a separate audit for another period.' : 'Each bill will belong to its exact month and year. Save this step before uploading bills.'}</p></div>}
      {section.allow_not_applicable && !finalStep && <div className="ea-na-control"><label className="cw-check"><input type="checkbox" disabled={locked} checked={notApplicable} onChange={event => {setNotApplicable(event.target.checked); setDirty(true);}}/> This section does not apply to this building</label>
        {notApplicable && <label><span>Reason <span className="ea-required">*</span></span><textarea value={notes} disabled={locked} onChange={event => {setNotes(event.target.value); setDirty(true);}} placeholder="Explain why this section does not apply." maxLength={2000}/></label>}</div>}
      <fieldset disabled={locked} className="ea-fieldset">
        {finalStep ? <MonthlyBills audit={{...audit, start: form.start, expected: form.expected || audit.expected}} role={role} user={user} busy={locked} run={run} onDirtyChange={setBillDirty}/>
          : !notApplicable && <EnergyFormFields key={section.id} section={section} cells={cells} calculated={form.calculated?.[sectionId]} onChange={changeCells}/>}
        {section.id === '12_Document_Checklist' && <EnergyDocuments audit={audit} role={role} run={run} busy={locked}/>}
        {finalStep && <details className="ea-bill-field-group"><summary>Additional energy data: DG, solar & utilities</summary><p>Grid consumption, demand, power factor and bill amount come from the confirmed bills above. Enter supporting DG, solar and utility data where available.</p><EnergyFormFields section={section} cells={cells} calculated={form.calculated?.[sectionId]} onChange={changeCells} periods={form.expected || audit.expected} bills={audit.bills}/></details>}
        {!notApplicable && <label className="ea-section-notes">Section notes<textarea value={notes} maxLength={2000} onChange={event => {setNotes(event.target.value); setDirty(true);}} placeholder="Add any context or information still to be checked."/></label>}
      </fieldset>
      <footer className="ea-wizard-footer"><div><button type="button" disabled={locked} onClick={() => index > 0 ? navigate(sections[index - 1].id) : onClose()}>Back</button><span>{saving ? 'Saving…' : dirty || billDirty ? 'Changes have not been saved' : 'Saved draft'}</span></div>
        <div><button type="button" disabled={locked} onClick={() => save(false)}><Save size={16}/> Save draft</button><button type="button" className="cw-primary" disabled={locked} onClick={() => save(true)}>{index === sections.length - 1 ? 'Save & finish' : 'Save & next'}</button></div></footer>
    </div>
  </div>;
}
