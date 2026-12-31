import type {AuditTeamModel, EnergyAudit, SectionRights} from '@/types/energy';
import React, {useEffect, useState} from 'react';
import {Link} from 'react-router-dom';
import {History, Users} from 'lucide-react';
import {Checkbox, Panel, SearchField} from '@/theme/Controls';
import {api} from '@/lib/api';
import {dateLabel, errorMessage} from './energyUi';
import './audit-team.css';

const roles = {viewer:'Viewer', contributor:'Contributor', editor:'Editor', manager:'Project Manager', custom:'Custom'};
const docs = '12_Document_Checklist';

function Permissions({model, level, setLevel, rights, setRights}: {model: AuditTeamModel; level: string; setLevel: (level: string) => void; rights: SectionRights; setRights: (rights: SectionRights) => void}) {
  function change(id: string, value: string | null) {
    const next = {...rights};
    if (value) next[id] = value;
    else delete next[id];
    if (next[docs] !== 'edit') delete next.remove_documents;
    setRights(next);
    setLevel('custom');
  }
  return <>
    <label>Project role
      <select value={level} onChange={event => {
        const name = event.target.value;
        setLevel(name);
        if (name !== 'custom') setRights(model.presets[name]);
      }}>{Object.entries(roles).map(([id,name]) => <option key={id} value={id}>{name}</option>)}</select>
    </label>
    <div className="eat-rights">
      <strong>Building data & files</strong><strong>View</strong><strong>Edit</strong>
      {model.sections.map(({id,title}) => <React.Fragment key={id}>
        <span>{title}</span>
        <Checkbox aria-label={'View ' + title} checked={!!rights[id]} onChange={e => change(id,e.target.checked ? 'view' : null)}/>
        <Checkbox aria-label={'Edit ' + title} checked={rights[id] === 'edit'} onChange={e => change(id,e.target.checked ? 'edit' : 'view')}/>
      </React.Fragment>)}
    </div>
    {rights[docs] === 'edit' && <label><Checkbox checked={rights.remove_documents === 'edit'}
      onChange={e => change('remove_documents',e.target.checked ? 'edit' : null)}/> Allow document removal</label>}
    <small>View includes file downloads in the selected sections. Editing is available in drafts and when changes are requested. Only the owner can submit, delete or change access.</small>
  </>;
}

