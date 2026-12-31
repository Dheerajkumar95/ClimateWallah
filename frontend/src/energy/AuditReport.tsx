import type {EnergyAudit, Run} from '@/types/energy';
import {useServiceCheckout} from "@/workspace/ServiceCheckout";
import React, {useState} from 'react';
import {FileCheck2, Download, Sparkles, AlertCircle, Send, CheckCircle2} from 'lucide-react';
import {api} from '@/lib/api';
import {dateLabel, money, number, pretty, download} from './energyUi';

export default function AuditReport({audit, role, user, run, busy, onContinue}: {audit: EnergyAudit; role: string; user?: {id?: string; is_demo?: boolean} | null; run: Run; busy?: boolean; onContinue?: () => void}) {
  const checkout = useServiceCheckout(audit.id);
  const [consent, setConsent] = useState(false);
  const [headroom, setHeadroom] = useState<string>('25');
  const [shift, setShift] = useState('20');
  const report = audit.report || {status: 'not_generated'};
  const ready = report.status === 'ready';
  const stale = report.status === 'stale';
  const generating = report.status === 'generating';
  const completeBills = (audit.expected || []).length === 12 && (audit.bills || []).filter(bill => bill.confirmed && audit.expected!.includes(bill.month)).length === 12;
  const completeForm = audit.workflow_version !== 2 || audit.form_progress?.completed === audit.form_progress?.total && audit.form_progress?.total! > 0;
  const canGenerate = completeBills && completeForm;
  const mayGenerate = role === 'client' || role === 'auditor';
  const demo = user?.is_demo || audit.is_demo;
  const summary = report.summary || {};
  const aiReady = report.ai?.status === 'ready' || report.ai?.status === 'generated' || report.ai?.status === 'completed';
  const base = `/energy/audits/${audit.id}`;
  return <div className="ea-report-stack"><section className="cw-card ea-report-controls"><div className="ea-panel-heading"><div><h2>AI analysis & report</h2><p>Building data · {completeForm ? 'Complete' : 'Incomplete'}　 Bills · {completeBills ? 'Confirmed' : 'Incomplete'}</p>
      <span className="ea-status">{generating ? 'Generating' : stale ? 'Update required' : ready ? 'Report ready' : canGenerate ? 'Ready to generate' : 'Waiting for inputs'}</span></div><FileCheck2 size={26}/></div>
    {!canGenerate && <div className="ea-inline-info"><AlertCircle size={20}/><div><strong>Complete the audit inputs first</strong><p>{!completeForm ? 'Finish all building-data sections and confirm the twelve monthly bills.' : 'Upload and confirm all twelve monthly bills for the same electricity account.'}</p>{role === 'client' && <button type="button" onClick={onContinue}>Continue audit details</button>}</div></div>}
    {stale && <p className="ea-warning" role="status">The inputs have changed since this report was generated. Generate a new report before downloading or relying on these results.</p>}
    {generating && <p className="cw-notice" role="status">Your report is being generated. This page will update when it is ready.</p>}
    {mayGenerate && <><div className="ea-analysis-options"><label>Demand headroom (%)<input type="number" min="10" max="100" step="1" value={headroom} disabled={busy || generating} onChange={event => setHeadroom(event.target.value)}/><span className="ea-field-help">Scenario margin above the observed annual peak; verify future load before acting.</span></label>
      <label>Peak-slot load to shift (%)<input type="number" min="1" max="100" step="1" value={shift} disabled={busy || generating} onChange={event => setShift(event.target.value)}/><span className="ea-field-help">A planning scenario for flexible loads. It does not assume all usage can move.</span></label></div>
    {demo ? <p className="ea-field-help">Demo accounts generate a calculation report from confirmed inputs. External AI is disabled for demo data.</p>
      : <label className="cw-check"><input type="checkbox" checked={consent} disabled={busy || generating} onChange={event => setConsent(event.target.checked)}/> Add an explanation using the configured AI service. Assessment information will be sent for external processing.</label>}</>}
    {!mayGenerate && !ready && <p>The client or assigned auditor can generate the report when the audit data is complete.</p>}
    <div className="ea-report-actions">{mayGenerate && <button type="button" className="cw-primary" disabled={!canGenerate || busy || generating || !headroom || !shift || Number(headroom) < 10 || Number(headroom) > 100 || Number(shift) <= 0 || Number(shift) > 100}
      onClick={() => run(() => api.post(`${base}/analysis/generate`, {consent: consent && !demo, headroom_fraction: Number(headroom) / 100, tod_shift_fraction: Number(shift) / 100}, {timeout: 120000}), true, 'Report generated. Review the findings and evidence below.')}><Sparkles size={17}/>{busy ? 'Working…' : ready || stale ? 'Generate updated report' : 'Generate analysis & report'}</button>}
      {ready && <button type="button" disabled={busy} onClick={() => run(async () => download((await api.get(`${base}/analysis/pdf`, {responseType: 'blob'})).data, `energy-audit-${audit.start || audit.id}.pdf`), false, '')}><Download size={17}/> Download report</button>}
    </div>
    {report.generated_at && <p className="ea-field-help">Generated {dateLabel(report.generated_at)} · {aiReady ? 'AI explanation with verified calculations' : 'Calculation report'} · {pretty(report.status)}</p>}
    {report.ai?.message && <p className={report.ai.status === 'failed' ? 'ea-warning' : 'ea-field-help'}>{report.ai.message}</p>}
  </section>
    {(ready || stale) && <div className={stale ? 'ea-stale-results' : ''}>
      <div className="ea-results-summary">{[['Confirmed bills', summary.confirmed_bills ?? 0], ['Annual electricity', `${number(summary.total_kwh)} kWh`], ['Confirmed bill total', money(summary.total_payable)], ['Energy intensity', summary.epi_screening == null ? 'Not available' : `${number(summary.epi_screening)} kWh/m²`]].map(([label, value]) => <div key={label}><span>{label}</span><strong>{value}</strong></div>)}</div>
      {(report.narrative || report.ai?.summary) && <section className="cw-card"><h2>AI explanation</h2><p className="ea-long-copy">{typeof report.narrative === 'string' ? report.narrative : report.narrative?.summary || report.ai?.summary || ''}</p>{report.narrative?.next_steps?.length! > 0 && <ul className="ea-missing-info">{report.narrative!.next_steps!.map((step,index)=><li key={index}>{step}</li>)}</ul>}</section>}
      <section className="cw-card"><div className="ea-panel-heading"><div><h2>Recommendations</h2><p>Each finding shows its evidence, missing information and any calculated scenario.</p></div></div>
        {(report.recommendations || []).map((recommendation, index) => <article className="ea-recommendation" key={`${recommendation.kind}-${index}`}><div className="ea-panel-heading"><h3>{recommendation.title}</h3><span className={`ea-status ${recommendation.status === 'scenario' ? 'is-complete' : ''}`}>{pretty(recommendation.status)}</span></div>
          <p>{recommendation.detail}</p>{recommendation.proposed_contract != null && <div className="ea-proposed-demand"><span>Demand scenario</span><strong>{number(recommendation.proposed_contract)} {recommendation.unit}</strong></div>}
          {recommendation.estimated_saving_inr != null && <div className="ea-estimate"><span>Estimated saving for {recommendation.period === 'historical_12_month_scenario' ? 'the historical 12-month scenario' : 'the covered months'}</span><strong>{money(recommendation.estimated_saving_inr)}</strong></div>}
          {recommendation.evidence?.length! > 0 && <details className="ea-evidence"><summary>View supporting evidence</summary><ul>{recommendation.evidence!.map((evidence, i) => <li key={i}>{typeof evidence === 'string' ? evidence : evidence.detail || evidence.label || ''}</li>)}</ul></details>}
        </article>)}
        {!report.recommendations?.length && <p>No recommendations were generated for the supplied data.</p>}
      </section>
      {report.missing_information?.length! > 0 && <section className="cw-card"><h2>Information still needed</h2><ul className="ea-missing-info">{report.missing_information!.map((item, index) => <li key={index}>{typeof item === 'string' ? item : item.detail || item.message}</li>)}</ul></section>}
      {report.assumptions && <section className="cw-card"><h2>Method & assumptions</h2><p>Demand headroom: {number(report.assumptions.demand_headroom_fraction!*100)}%. Flexible time-slot shift: {number(report.assumptions.tod_shift_fraction!*100)}%.</p>{summary.applicable_area_m2 != null && <p>Energy intensity uses {number(summary.applicable_area_m2)} m² · {pretty(summary.area_basis || 'applicable area')}{summary.area_basis === 'legacy_applicable_area' ? ' (area basis still needs confirmation)' : ''}.</p>}<p>{report.assumptions.tariff_basis}</p><p>{report.assumptions.scope}</p></section>}
    </div>}
    {checkout.panel}
    <section className="cw-card ea-review-submit"><div><h2>Professional review</h2><p>{audit.status === 'draft' ? 'Submit the completed audit for admin assignment and an auditor’s review.' : 'Your submission and subsequent review updates are recorded in Requests & Timeline.'}</p></div>
      {role === 'client' && audit.status === 'draft' ? <button className="cw-primary" disabled={busy || !canGenerate} onClick={() => run(() => checkout.execute(() => api.post(`${base}/submit`)), true, 'Audit submitted for professional review.')}><Send size={16}/> Submit for professional review</button>
        : <span className="ea-status"><CheckCircle2 size={15}/>{pretty(audit.status)}</span>}
    </section>
  </div>;
}
