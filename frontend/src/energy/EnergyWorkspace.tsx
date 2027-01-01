import type {Run, AuditListItem, Auditor, EnergyAudit, FormSchema} from '@/types/energy';
import type {Bill} from './meter';
import type {Transfer} from '@/types/portal';
import type {SignedInSession} from '@/lib/principal';
import type { ApiFailure } from "@/lib/api";
import {Handover,AssignmentHistory,useAssignmentGuard} from "@/workspace/Handover";
import DraftWork from "@/workspace/DraftWork";
import {toast} from 'sonner';
import {askDiscard} from "@/theme/ask";
import {Panel, SearchField, Skeleton} from "@/theme/Controls";
import {canEdit, billsSection} from './auditRights';
import Room from '../portal/pages/Room';
import AuditTeam from './AuditTeam';
import MeterComparison from "./MeterComparison";
import React, {useCallback, useEffect, useRef, useState} from 'react';
import {useLocation, useSearchParams} from 'react-router-dom';
import {Plus, Trash2, Building2, CalendarDays, CheckCircle2, Pencil, FolderOpen, ChevronRight, Settings2} from 'lucide-react';
import {api} from '@/lib/api';
import {useSession} from '@/context/AuthContext';
import AdvancedEnergy, {ActionPlans} from './AdvancedEnergy';
import {AuditorCredentials} from './AuditorOnboarding';
import {AuditorAdministration, ProfessionalReview, ProjectVisits, Tariffs} from './EnergyTools';
import EnergyWizard from './EnergyWizard';
import AuditBuildingData from './AuditBuildingData';
import MonthlyBills from './MonthlyBills';
import AuditReport from './AuditReport';
import AuditTimeline from './AuditTimeline';
import {errorMessage, monthLabel, pretty} from './energyUi';
import './energy.css';
import './audit-workflow.css';

const primaryTabs = [['workbook', 'Building data'], ['bills', 'Monthly bills'], ['reports', 'AI analysis & report'], ['requests', 'Requests & timeline']];
const secondaryTabs = [['visits', 'Site visits'], ['optimization', 'Scenarios & equipment'], ['actions', 'Action plan'], ['professional', 'Professional records']];
const tabIds = [...primaryTabs, ...secondaryTabs].map(([id]) => id);
const viewFrom = (params: URLSearchParams, hash: string) => ({audit: params.get('audit') || '', edit: params.get('edit') === '1', create: params.get('create') === '1', step: params.get('step') || '', tab: params.get('tab') || hash.replace('#energy-', '').replace('#', '') || 'workbook'});

/** The part of the workspace that is addressed by the URL. */
type AuditView = Omit<ReturnType<typeof viewFrom>, 'step'> & {step: string | null};

function DeleteAudit({item, close, onDeleted}: {item: AuditListItem; close: () => void; onDeleted: (id: string) => void}) {
  const [value, setValue] = useState('');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const waiting = useRef(false);
  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (waiting.current || value !== 'DELETE') return;
    waiting.current = true;
    setPending(true);
    setError('');
    try {
      await api.delete('/energy/audits/' + item.id, {data: {confirmation: value}});
    } catch (err) {
      waiting.current = false;
      setPending(false);
      setError(errorMessage(err));
      return;
    }
    onDeleted(item.id);
  }
  return <Panel title="Delete audit draft?" compact close={() => {if (!waiting.current) close();}}>
    <form className="ea-remove-form" onSubmit={submit}>
      <p><strong>{item.name || 'Untitled audit'}</strong> and its bills will disappear from your portfolio and dashboard. You cannot undo this here.</p>
      <label>Type DELETE to confirm
        <input value={value} autoComplete="off" spellCheck={false} disabled={pending}
          onChange={event => setValue(event.target.value)}/>
      </label>
      {error && <p role="alert" className="cw-error">{error}</p>}
      <div className="cw-confirm-buttons">
        <button type="button" disabled={pending} onClick={close}>Cancel</button>
        <button type="submit" className="cw-destructive" disabled={pending || value !== 'DELETE'}>{pending ? 'Deleting…' : 'Delete draft'}</button>
      </div>
    </form>
  </Panel>;
}

