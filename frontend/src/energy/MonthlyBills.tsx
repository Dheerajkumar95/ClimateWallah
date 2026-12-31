import type {BillData, BillPreview, EnergyAudit, EnergyBill, Run, TariffSlot} from '@/types/energy';
/** The editable copy of a bill. Fields are read by the names listed in groups. */
type BillValues = BillData & Record<string, string | number | TariffSlot[] | null | undefined>;
import {canEdit, billsSection} from './auditRights';
import React, {useCallback, useEffect, useRef, useState} from 'react';
import {CheckCircle2, FileText, Upload, X, Plus} from 'lucide-react';
import {api} from '@/lib/api';
import {monthLabel, money, number, pretty, download} from './energyUi';

const groups: [title: string, fields: string[]][] = [
  ['Bill identity', ['provider', 'tariff', 'account', 'meter', 'customer_name', 'bill_number', 'bill_date', 'due_date', 'period_start', 'period_end', 'issuer', 'supply_voltage', 'supply_type']],
  ['Energy & demand', ['kwh', 'kvah', 'contract_demand', 'recorded_demand', 'billed_demand', 'demand_unit', 'sanctioned_kw', 'contract_kva', 'pf', 'load_factor', 'meter_multiplier', 'wheeling_kwh', 'net_grid_kwh']],
  ['Charges & adjustments', ['payable', 'energy_charge', 'demand_charge', 'electricity_duty', 'fuel_adjustment', 'wheeling_charge', 'css', 'excess_demand_penalty', 'low_pf_surcharge', 'late_fee', 'rebate', 'arrears']],
];
const textFields = new Set(groups[0][1]);
const labels: Record<string, string> = {supply_voltage: 'Supply voltage (e.g. 230 V or 11 kV)', provider: 'Electricity provider', tariff: 'Tariff category', account: 'Consumer / account number', meter: 'Meter number', kwh: 'Energy (kWh)', kvah: 'Apparent energy (kVAh)', pf: 'Power factor (0–1)', load_factor: 'Load factor (0–1)', demand_unit: 'Comparable demand unit', payable: 'Total payable (₹)', sanctioned_kw: 'Sanctioned load (kW)', contract_kva: 'Contract demand (kVA)', css: 'Cross-subsidy charge (₹)'};

