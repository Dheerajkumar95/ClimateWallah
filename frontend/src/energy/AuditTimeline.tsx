import type {EnergyAudit, InformationRequest, Run} from '@/types/energy';
import React, {useState} from 'react';
import {Check, Clock3, Send, UserRound, MessageSquare, ClipboardList} from 'lucide-react';
import {api} from '@/lib/api';
import {dateLabel, monthLabel, pretty} from './energyUi';

function RequestItem({request, role, base, busy, run}: {request: InformationRequest; role: string; base: string; busy?: boolean; run: Run}) {
  const [message, setMessage] = useState('');
  const status = request.status || 'open';
  const canRespond = role === 'client' && status !== 'resolved';
  const canResolve = role === 'auditor' && status !== 'resolved';
  return <article className="ea-request-card"><div className="ea-panel-heading"><div><strong>{request.reason}</strong><p>{dateLabel(request.created_at)}</p></div><span className={`ea-status ${status === 'resolved' ? 'is-complete' : 'is-pending'}`}>{pretty(status)}</span></div>
    {request.months?.length! > 0 && <p>Requested bill months: {request.months!.map(monthLabel).join(', ')}</p>}
    {(request.responses || []).map(response => <div className="ea-request-response" key={response.id || response.created_at}><strong>{response.actor_name || pretty(response.actor_role) || 'Project team'}</strong><time>{dateLabel(response.created_at)}</time><p>{response.message}</p></div>)}
    {(canRespond || canResolve) && <form onSubmit={async event => {event.preventDefault(); const result = await run(() => api.post(`${base}/requests/${request.id}/${canRespond ? 'respond' : 'resolve'}`, {message: message.trim()}), true, canRespond ? 'Your response was added to the project timeline.' : 'Request resolved.'); if (result?.ok) setMessage('');}}>
      <label>{canRespond ? 'Your response' : 'Resolution note'}<textarea required value={message} maxLength={2000} onChange={event => setMessage(event.target.value)} placeholder={canRespond ? 'Describe the information you added. Upload supporting evidence in Building Data or Monthly Bills.' : 'Record what was checked and how the request was resolved.'}/></label>
      <button type="submit" disabled={busy || !message.trim()} className={canRespond ? 'cw-primary' : ''}>{canRespond ? <Send size={15}/> : <Check size={15}/>} {canRespond ? 'Submit response' : 'Resolve request'}</button>
    </form>}
  </article>;
}

export default function AuditTimeline({audit, role, run, busy}: {audit: EnergyAudit; role: string; run: Run; busy?: boolean}) {
  const [reason, setReason] = useState('');
  const [months, setMonths] = useState('');
  const base = `/energy/audits/${audit.id}`;
  const [limit, setLimit] = useState(10);
  const events = [...(audit.timeline || [])].sort((a, b) => String(b.created_at).localeCompare(String(a.created_at)));
  const requests = [...(audit.requests || [])].reverse();
  const openRequests = requests.filter(request => request.status !== 'resolved');
  const nextAction = openRequests.some(request => !request.status || request.status === 'open') ? 'Client: respond to the open information requests.'
    : openRequests.some(request => request.status === 'responded') ? 'Auditor: check the submitted information.'
      : audit.status === 'draft' ? 'Client: complete the audit data and submit for review.'
        : audit.status === 'submitted' ? 'Admin: assign an approved auditor.'
          : audit.status === 'assigned' ? 'Auditor: begin the project review.' : audit.status === 'reviewed' || audit.status === 'completed' ? 'Review complete. View the report and project records.' : 'Assigned auditor: continue the review.';
  return <div className="ea-timeline-layout"><section className="cw-card ea-timeline-panel"><div className="ea-panel-heading"><div><h2>Project timeline</h2><p>Every submitted update stays with this audit.</p></div><Clock3 size={22}/></div>
    <div className="ea-current-owner"><UserRound size={21}/><div><span>Assigned auditor</span><strong>{audit.assignee?.name || 'Awaiting assignment'}</strong><p>{nextAction}</p></div></div>
    {!events.length ? <div className="ea-empty"><Clock3 size={28}/><h3>No recorded activity yet</h3><p>New submissions, assignments and requests will appear here.</p></div>
      : <ol className="ea-timeline">{events.slice(0, limit).map((event, index) => <li key={event.id || `${event.created_at}-${index}`}><span className="ea-timeline-marker"><Check size={13}/></span><div>
        <strong>{pretty(event.event)}</strong><p>{event.actor_name || pretty(event.actor_role) || 'Project team'}</p>
        {event.details?.message && <p className="ea-event-note">{event.details.message}</p>}
        {event.details?.reason && <p className="ea-event-note">{event.details.reason}</p>}
        {event.details?.month && <span className="ea-event-note">{monthLabel(event.details.month)}</span>}
        {event.details?.auditor_name && <p>Assigned to {event.details.auditor_name}</p>}
        <time dateTime={event.created_at}>{dateLabel(event.created_at)}</time>
      </div></li>)}</ol>}
    {limit < events.length && <button className="ea-next-events" type="button" onClick={() => setLimit(count => count + 10)}>Show {Math.min(10, events.length - limit)} more updates</button>}
  </section><section className="cw-card ea-request-panel"><div className="ea-panel-heading"><div><h2>Information requests</h2><p>{openRequests.length} open · {requests.length} total</p></div><ClipboardList size={22}/></div>
    {role === 'auditor' && <details className="ea-request-create"><summary>Request more information</summary><form onSubmit={async event => {event.preventDefault(); const result = await run(() => api.post(`${base}/requests`, {reason: reason.trim(), months: months.split(',').map(value => value.trim()).filter(Boolean)}), true, 'Information request sent.'); if (result?.ok) {setReason(''); setMonths('');}}}>
      <label>What information do you need?<textarea required maxLength={2000} value={reason} onChange={event => setReason(event.target.value)} placeholder="Describe the drawing, building detail or bill that needs attention."/></label>
      <label>Bill months, if needed<input value={months} onChange={event => setMonths(event.target.value)} placeholder="2025-01, 2025-02"/><span className="ea-field-help">Leave blank for a request about building data or documents.</span></label><button disabled={busy || !reason.trim()} className="cw-primary"><MessageSquare size={15}/> Send request</button>
    </form></details>}
    {requests.length ? requests.map(request => <RequestItem key={request.id} request={request} role={role} base={base} busy={busy} run={run}/>)
      : <div className="ea-empty"><MessageSquare size={28}/><h3>No information requests</h3><p>Requests and responses will appear here when the auditor needs more details.</p></div>}
  </section></div>;
}
