import React, {useCallback, useEffect, useState} from "react";
import {Link, useSearchParams} from "react-router-dom";
import {api, apiError} from "@/lib/api";
import {Btn, Loader, PageHead} from "@/admin/components/ui";
import {TableScroll} from "@/theme/TableScroll";
import {Status} from "../parts";
import {moment, ROLE_NAMES, type KycRow} from "../kyc";
import FormFields from "./FormFields";
import RoleChanges from "./RoleChanges";
import SmsSettings from "./SmsSettings";
import "../kyc.css";

const FILTERS = {under_review: "Under review", changes_requested: "Changes requested", approved: "Approved", rejected: "Rejected", "": "All"};

function Applications({items}: {items: KycRow[]}) {
  const [filter, setFilter] = useState<string>("under_review");
  const rows = items.filter(row => !filter || row.status === filter);
  return <section className="cw-card kyc-box" aria-label="Verifications">
    <div className="kyc-filters" role="group" aria-label="Show">{Object.entries(FILTERS).map(([key, label]) => <button key={key} type="button" aria-pressed={filter === key} onClick={() => setFilter(key)}>
      {label} ({items.filter(row => !key || row.status === key).length})</button>)}</div>
    {!rows.length ? <p className="kyc-note">Nothing here.</p> : <TableScroll label="Verifications"><table><thead><tr><th>Name</th><th>Role</th><th>Sent</th><th>Verification</th><th>Account</th><th>Action</th></tr></thead>
      <tbody>{rows.map(row => <tr key={row.id}><td><strong>{row.name}</strong><br/>{row.email}<br/><small>{row.public_id}</small></td><td>{ROLE_NAMES[row.role!]}</td><td>{moment(row.submitted_at)}</td>
        <td><Status value={row.status}/></td><td><Status value={row.account_status}/></td>
        <td><Link className="cw-control cw-control-secondary" aria-label={`Check ${row.name}`} to={`/admin/certification/verifications/${row.id}`}>{row.status === "under_review" ? "Check" : "View"}</Link></td></tr>)}</tbody></table></TableScroll>}
  </section>;
}

export default function Verifications() {
  const [query, setQuery] = useSearchParams();
  const [data, setData] = useState<{items: KycRow[]; manage_form: boolean} | null>(null);
  const [error, setError] = useState("");
  const load = useCallback(() => api.get("/admin/portal/professional-kyc").then(r => {setData(r.data); setError("");}).catch(e => setError(apiError(e))), []);
  useEffect(() => { load(); }, [load]);
  const tab = query.get("tab") || "people";
  const tabs: [string, string][] = [["people", "People"], ["roles", "Role changes"], ...(data?.manage_form ? [["form", "Form fields"], ["sms", "Mobile verification"]] as [string, string][] : [])];
  return <div className="kyc-page" data-testid="verifications">
    <PageHead eyebrow="Professional network" title="Verifications" subtitle="Identity, documents and roles of reviewers and auditors."><Btn variant="outline" onClick={load}>Refresh</Btn></PageHead>
    <nav className="kyc-filters" aria-label="Verification pages">{tabs.map(([key, label]) => <button key={key} type="button" aria-current={tab === key ? "page" : undefined} onClick={() => setQuery(key === "people" ? {} : {tab: key})}>{label}</button>)}</nav>
    {error ? <p role="alert" className="kyc-warning">{error}</p> : !data ? <Loader/> : tab === "roles" ? <RoleChanges/> : tab === "form" && data.manage_form ? <FormFields/> : tab === "sms" && data.manage_form ? <SmsSettings/> : <Applications items={data.items}/>}
  </div>;
}