function BillEditor({bill, role, busy, run, base, onDirtyChange}: {bill: EnergyBill; role: string; busy?: boolean; run: Run; base: string; onDirtyChange?: (dirty: boolean) => void}) {
  const [data, setData] = useState<BillValues>({...bill.data, month: bill.month});
  const [basis, setBasis] = useState({sha256: bill.sha256, revision: bill.revision || 0});
  const [dirty, setDirty] = useState(false);
  const editable = role === 'client' || role === 'auditor';
  const change = (next: Partial<BillValues>) => {setData(current => ({...current, ...next})); setDirty(true); onDirtyChange?.(true);};
  useEffect(() => () => onDirtyChange?.(false), [onDirtyChange]);
  useEffect(() => {
    if (!dirty) {setData({...bill.data, month: bill.month}); setBasis({sha256: bill.sha256, revision: bill.revision || 0});}
  }, [bill, dirty]);
  const changedElsewhere = basis.sha256 !== bill.sha256 || basis.revision !== (bill.revision || 0);
  return <form className="ea-bill-editor" onSubmit={async event => {
    event.preventDefault();
    const result = await run(() => api.put(`${base}/bills/${bill.id}`, {data: {...data, month: bill.month}, sha256: basis.sha256, revision: basis.revision}), true, 'Bill values confirmed.');
    if (result?.ok) {setDirty(false); onDirtyChange?.(false);}
  }}>
    <div className="ea-panel-heading"><div><h3>{monthLabel(bill.month)} · Bill details</h3><p>{bill.extraction_status || 'Review the values against your original bill.'}</p></div>
      <span className={`ea-status ${bill.confirmed && !dirty ? 'is-complete' : 'is-pending'}`}>{dirty ? 'Unsaved changes' : bill.confirmed ? 'Confirmed' : 'Needs confirmation'}</span></div>
    {changedElsewhere && <div className="ea-warning" role="alert">This bill changed in another session. Your edits are still here. Copy any information you need, then reload the latest bill values.<button type="button" onClick={() => {if (window.confirm('Discard these unsaved edits and load the latest bill values?')) {setDirty(false); onDirtyChange?.(false);}}}>Reload bill values</button></div>}
    {groups.map(([groupTitle, fields], groupIndex) => <details className="ea-bill-field-group" key={groupTitle} open={groupIndex === 1}>
      <summary>{groupTitle}</summary><div className="ea-field-grid">{fields.map(field => <label key={field}>{labels[field] || pretty(field)}
        {field === 'demand_unit' ? <select disabled={!editable || busy} value={(data[field] || '') as string} onChange={e => change({[field]: e.target.value})}>
          <option value="">Unknown / mixed units</option><option>kVA</option><option>kW</option>
        </select> : <input readOnly={!editable} disabled={busy} type={textFields.has(field) ? 'text' : 'number'} min={textFields.has(field) ? undefined : 0}
          max={['pf', 'load_factor'].includes(field) ? 1 : undefined} step={textFields.has(field) ? undefined : 'any'} value={(data[field] ?? '') as string | number}
          onChange={e => change({[field]: e.target.value})}/>}
      </label>)}</div></details>)}
    <details className="ea-bill-field-group"><summary>Time-of-day slots</summary>
      <p>Copy the slot consumption and signed ₹/unit adjustment from the bill. Keep kWh and kVAh separate.</p>
      {(data.tod || []).map((slot, index) => <div className="ea-tod-row" key={index}>
        <div className="ea-field-grid">{(['label', 'start', 'end', 'unit', 'units', 'adjustment'] as const).map(field => <label key={field}>{field === 'adjustment' ? 'Adjustment (₹/unit)' : pretty(field)}
          {field === 'unit' ? <select disabled={!editable || busy} value={slot[field] || ''} onChange={e => change({tod: data.tod!.map((item, i) => i === index ? {...item, [field]: e.target.value} : item)})}><option value="">Select unit</option><option>kWh</option><option>kVAh</option></select>
            : <input readOnly={!editable} disabled={busy} type={['units', 'adjustment'].includes(field) ? 'number' : 'text'} step="any" min={field === 'units' ? 0 : undefined} value={slot[field] ?? ''}
              onChange={e => change({tod: data.tod!.map((item, i) => i === index ? {...item, [field]: e.target.value} : item)})}/>}
        </label>)}</div>{editable && <button type="button" disabled={busy} onClick={() => change({tod: data.tod!.filter((_, i) => i !== index)})}>Remove slot</button>}
      </div>)}
      {editable && <button type="button" disabled={busy || (data.tod || []).length >= 24} onClick={() => change({tod: [...(data.tod || []), {label: '', start: '', end: '', unit: '', units: '', adjustment: ''}]})}><Plus size={15}/> Add time slot</button>}
    </details>
    {bill.demand_verification && <p className="ea-field-help">Demand check: {pretty(bill.demand_verification.status)}. {bill.demand_verification.reason || bill.demand_verification.source || ''}</p>}
    {editable && <div className="ea-form-footer"><p>Confirm values only after checking the original bill.</p><button className="cw-primary" disabled={busy || changedElsewhere}><CheckCircle2 size={16}/> Confirm bill values</button></div>}
  </form>;
}