function toParams(view: Partial<AuditView>) {
  const params = new URLSearchParams();
  Object.entries(view).forEach(([key, value]) => {if (value !== '' && value !== false && value != null) params.set(key, value === true ? '1' : String(value));});
  return params;
}

export default function EnergyWorkspace({role}: {role: string}) {
  const {user} = useSession() as SignedInSession;
  const [searchParams, setSearchParams] = useSearchParams();
  const location = useLocation();
  const [view, setView] = useState(() => viewFrom(searchParams, location.hash));
  const viewRef = useRef(view);
  const [deleting, setDeleting] = useState<AuditListItem | null>(null);
  const [audits, setAudits] = useState<AuditListItem[]>([]);
  const [audit, setAudit] = useState<EnergyAudit | null>(null);
  const [auditors, setAuditors] = useState<Auditor[]>([]);
  const [schema, setSchema] = useState<FormSchema | null>(null);
  const [schemaError, setSchemaError] = useState('');
  const [schemaRetry, setSchemaRetry] = useState(0);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [year, setYear] = useState('all');
  const [search, setSearch] = useState('');

  const [tools, setTools] = useState(false);
  const [adminTools, setAdminTools] = useState('');
  const dirtyRef = useRef(false);
  const requestSequence = useRef(0);
  const mounted = useRef(true);
  const asking = useRef(false);
  const leave = useCallback(async (message: string) => {
    if (!dirtyRef.current) return true;
    if (asking.current) return false;
    asking.current = true;
    const yes = await askDiscard(message).finally(() => {asking.current = false;});
    if (!mounted.current) return false;
    if (yes) dirtyRef.current = false;
    return yes;
  }, []);
  const markDirty = useCallback((value: boolean) => {dirtyRef.current = value;}, []);
  const searchString = searchParams.toString();
  const acceptedSearch = useRef(searchString);
  useEffect(() => {mounted.current = true; return () => {mounted.current = false; requestSequence.current += 1;};}, []);

  useEffect(() => {
    const next = viewFrom(new URLSearchParams(searchString), location.hash);
    if (JSON.stringify(next) === JSON.stringify(viewRef.current)) {acceptedSearch.current = searchString; return;}
    if (dirtyRef.current) {
      // The address already changed. Put it back, ask, and go there only after a yes.
      setSearchParams(acceptedSearch.current, {replace: true});
      if (!asking.current) leave('You have unsaved audit changes. Leave this section without saving?').then(yes => {if (yes) setSearchParams(toParams(next));});
      return;
    }
    dirtyRef.current = false; acceptedSearch.current = searchString; viewRef.current = next; setView(next); setError(''); setNotice('');
  }, [searchString, location.hash, setSearchParams, leave]);

  useEffect(() => {
    function beforeUnload(event: BeforeUnloadEvent) {if (dirtyRef.current) {event.preventDefault(); event.returnValue = '';}}
    function beforeLink(event: MouseEvent) {
      const link = (event.target as Element).closest?.<HTMLAnchorElement>('a[href]');
      if (!dirtyRef.current || !link || event.defaultPrevented || link.target === '_blank' || link.hasAttribute('download')) return;
      // A new tab keeps this page, and a link to this page changes nothing.
      if (event.button || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || link.href === window.location.href) return;
      event.preventDefault(); event.stopPropagation();
      leave('You have unsaved audit changes. Leave without saving?').then(yes => {
        if (!yes) return;
        if (link.isConnected) link.click(); else window.location.assign(link.href);
      });
    }
    window.addEventListener('beforeunload', beforeUnload); document.addEventListener('click', beforeLink, true);
    return () => {window.removeEventListener('beforeunload', beforeUnload); document.removeEventListener('click', beforeLink, true);};
  }, [leave]);

  const refresh = useCallback(async () => {
    const sequence = ++requestSequence.current;
    const [result, people, shared] = await Promise.all([
      view.audit ? api.get(`/energy/audits/${view.audit}`, {params:{include_messages:false}}) : api.get('/energy/audits'),
      role === 'admin' ? api.get('/energy/auditors') : Promise.resolve({data: []}),
      !view.audit && role === 'client' ? api.get('/energy/shared') : Promise.resolve({data:[]}),
    ]);
    if (sequence !== requestSequence.current || !mounted.current) return;
    if (view.audit) setAudit(result.data); else setAudits([...result.data, ...(Array.isArray(shared.data) ? shared.data : [])]);
    setAuditors(people.data);
  }, [view.audit, role]);

  useEffect(() => {
    let live = true; setLoading(true); setError(''); setAudit(null);
    refresh().catch(e => {if (live) setError(errorMessage(e));}).finally(() => {if (live) setLoading(false);});
    return () => {live = false; requestSequence.current += 1;};
  }, [refresh]);
  useEffect(() => {
    let live = true; setSchemaError('');
    api.get('/energy/form-schema').then(({data}) => {if (live) setSchema(data);}).catch(e => {if (live) setSchemaError(errorMessage(e));});
    return () => {live = false;};
  }, [schemaRetry]);
  useEffect(() => {
    if (audit?.report?.status !== 'generating') return undefined;
    let timer: ReturnType<typeof setTimeout>,active=true;
    const controller=new AbortController();
    async function check(){
      try{
        if(document.hidden)return;
        const {data}=await api.get("/energy/audits/"+view.audit+"/generation-status",{signal:controller.signal});
        if(active&&data.status!=="generating")await refresh();
      }catch(e){
        if(active&&[401,403,404].includes((e as ApiFailure).response?.status!)){
          setAudit(null);setError(errorMessage(e));active=false;
        }
      }finally{if(active)timer=setTimeout(check,6000);}
    }
    timer=setTimeout(check,6000);
    return ()=>{active=false;clearTimeout(timer);controller.abort();};
  }, [audit?.report?.status, view.audit, refresh]);

  async function navigate(next: Partial<AuditView>) {
    if (busyRef.current) return;
    if (!await leave('You have unsaved audit changes. Leave without saving?')) return;
    setSearchParams(toParams(next)); window.scrollTo?.({top: 0, behavior: 'instant'});
  }
  async function run<Value>(fn: () => Promise<Value>, reload = true, successMessage = 'Changes saved.'): Promise<{ok: boolean; value?: Value}> {
    if (busyRef.current) return {ok: false};
    busyRef.current = true; setBusy(true); setError(''); setNotice('');
    let applied = false;
    try {
      const value = await fn(); applied = true;
      if (reload) await refresh();
      if (mounted.current && successMessage) setNotice(successMessage);
      return {ok: true, value};
    } catch (e) {
      if ((e as ApiFailure).response?.data instanceof Blob) {try {(e as ApiFailure).response!.data = JSON.parse(await ((e as ApiFailure).response!.data as Blob).text());} catch (_) { /* The request error remains available if the response has no JSON. */ }}
      if (mounted.current) setError(applied ? 'Your change was saved, but the page could not refresh. Reload this audit to see the latest data.' : errorMessage(e));
      return {ok: applied};
    } finally {busyRef.current = false; if (mounted.current) setBusy(false);}
  }
  async function createDraft() {
    const result = await run(() => api.post('/energy/drafts', {}), false, '');
    if (result?.ok && result.value?.data?.id) navigate({audit: result.value.data.id, edit: true});
  }
  const back = () => navigate({});
  const edit = (step?: string) => navigate({audit: audit!.id, edit: true, step});
  const rights = audit?.shared_access;
  const owner = audit && role === 'client' && !rights;
  const visible = rights ? {...schema, sections:(schema?.sections || []).filter(s => rights[s.id])} : schema;
  const writable = React.useMemo(() => {
    if (!audit || !schema?.sections) return null;
    return {...schema, sections:schema.sections.filter(s => canEdit(audit,role,s.id))};
  }, [audit,schema,role]);
  const tabs = rights ? primaryTabs.filter(([id]) => id === 'workbook' || (id === 'bills' && rights[billsSection])) : primaryTabs;
  const activeTab = (rights ? tabs.some(([id]) => id === view.tab) : tabIds.includes(view.tab)) ? view.tab : 'workbook';
  const pending = audits.filter(row => row.pending);
  const periods = [...new Set(audits.flatMap(item => item.expected?.length ? item.expected : [item.start]).filter(Boolean).map(month => month!.slice(0, 4)))].sort().reverse();
  const [onlyExperts, filterExperts] = useState(false);
  const pendingExpert = (item: AuditListItem) => item.status==="draft" && item.expert_request && !item.auditor_id;
  const filtered = audits.filter(item => (!onlyExperts || pendingExpert(item)) && !item.pending && (year === 'all' || (item.expected?.length ? item.expected : [item.start]).some(month => month?.startsWith(year))) && `${item.name || ''} ${item.city || ''} ${item.id}`.toLowerCase().includes(search.trim().toLowerCase()));
  function onDeleted(id: string) {
    setDeleting(null);
    setAudits(rows => rows.filter(row => row.id !== id));
    if (year !== 'all' && !audits.some(row => row.id !== id && (row.expected?.length ? row.expected : [row.start]).some(month => month?.startsWith(year)))) setYear('all');
    toast.success('Audit draft deleted.');
    refresh().catch(() => setError('Draft deleted. Reload to refresh the remaining audits.'));
  }
  useAssignmentGuard(role==='auditor' && audit ? '/energy/audits/'+audit.id+'/draft-work' : null,'/auditor/energy');
  const base = audit ? `/energy/audits/${audit.id}` : '';
  const schemaFallback = schemaError ? <div className="cw-error" role="alert"><p>{schemaError}</p><button onClick={() => setSchemaRetry(value => value + 1)}>Retry loading form</button></div> : <Skeleton label="Loading form sections…"/>;

  return <section className="cw-energy ea-workspace" aria-busy={busy || loading}>
    {(view.audit || view.create) && <nav className="ea-breadcrumb" aria-label="Audit breadcrumb"><button type="button" disabled={busy} onClick={back}>AI Energy Audit</button><ChevronRight size={15}/><span>{view.edit ? 'Audit details' : audit?.name || (view.create ? 'New audit' : 'Project')}</span></nav>}
    <header className="cw-hero"><div><div className="cw-eyebrow">CLIMATEWALLAH / {role.toUpperCase()} WORKSPACE</div><h1>{view.audit ? audit?.name || 'AI Energy Audit' : 'AI Energy Audit'}</h1>
      <p>{view.edit ? 'Complete your building details, then upload the twelve monthly bills.' : view.audit ? `${audit?.city || 'Building location pending'} · ${audit?.start ? `${monthLabel(audit.start)} – ${monthLabel(audit.expected?.at(-1))}` : 'Audit period pending'}` : 'Your building data, electricity bills and energy decisions in one place.'}</p></div>
      {!view.audit && !view.create && role === 'client' && <button type="button" className="cw-primary" disabled={busy} onClick={createDraft}><Plus size={18}/> Create AI Energy Audit</button>}
      {audit && !view.edit && <div className="ea-hero-actions">
        {owner && <AuditTeam audit={audit}/>}
        {!!writable?.sections.length && <button type="button" disabled={busy} className={audit.status === 'draft' ? 'cw-primary' : ''} onClick={() => edit('')}><Pencil size={16}/>{audit.status === 'draft' ? 'Continue audit details' : 'Edit building details'}</button>}
      </div>}
    </header>
    {view.edit && owner && audit.status==="draft" && !audit.auditor_id && !audit.expert_request &&
      <DraftWork key={"request-"+audit.id} project={audit} role={role} energy requestOnly/>}
    {error && <p role="alert" className="cw-error">{error}</p>}{notice && <p role="status" className="cw-notice">{notice}</p>}
    {busy && <p className="ea-working" role="status">Working… Your changes are being processed.</p>}
    {loading ? <div className="cw-card ea-loading" role="status">Loading {view.audit ? 'audit' : 'portfolio'}…</div>
      : view.create && !view.audit ? <div className="cw-card ea-start-panel"><Building2 size={34}/><h2>Start a new building audit</h2><p>Work through the building-data sections at your own pace. Your saved draft will appear in the portfolio.</p>{role === 'client' && <button className="cw-primary" disabled={busy} onClick={createDraft}><Plus size={17}/> Create AI Energy Audit</button>}</div>
        : !view.audit ? <>
          {pending.map(item => <article className="cw-card ea-invitation" key={item.id}>
            <div><strong>{item.name}</strong><small>Audit invitation · {pretty(item.level)} · Expires {new Date(item.expires!).toLocaleDateString()}</small></div>
            {['accept','decline'].map(action => <button key={action} disabled={busy} onClick={() => run(() => api.put('/energy/audits/' + item.id + '/access',{action,version:item.version}),true,action === 'accept' ? 'Audit added to your portfolio.' : 'Invitation declined.')}>{pretty(action)}</button>)}
          </article>)}
          <div className="ea-portfolio-toolbar"><div><h2>Audit portfolio</h2><p>{audits.length - pending.length} {audits.length - pending.length === 1 ? 'audit' : 'audits'} across your selected buildings</p></div>
            <div className="ea-portfolio-filters"><label>Reporting year<select value={year} onChange={event => setYear(event.target.value)}><option value="all">All years</option>{periods.map(value => <option key={value}>{value}</option>)}</select></label><label>Find an audit<SearchField aria-label="Find an audit" placeholder="Building, city or audit ID" value={search} onChange={event => setSearch(event.target.value)}/></label></div>
          </div>
          {role==="admin" && <button type="button" className="mb-3 rounded-full border bg-white px-3 py-2 text-sm aria-pressed:bg-emerald-100" aria-pressed={onlyExperts} onClick={()=>{filterExperts(!onlyExperts);setYear("all");setSearch("");}}>Expert requests · {audits.filter(pendingExpert).length}</button>}
          {filtered.length ? <div className="ea-portfolio-grid">{filtered.map(item => <article key={item.id} className="ea-audit-tile">
            <button type="button" className="ea-portfolio-card" onClick={() => navigate({audit: item.id})}>
            <span className="ea-portfolio-card-top"><span className="ea-building-icon"><Building2 size={23}/></span><span className={`ea-status ${['reviewed', 'completed'].includes(item.status) ? 'is-complete' : item.status === 'draft' ? '' : 'is-pending'}`}>{item.shared ? 'Shared · ' + pretty(item.level) : pretty(item.status || 'draft')}</span></span>
            <strong>{item.name || 'Untitled audit'}</strong><span className="ea-card-city">{item.city || 'Add building details'}</span><span className="ea-card-period"><CalendarDays size={15}/>{item.start ? `${monthLabel(item.start)} – ${monthLabel(item.expected?.at(-1))}` : 'Audit period not selected'}</span>
            <span className="ea-card-footer">{item.status==="draft" && item.expert_request ? "Expert · "+item.draft_stage : item.status === 'draft' ? 'Open saved draft'  : 'View audit details'}<ChevronRight size={16}/></span>
          </button>
            {role === 'client' && !item.shared && item.status === 'draft' && <div className="ea-draft-actions">
              <button type="button" onClick={() => navigate({audit:item.id, edit:true})}><Pencil size={15}/> Edit draft</button>
              {item.can_delete && <button type="button" className="ea-trash" title="Delete draft"
                aria-label={'Delete draft ' + (item.name || 'Untitled audit')} onClick={() => setDeleting(item)}><Trash2 size={17}/></button>}
            </div>}
          </article>)}</div> : <div className="cw-card ea-empty"><FolderOpen size={36}/><h2>{audits.length > pending.length ? 'No audits match your search' : 'Your audits will appear here'}</h2><p>{audits.length > pending.length ? 'Try another building name or reporting year.' : role === 'auditor' ? 'An administrator must approve your account and assign an audit to you.' : 'Create an audit to begin collecting building information and monthly bills.'}</p></div>}
          {deleting && <DeleteAudit item={deleting} close={() => setDeleting(null)} onDeleted={onDeleted}/>}
          {role !== 'client' && <div className="ea-workspace-tools"><button type="button" aria-expanded={!!adminTools} onClick={() => setAdminTools(adminTools ? '' : role === 'admin' ? 'auditors' : 'credentials')}><Settings2 size={17}/>{role === 'admin' ? 'Administration tools' : 'My auditor credentials'}</button>
            {role === 'admin' && adminTools && <><nav className="cw-section-nav"><button className={adminTools === 'auditors' ? 'cw-section-active' : ''} onClick={() => setAdminTools('auditors')}>Auditors</button><button className={adminTools === 'tariffs' ? 'cw-section-active' : ''} onClick={() => setAdminTools('tariffs')}>Verified tariffs</button></nav>{adminTools === 'auditors' ? <AuditorAdministration auditors={auditors} run={run} busy={busy}/> : <Tariffs run={run}/>}</>}
            {role === 'auditor' && adminTools && <AuditorCredentials/>}
          </div>}
        </> : !audit ? <div className="cw-card"><h2>Audit could not be opened</h2><p>Check that the audit is assigned to your account, or try loading it again.</p><button onClick={() => {setError(''); setLoading(true); refresh().catch(e => setError(errorMessage(e))).finally(() => setLoading(false));}}>Retry audit</button></div>
          : view.edit && (!schema || writable?.sections.length) ? schema ? <EnergyWizard key={audit.id} audit={audit} schema={writable!} user={user} role={role} run={run} busy={busy} initialStep={view.step} onDirtyChange={markDirty} onClose={() => navigate({audit: audit.id})}
            onFinish={async () => {await refresh(); navigate({audit: audit.id, tab: rights ? 'workbook' : 'reports'});}}/> : schemaFallback
            : <>
              {(!rights || audit.chat_access) && <Room key={audit.id} pid={audit.id} energy/>}
              <div className="ea-project-status"><div><span className="ea-status">{pretty(audit.status)}</span><span>{audit.form_progress?.completed || 0}/{audit.form_progress?.total || 12} sections complete</span>{(!rights || rights[billsSection]) && <span>{audit.analysis?.confirmed_bills || 0}/12 bills confirmed</span>}</div>{rights ? <p>Shared audit</p> : <p>Auditor: <strong>{audit.assignee?.name || 'Awaiting assignment'}</strong></p>}</div>
              {rights && audit.expert_stage && <p>Expert assistance · {audit.expert_stage}</p>}
              {!rights && <DraftWork key={'draft'+audit.id} project={audit} role={role} energy reload={refresh}/>}
              {role === 'admin' && (audit.status==='draft' ? audit.draft_authorized : ['assigned','submitted','under_review','changes_requested'].includes(audit.status)) &&
                <AuditorPicker key={audit.id} audit={audit} auditors={auditors} run={run} busy={busy} base={base}/>}
              {role === 'admin' && <AssignmentHistory entries={audit.assignment_history}/>}
              {role === 'auditor' && audit.status!=='draft' && audit.assignment?.instructions && <p className="break-words rounded-xl bg-white p-3">Handover · {audit.assignment.instructions}</p>}
              {role === 'auditor' && audit.status === 'assigned' && <div className="ea-inline-info"><div><strong>This audit is assigned to you</strong><p>Begin the review when you are ready to check its data and documents.</p></div><button className="cw-primary" disabled={busy} onClick={() => run(() => api.post(`${base}/review/start`), true, 'Review started. The client can see this update in the timeline.')}><CheckCircle2 size={16}/> Start review</button></div>}
              <nav className="ea-primary-tabs" aria-label="Audit sections">{tabs.map(([id, label]) => <button type="button" disabled={busy} key={id} className={activeTab === id ? 'is-active' : ''} aria-pressed={activeTab === id} onClick={() => navigate({audit: audit.id, tab: id})}>{label}</button>)}{!rights && <button type="button" disabled={busy} aria-expanded={tools} onClick={() => setTools(!tools)}><Settings2 size={16}/> More tools</button>}</nav>
              {!rights && (tools || secondaryTabs.some(([id]) => id === activeTab)) && <nav className="cw-section-nav ea-secondary-tabs" aria-label="Additional project tools">{secondaryTabs.map(([id, label]) => <button key={id} disabled={busy} className={activeTab === id ? 'cw-section-active' : ''} onClick={() => navigate({audit: audit.id, tab: id})}>{label}</button>)}</nav>}
              {activeTab === 'workbook' && (schema ? <AuditBuildingData audit={audit} schema={visible!} role={role} onEdit={edit} run={run} busy={busy}/> : schemaFallback)}
              {activeTab === 'bills' && <section className="cw-card"><MonthlyBills audit={audit} role={role} user={user} run={run} busy={busy} onDirtyChange={markDirty}/></section>}
              {!rights && activeTab === 'bills' && <MeterComparison key={audit.id} audit={audit as EnergyAudit & {expected: string[]; bills?: Bill[]}}/>}
              {activeTab === 'reports' && <AuditReport audit={audit} role={role} user={user} run={run} busy={busy} onContinue={() => edit('')}/>}
              {activeTab === 'requests' && <AuditTimeline audit={audit} role={role} run={run} busy={busy}/>}
              {activeTab === 'visits' && <ProjectVisits audit={audit} role={role} run={run} busy={busy}/>}
              {activeTab === 'optimization' && <AdvancedEnergy base={base} role={role}/>}
              {activeTab === 'actions' && <ActionPlans base={base}/>}
              {activeTab === 'professional' && <ProfessionalReview role={role} base={base} run={run} selected={audit.id}/>}
            </>}
  </section>;
}