function AuditAccess({audit}: {audit: EnergyAudit}) {
  const base = '/energy/audits/' + audit.id + '/access';
  const formRef = React.useRef<HTMLDivElement>(null);
  const [model,setModel] = useState<AuditTeamModel | null>(null);
  const [error,setError] = useState('');
  const [notice,setNotice] = useState('');
  const [busy,setBusy] = useState(false);
  const [query,setQuery] = useState('');
  const [selected,setSelected] = useState<string[]>([]);
  const [chat,setChat] = useState(false);
  const [level,setLevel] = useState('viewer');
  const [rights,setRights] = useState<SectionRights>({});
  const [history,setHistory] = useState(false);
  const [revision,setRevision] = useState(0);
  useEffect(() => {
    let live = true;
    setModel(null);
    setError('');
    api.get(base).then(({data}) => {
      if (!live) return;
      setModel(data); setChat(false); setLevel('viewer'); setRights(data.presets.viewer); setSelected([]);
    }).catch(e => {if (live) setError(errorMessage(e));});
    return () => {live = false;};
  }, [base,revision]);
  async function apply(change: object) {
    if (busy) return;
    setBusy(true); setError(''); setNotice('');
    try {
      await api.put(base,{version:model!.version,...change});
      setNotice('Audit access updated.');
      setRevision(n => n + 1);
    } catch (e) {setError(errorMessage(e));}
    finally {setBusy(false);}
  }
  if (error && !model) return <div role="alert">{error} <button onClick={() => setRevision(n => n+1)}>Retry</button></div>;
  if (!model) return <p role="status">Loading project access…</p>;
  const people = model.team.filter(p => [p.name,p.email,p.designation].join(' ').toLowerCase().includes(query.trim().toLowerCase()));
  const all = people.length > 0 && people.every(p => selected.includes(p.uid!));
  const assigned = new Map(model.members.map(m => [m.uid,m]));
  function select(ids: string[],checked: boolean) {
    setSelected(prev => checked ? [...new Set([...prev,...ids])] : prev.filter(uid => !ids.includes(uid)));
  }
  function edit(m: AuditTeamModel["members"][number]) {
    formRef.current?.scrollIntoView({block:'start'});
    setSelected([m.uid]); setChat(!!m.chat); setLevel(m.level); setRights(m.sections); setQuery('');
  }
  const describe = (obj?: SectionRights) => Object.entries(obj || {}).map(([id,v]) =>
    (model.sections.find(s => s.id === id)?.title || 'Remove documents') + ' · ' + v).join(', ');
  return <div className="eat-panel">
    <div className="eat-row"><strong>{audit.name}</strong>
      <button type="button" aria-label={history ? 'Back to access' : 'Permission history'} title={history ? 'Back to access' : 'Permission history'}
        onClick={() => setHistory(!history)}>{history ? <Users size={17}/> : <History size={17}/>}</button>
    </div>
    {notice && <p role="status">{notice}</p>}
    {error && <p role="alert">{error} <button onClick={() => setRevision(n => n+1)}>Refresh access</button></p>}
    {history ? <section><h3>Permission history</h3>
      {!model.history.length && <p>No access changes yet.</p>}
      {model.history.map((e,i) => <article className="eat-event" key={i}>
        <strong>{e.actor} · {e.action} {e.action === 'auditor' ? (e.enabled ? 'editing enabled' : 'editing disabled') : roles[e.level as keyof typeof roles]}</strong>
        <span>{e.names?.join(', ')}</span><small>{dateLabel(e.at)}</small>
        {(e.sections || e.before) && <details><summary>Section permissions</summary>{describe((e.sections || e.before) as SectionRights)}{typeof e.chat === 'boolean' && (e.chat ? ' · Chat on' : ' · Chat off')}</details>}
      </article>)}</section> :
    <fieldset disabled={busy}>
      {audit.expert_request && audit.status==="draft" ? <p>Expert editing is included until submission. Manage team access below.</p> : model.auditor && <label className="eat-auditor"><Checkbox checked={model.enabled}
        onChange={e => apply({action:'auditor',enabled:e.target.checked})}/> Allow {audit.assignee?.name || 'assigned auditor'} to edit building data, bills and supporting documents during review</label>}
      <div ref={formRef} className="eat-row"><strong>Assign team members</strong><Link to="/portal/team">My Team ↗</Link></div>
      <SearchField aria-label="Search audit team" placeholder="Name, email or designation" value={query} onChange={e => setQuery(e.target.value)}/>
      {!people.length ? <p>{model.team.length ? 'No matching members.' : 'Add members in My Team first. They will appear here after accepting.'}</p> :
        <><label><Checkbox checked={all} mixed={!all && people.some(p => selected.includes(p.uid!))}
          onChange={e => select(people.map(p => p.uid!),e.target.checked)}/> Select all shown ({people.length})</label>
        <div className="eat-people">{people.map(p => <label key={p.uid}>
          <Checkbox checked={selected.includes(p.uid!)} onChange={e => {
            if (e.target.checked && !selected.length && assigned.has(p.uid!)) edit(assigned.get(p.uid!)!);
            else select([p.uid!],e.target.checked);
          }}/>
          <span>{p.name}<small>{p.designation} · {p.email}</small></span>
          {assigned.has(p.uid!) && <small>{roles[assigned.get(p.uid!)!.level as keyof typeof roles]}</small>}
        </label>)}</div></>}
      {selected.length > 0 && <>
        <label className="eat-auditor"><Checkbox checked={chat} onChange={e => setChat(e.target.checked)}/>
          Project chat · {level === 'viewer' ? 'Read channels and download shared files' : 'Read, send, share files and manage meetings, actions and inspections'}
        </label>
        <Permissions {...{model,level,setLevel,rights,setRights}}/>
        <button className="cw-primary" disabled={!Object.keys(rights).length || selected.length > 100}
          onClick={() => apply({action:'assign',ids:selected,level,chat,sections:level === 'custom' ? rights : {}})}>Apply access ({selected.length})</button>
        <small>{selected.length > 100 ? 'Select up to 100 members at a time.' : 'New members receive a 7-day invitation. Existing permissions will be replaced.'}</small>
      </>}
      <strong>Assigned members · {model.members.length}</strong>
      {model.members.map(m => {
        const active = model.team.some(p => p.id === m.team_id);
        const status = !active ? 'Unavailable' : m.accepted ? 'Active' : Date.parse(m.expires!) <= Date.now() ? 'Expired' : 'Pending';
        return <div key={m.uid} className="eat-row"><div><strong>{m.name}</strong><small>{roles[m.level as keyof typeof roles]} · {status}</small>
          <details><summary>Permissions</summary>{describe(m.sections)} · Chat {m.chat ? 'on' : 'off'}</details></div>
          {active && <button onClick={() => edit(m)}>Edit</button>}
          <button className="eat-remove" onClick={() => apply({action:'remove',ids:[m.uid]})}>Remove</button></div>;
      })}
    </fieldset>}
  </div>;
}

export default function AuditTeam({audit}: {audit: EnergyAudit}) {
  const [open,setOpen] = useState(false);
  return <>
    <button type="button" onClick={() => setOpen(true)}><Users size={17}/> Team & access</button>
    {open && <Panel title="Team & access" close={() => setOpen(false)}><AuditAccess audit={audit}/></Panel>}
  </>;
}