export default function MonthlyBills({audit, role, user, busy, run, onDirtyChange}: {audit: EnergyAudit; role: string; user?: {is_demo?: boolean} | null; busy?: boolean; run: Run; onDirtyChange?: (dirty: boolean) => void}) {
  const base = `/energy/audits/${audit.id}`;
  const mayEdit = canEdit(audit,role,billsSection);
  const allMonths = [...new Set([...(audit.expected || []), ...(audit.requests || []).flatMap(request => request.months || [])])].sort();
  const [selected, setSelected] = useState('');
  const [consent, setConsent] = useState(false);
  const [preview, setPreview] = useState<BillPreview | null>(null);
  const [localError, setLocalError] = useState('');
  const [editorDirty, setEditorDirty] = useState(false);
  const [workingMonth, setWorkingMonth] = useState('');
  const [editorEpoch, setEditorEpoch] = useState(0);
  const dialog = useRef<HTMLDivElement>(null);
  const updateDirty = useCallback((value: boolean) => {setEditorDirty(value); onDirtyChange?.(value);}, [onDirtyChange]);
  const selectedBill = (audit.bills || []).find(bill => bill.month === selected);
  const demo = user?.is_demo || audit.is_demo;
  const uploaded = (audit.bills || []).filter(bill => (audit.expected || []).includes(bill.month)).length;
  const confirmed = (audit.bills || []).filter(bill => bill.confirmed && (audit.expected || []).includes(bill.month)).length;
  useEffect(() => () => {if (preview?.url) URL.revokeObjectURL(preview.url);}, [preview]);
  useEffect(() => {
    if (!preview) return undefined;
    const previousFocus = document.activeElement as HTMLElement | null;
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const first = dialog.current?.querySelector('button'); first?.focus();
    function keyboard(event: KeyboardEvent) {
      if (event.key === 'Escape') {event.preventDefault(); setPreview(null);}
      if (event.key !== 'Tab') return;
      const elements = dialog.current?.querySelectorAll<HTMLElement>('button:not(:disabled),iframe,[tabindex="0"]');
      if (!elements?.length) return;
      const last = elements[elements.length - 1];
      if (event.shiftKey && document.activeElement === elements[0]) {event.preventDefault(); last.focus();}
      else if (!event.shiftKey && document.activeElement === last) {event.preventDefault(); elements[0].focus();}
    }
    document.addEventListener('keydown', keyboard);
    return () => {document.body.style.overflow = previousOverflow; document.removeEventListener('keydown', keyboard); previousFocus?.focus?.();};
  }, [preview]);
  function selectMonth(month: string) {
    if (selected === month) return;
    if (editorDirty && !window.confirm('You have unsaved bill edits. Leave this bill without saving?')) return;
    setEditorDirty(false); onDirtyChange?.(false); setSelected(month); setLocalError('');
  }
  async function upload(file: File, month: string, existing?: EnergyBill) {
    if (!file) return;
    if (!file.name.toLowerCase().endsWith('.pdf') || file.size > 10000000) {setLocalError('Choose a PDF bill of 10 MB or less.'); return;}
    if (existing && !window.confirm(`Replace the ${monthLabel(month)} bill? Its extracted values will need confirmation again.`)) return;
    if (editorDirty && !window.confirm('Replacing this bill will discard your unsaved bill edits. Continue?')) return;
    setLocalError(''); setWorkingMonth(month);
    const body = new FormData(); body.append('file', file); body.append('consent', String(consent && !demo));
    if (!existing) body.append('month', month);
    const result = await run(() => existing
      ? api.put(`${base}/bills/${existing.id}/file`, body, {timeout: 120000})
      : api.post(`${base}/bills`, body, {timeout: 120000}), true, 'Bill uploaded. Review and confirm the extracted values.');
    setWorkingMonth('');
    if (result?.ok) {setEditorDirty(false); onDirtyChange?.(false); setEditorEpoch(value => value + 1); setSelected(month);}
  }
  async function openOriginal(bill: EnergyBill) {
    const result = await run(() => api.get<Blob>(`${base}/bills/${bill.id}/file`, {responseType: 'blob'}), false, '');
    if (result?.ok) setPreview({url: URL.createObjectURL(result.value!.data), blob: result.value!.data, month: bill.month});
  }
  return <section className="ea-bills">
    <div className="ea-panel-heading"><div><h2>Monthly electricity bills</h2><p>Upload each month, check the extracted values, and confirm them for analysis.</p></div>
      <span className="ea-status">{confirmed}/{(audit.expected || []).length || 12} confirmed</span></div>
    <div className="ea-bills-progress"><progress aria-label="Confirmed monthly bills" max={(audit.expected || []).length || 12} value={confirmed}/><span>{confirmed} confirmed · {uploaded - confirmed} to verify · {Math.max(0, (audit.expected || []).length - uploaded)} missing</span></div>
    {mayEdit && role === 'client' && !audit.shared_access && <div className="ea-upload-consent">
      {demo ? <p>Demo bills use local extraction. You can review and confirm every value.</p>
        : <label className="cw-check"><input type="checkbox" checked={consent} disabled={busy} onChange={event => setConsent(event.target.checked)}/> Use the configured AI service to read uploaded bills. Files will be sent for external processing.</label>}
    </div>}
    {localError && <p className="cw-error" role="alert">{localError}</p>}
    {!allMonths.length ? <div className="ea-empty"><FileText size={28}/><h3>Select an audit period first</h3><p>Save the first building-data step to create your 12 monthly bill slots.</p></div>
      : <div className="ea-month-grid">{allMonths.map(month => {
        const bill = (audit.bills || []).find(item => item.month === month);
        const processing = workingMonth === month;
        return <article className={`ea-month-card ${selected === month ? 'is-selected' : ''}`} key={month}>
          <button type="button" className="ea-month-select" onClick={() => selectMonth(month)} disabled={busy} aria-pressed={selected === month}>
            <span className="ea-month-icon">{bill?.confirmed ? <CheckCircle2 size={20}/> : <FileText size={20}/>}</span><strong>{monthLabel(month)}</strong>
            <span className={`ea-status ${bill?.confirmed ? 'is-complete' : bill ? 'is-pending' : ''}`}>{processing ? 'Processing…' : bill?.confirmed ? 'Confirmed' : bill ? 'Review values' : 'Missing'}</span>
          </button>
          {bill && <div className="ea-month-values"><span>{number(bill.data?.kwh)} kWh</span><span>{money(bill.data?.payable)}</span></div>}
          {mayEdit && <label className="ea-file-button"><Upload size={14}/>{bill ? 'Replace PDF' : 'Upload PDF'}<input aria-label={`${bill ? 'Replace' : 'Upload'} bill for ${monthLabel(month)}`} type="file" accept="application/pdf,.pdf" disabled={busy} onChange={event => {upload(event.target.files![0], month, bill); event.target.value = '';}}/></label>}
          {bill && <button type="button" className="ea-text-button" disabled={busy} onClick={() => openOriginal(bill)}>View original</button>}
        </article>;
      })}</div>}
    {selectedBill && <BillEditor key={`${selectedBill.id}-${editorEpoch}`} bill={selectedBill} role={mayEdit ? role : 'viewer'} busy={busy} run={run} base={base}
      onDirtyChange={updateDirty}/>}
    {selected && !selectedBill && <div className="ea-inline-info"><Upload size={19}/><span>{monthLabel(selected)} is waiting for a bill. Upload its PDF using the month card.</span></div>}
    {preview && <div className="ea-modal-backdrop" role="presentation"><section ref={dialog} className="ea-pdf-dialog" role="dialog" aria-modal="true" aria-label={`Original bill for ${monthLabel(preview.month)}`}>
      <header><h2>{monthLabel(preview.month)} · Original bill</h2><button type="button" aria-label="Close original bill" onClick={() => setPreview(null)}><X size={20}/></button></header>
      <iframe title={`Bill ${preview.month}`} src={preview.url}/><footer><p>If your browser cannot display the PDF, download the original.</p><button type="button" onClick={() => download(preview.blob, `electricity-bill-${preview.month}.pdf`)}>Download original</button></footer>
    </section></div>}
  </section>;
}