function AuditorPicker({audit, auditors, run, busy, base}: {audit: EnergyAudit; auditors: Auditor[]; run: Run; busy?: boolean; base: string}) {
  const [open,setOpen] = useState(false);
  const [query,setQuery] = useState("");
  const [selected,choose] = useState("");
  const [transfer,setTransfer] = useState<Transfer>({});
  const [instructions,setInstructions] = useState("");
  const options = auditors.filter(a=>a.auditor_status==="approved" && a.active && a.id!==audit.auditor_id &&
    !!a.is_demo===!!audit.is_demo && (!audit.is_demo || a.demo_batch_id===audit.demo_batch_id) &&
    a.name.toLowerCase().includes(query.trim().toLowerCase()));
  const person = options.find(a=>a.id===selected);
  async function confirm() {
    const result = await run(()=>api.post(base+"/assign",{auditor_id:selected,instructions,...transfer,previous_id:audit.auditor_id || null,assignment_version:audit.assignment_version || 0}),true,"Auditor assignment updated.");
    if (result.ok) {
      if (result.value?.data?.notifications_sent===false) toast.warning("Some notifications could not be delivered.");
      setOpen(false);
    }
    else {setOpen(false); toast.error("Could not assign. Check the audit message.");}
  }
  const title = audit.auditor_id ? "Reassign auditor" : "Assign auditor";
  return <section className="ea-assignment">
    <strong>{audit.assignee?.name || "Select an approved auditor"}</strong>
    <button type="button" disabled={busy} onClick={()=>{setTransfer({});setInstructions("");choose("");setQuery("");setOpen(true);}}>{title}</button>
    {open && <Panel title={title} compact close={()=>!busy && setOpen(false)}>
      <div className="space-y-3 p-4">
        <p>{audit.name} · {audit.status==="draft" ? "Draft editing authorized" : "Professional review"}</p>
        <input className="w-full rounded-xl border p-3" type="search" aria-label="Find auditor" placeholder="Search by name" value={query} onChange={e=>{setQuery(e.target.value);choose("");}}/>
        <div className="max-h-60 space-y-2 overflow-y-auto">
          {!options.length && <p>No matching auditors</p>}
          {options.map(a=>{
            const load = a.active_assignments || 0;
            const limit = a.max_workload || 5;
            const full = load>=limit || a.available===false;
            return <button type="button" className="flex w-full flex-wrap justify-between gap-2 rounded-xl border p-3 aria-pressed:bg-emerald-100 disabled:opacity-50" key={a.id} aria-pressed={selected===a.id} disabled={full || busy} onClick={()=>{choose(a.id);setTransfer({...transfer,confirmed:false});}}>
              <strong>{a.name}</strong><span>{load}/{limit} active · {full ? "Unavailable" : "Available"}</span>
            </button>;
          })}
        </div>
        <textarea className="w-full rounded-xl border p-3" aria-label="Instructions" placeholder="Instructions for the auditor" maxLength={1000} value={instructions} onChange={e=>setInstructions(e.target.value)}/>
        {audit.auditor_id && <Handover from={audit.assignee?.name || audit.auditor_id} to={person?.name}
          value={transfer} change={setTransfer} expert={audit.status==="draft" && !!audit.expert_request}/>}
        <button type="button" disabled={!person || busy || (!!audit.auditor_id && !transfer.confirmed)} className="cw-primary" onClick={confirm}>Confirm assignment {person && "· "+person.name}</button>
      </div>
    </Panel>}
  </section>;
}
