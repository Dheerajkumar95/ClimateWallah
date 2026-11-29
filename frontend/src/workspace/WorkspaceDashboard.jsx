import React, { useEffect, useMemo, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import {
  ArrowDownToLine, ArrowRight, ArrowUpRight, Building2, CalendarDays,
  Check, CheckCheck, CircleHelp, ClipboardCheck, ClipboardList, FileCheck2,
  FileText, Info, Leaf, Loader2, MapPin, Plus, RefreshCw, Search, ShieldCheck,
  TriangleAlert, Zap, Clock3, Layers3,
} from "lucide-react";
import { api, apiError } from "@/lib/api";
import { useSession } from "@/context/AuthContext";
import { toast } from "sonner";
import "./workspace.css";

const number = (value, digits = 0) => value == null ? "—" : new Intl.NumberFormat("en-IN", { maximumFractionDigits: digits }).format(value);
const compact = (value) => value == null ? "—" : new Intl.NumberFormat("en-IN", { notation: "compact", maximumFractionDigits: 1 }).format(value);
const pretty = (value = "") => String(value).replaceAll("_", " ");
const done = (status) => ["completed", "certified", "approved", "issued", "closed", "reviewed", "rejected"].includes(status);
const date = (value, options = {}) => {
  if (!value) return "";
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? "" : d.toLocaleDateString("en-IN", { day: "numeric", month: "short", ...options });
};
const roleMeta = {
  client: { title: "Building performance", eyebrow: "YOUR BUILDING PORTFOLIO", heading: "Better buildings begin with better insight.", description: "Follow your audits, verify your energy data and keep every assessment moving forward.", work: "/portal/energy", projects: "/portal/projects", action: "Open energy workspace", Icon: Plus },
  auditor: { title: "Your audit workspace", eyebrow: "ENERGY AUDIT OPERATIONS", heading: "Every observation. Every building. One workspace.", description: "Plan site visits, validate bill records and turn your findings into professional review reports.", work: "/auditor/energy", action: "Open assigned audits", Icon: ClipboardList },
  reviewer: { title: "Review operations", eyebrow: "ASSESSMENT & QUALITY", heading: "Clear evidence. Considered decisions.", description: "See your assigned assessments, track review progress and focus on the projects that need your expertise.", work: "/reviewer/assignments", projects: "/reviewer/assignments", action: "Open review queue", Icon: ClipboardCheck },
  admin: { title: "Enterprise overview", eyebrow: "CLIMATEWALLAH OPERATIONS", heading: "A connected view of your building portfolio.", description: "Bring energy audits, assessment teams and client progress together in one operational view.", work: "/admin/energy", projects: "/admin/certification/projects", action: "Manage audits", Icon: ArrowUpRight },
};

function BuildingIllustration() {
  return <svg className="cw-building-art" viewBox="0 0 260 195" fill="none" aria-hidden="true">
    <path d="M17 169 126 109 250 169 143 194Z" fill="color-mix(in srgb,var(--cw-primary) 18%,var(--cw-sidebar))" />
    <path d="M69 146V41l64-32v106Z" fill="color-mix(in srgb,var(--cw-primary) 70%,var(--cw-sidebar))" /><path d="m133 9 49 28v105l-49-27Z" fill="color-mix(in srgb,var(--cw-primary) 45%,var(--cw-sidebar))" />
    <path d="m70 41 63 33 48-37-48-27Z" fill="color-mix(in srgb,var(--cw-primary) 70%,var(--cw-paper))" opacity=".55" />
    <path d="m69 41 64-32v106l-64 31Z" fill="color-mix(in srgb,var(--cw-primary) 85%,var(--cw-paper))" />
    {[0,1,2,3,4,5].map((i) => <path key={`l${i}`} d={`M79 ${49+i*14} 124 ${27+i*14}`} stroke="var(--cw-primary-soft)" strokeWidth="2.5" opacity={i%2 ? ".6" : ".35"} />)}
    <path d="m133 9 49 28v105l-49-27Z" fill="color-mix(in srgb,var(--cw-primary) 55%,var(--cw-sidebar))" />
    {[0,1,2,3,4,5].map((i) => <path key={`r${i}`} d={`m141 ${28+i*14} 32 18`} stroke="color-mix(in srgb,var(--cw-primary-soft) 80%,var(--cw-paper))" strokeWidth="2.2" opacity=".45" />)}
    <path d="M90 42v88M105 33v90M152 32v93M165 40v93" stroke="var(--cw-sidebar)" strokeWidth="2" />
    <path d="M38 161V100l53-26v62Z" fill="color-mix(in srgb,var(--cw-primary) 75%,var(--cw-paper))" /><path d="m91 74 34 20v62l-34-20Z" fill="color-mix(in srgb,var(--cw-primary) 80%,var(--cw-sidebar))" /><path d="m38 100 36 20 51-26-34-20Z" fill="var(--cw-primary-soft)" />
    {[0,1,2].map((i) => <path key={`s${i}`} d={`m46 ${112+i*13} 36-17`} stroke="var(--cw-paper)" strokeWidth="2.4" opacity=".65" />)}
    <path d="m99 98 17 9m-17 3 17 9m-17 4 17 9" stroke="var(--cw-primary-soft)" strokeWidth="2" />
    <path d="m129 173 45-23v-37l-45 22Z" fill="color-mix(in srgb,var(--cw-primary) 60%,var(--cw-paper))" /><path d="m174 113 31 18v37l-31-18Z" fill="color-mix(in srgb,var(--cw-primary) 65%,var(--cw-sidebar))" /><path d="m129 135 31 18 45-22-31-18Z" fill="color-mix(in srgb,var(--cw-primary-soft) 80%,var(--cw-paper))" />
    <path d="m137 143 28-14m-28 24 28-14m17-2 16 10" stroke="var(--cw-paper)" strokeWidth="2" opacity=".8" />
    <path d="M217 147v25M28 141v21" stroke="var(--cw-primary-soft)" strokeWidth="3" />
    <ellipse cx="217" cy="145" rx="11" ry="16" fill="var(--cw-primary)" /><ellipse cx="28" cy="139" rx="9" ry="13" fill="color-mix(in srgb,var(--cw-primary) 75%,var(--cw-paper))" />
    <path d="m14 173 116 21M174 185l64-34" stroke="color-mix(in srgb,var(--cw-primary) 40%,var(--cw-sidebar))" strokeWidth=".7" />
  </svg>;
}

function Status({ value }) {
  const color = ["changes_requested", "rejected", "overdue", "cancelled"].includes(value) ? "red" : done(value) ? "green" : ["submitted", "under_review", "assigned", "confirmed", "forwarded"].includes(value) ? "blue" : "amber";
  return <span className={`cw-badge is-${color}`}>{pretty(value || "draft")}</span>;
}

function StatCard({ label, value, unit, detail, Icon, tone = "forest" }) {
  return <div className="cw-stat-card"><div className="cw-stat-top"><span>{label}</span><span className={`cw-stat-icon cw-tone-${tone}`}><Icon size={16} strokeWidth={1.7} /></span></div><div className="cw-stat-value">{value}{unit && <small>{unit}</small>}</div><div className="cw-stat-foot">{detail}</div></div>;
}

function Empty({ title, children, Icon = Layers3 }) {
  return <div className="cw-empty"><Icon size={25} strokeWidth={1.4} /><strong>{title}</strong>{children && <p>{children}</p>}</div>;
}

function ConsumptionChart({ monthly = [], periodLabel }) {
  const [metric, setMetric] = useState("kwh");
  const [hovered, setHovered] = useState(null);
  const [narrow, setNarrow] = useState(() => typeof window !== "undefined" && window.matchMedia("(max-width: 767px)").matches);
  useEffect(() => {
    const query = window.matchMedia("(max-width: 767px)");
    const update = () => setNarrow(query.matches);
    update(); query.addEventListener("change", update);
    return () => query.removeEventListener("change", update);
  }, []);
  const values = monthly.filter((m) => typeof m[metric] === "number" && Number.isFinite(m[metric]));
  const max = Math.max(...values.map((m) => m[metric]), 1);
  const top = Math.ceil(max / Math.pow(10, Math.floor(Math.log10(max)))) * Math.pow(10, Math.floor(Math.log10(max)));
  const points = monthly.length || 12;
  const plot = narrow ? { left: 37, right: 391, top: 32, bottom: 193 } : { left: 48, right: 638, top: 32, bottom: 189 };
  const col = (plot.right - plot.left) / points;
  const y = (n) => plot.bottom - ((Math.max(0, n) / top) * (plot.bottom - plot.top));
  const hoveredRow = hovered == null ? null : monthly[hovered];
  const total = values.reduce((sum, m) => sum + m[metric], 0);
  return <section className="cw-surface">
    <div className="cw-surface-head"><div><h2>{metric === "kwh" ? "Electricity consumption" : "Electricity bill value"}</h2><p className="cw-surface-subtitle">{periodLabel} · {values.length ? `${metric === "kwh" ? `${number(total, 1)} kWh` : `₹${number(total, 0)}`} in verified bill records` : "Awaiting verified bill records"}</p></div><div className="cw-chart-tabs" aria-label="Chart measure"><button type="button" aria-pressed={metric === "kwh"} onClick={() => { setMetric("kwh"); setHovered(null); }}>kWh</button><button type="button" aria-pressed={metric === "payable"} onClick={() => { setMetric("payable"); setHovered(null); }}>₹ INR</button></div></div>
    {values.length === 0 ? <Empty Icon={Zap} title="Your energy picture starts here">Upload and confirm electricity bills to see consumption for this reporting period.</Empty> : <div className="cw-chart">
      {hoveredRow && <div className="cw-chart-tooltip" role="status"><strong>{hoveredRow.label || hoveredRow.month}</strong>{hoveredRow[metric] == null ? "No verified value" : metric === "kwh" ? `${number(hoveredRow.kwh, 1)} kWh` : `₹${number(hoveredRow.payable)}`}<br />{hoveredRow.confirmed} of {hoveredRow.expected} expected bill records confirmed</div>}
      <svg viewBox={narrow ? "0 0 410 231" : "0 0 670 229"} role="img" aria-label={`Monthly ${metric === "kwh" ? "electricity consumption in kilowatt hours" : "electricity bill amount in rupees"}. ${values.length} months have verified numeric values. Missing values are not shown as zero.`}>
        {[0, .25, .5, .75, 1].map((ratio) => <g key={ratio}><line className="cw-chart-gridline" x1={plot.left} x2={plot.right} y1={y(top * ratio)} y2={y(top * ratio)} /><text className="cw-chart-label" x={plot.left - 12} y={y(top * ratio) + 3} textAnchor="end">{compact(top * ratio)}</text></g>)}
        {monthly.map((m, i) => {
          const value = m[metric];
          const missing = value == null || !Number.isFinite(value);
          const w = Math.min(24, col * .52);
          const x = plot.left + i * col + col / 2;
          return <g key={m.month} tabIndex={0} role="img" aria-label={`${m.label || m.month}: ${missing ? "No verified value" : `${number(value, 1)} ${metric === "kwh" ? "kWh" : "rupees"}`}; ${m.confirmed} of ${m.expected} bills confirmed`} onMouseEnter={() => setHovered(i)} onMouseLeave={() => setHovered(null)} onFocus={() => setHovered(i)} onBlur={() => setHovered(null)}>
            <rect x={x - col / 2 + 2} y={plot.top} width={col - 4} height={plot.bottom - plot.top + 4} fill={hovered === i ? "var(--cw-primary-soft)" : "transparent"} rx="4" />
            <rect x={x - w / 2} y={missing ? plot.bottom - 5 : y(value)} width={w} height={missing ? 5 : Math.max(value === 0 ? 1 : 2, plot.bottom - y(value))} rx="3" fill={missing ? "var(--cw-canvas)" : hovered === i ? "var(--cw-primary-ink)" : "color-mix(in srgb,var(--cw-primary) 65%,var(--cw-paper))"} stroke={missing ? "var(--cw-faint)" : "none"} strokeDasharray={missing ? "2 2" : undefined} />
            <text className="cw-chart-label" x={x} y={plot.bottom + 22} textAnchor="middle">{m.label?.slice(0,3) || m.month.slice(5)}</text>
          </g>;
        })}
      </svg>
    </div>}
    <div className="cw-chart-legend"><span><i className="cw-legend-square" />Verified bill records</span><span><i className="cw-legend-square is-missing" />No verified value</span></div>
    <div className="cw-chart-footnote"><Info size={11} /><span>Totals reflect available confirmed bills. Partial coverage is not a complete annual consumption figure.</span></div>
  </section>;
}

function Coverage({ stats }) {
  const expected = stats.expected_bills || 0;
  const confirmed = stats.confirmed_bills || 0;
  const pending = stats.review_pending_bills || 0;
  const missing = stats.missing_bills || 0;
  const percentage = expected ? Math.min(100, Math.round((confirmed / expected) * 100)) : 0;
  const radius = 59, circle = 2 * Math.PI * radius;
  const segments = [{ value: confirmed, color: "var(--cw-success)" }, { value: pending, color: "var(--cw-warning)" }, { value: missing, color: "var(--cw-line)" }];
  let offset = 0;
  return <section className="cw-surface"><div className="cw-surface-head"><div><h2>Bill completeness</h2><p className="cw-surface-subtitle">A clear view of your evidence coverage</p></div><FileCheck2 size={16} color="var(--cw-faint)" /></div>
    <div className="cw-ring-wrap"><svg viewBox="0 0 150 150" aria-hidden="true"><circle cx="75" cy="75" r={radius} fill="none" stroke="var(--cw-line)" strokeWidth="12" />{segments.map(({value,color}) => { const length = expected ? value / expected * circle : 0; const current = offset; offset += length; return <circle key={color} cx="75" cy="75" r={radius} fill="none" stroke={color} strokeWidth="12" strokeDasharray={`${Math.max(0,length)} ${circle}`} strokeDashoffset={-current} />; })}</svg><div className="cw-ring-value"><strong>{expected ? `${percentage}%` : "—"}</strong><small>{expected ? "verified coverage" : "no bills expected"}</small></div></div>
    <div className="cw-ring-legend"><div><i className="cw-legend-square" style={{background:"var(--cw-success)"}} />Confirmed<strong>{number(confirmed)}</strong></div><div><i className="cw-legend-square is-pending" />Awaiting review<strong>{number(pending)}</strong></div><div><i className="cw-legend-square is-missing" />Missing bills<strong>{number(missing)}</strong></div></div>
  </section>;
}

function ReviewStages({ projects, periodLabel }) {
  const stages = [
    { label: "Awaiting review", statuses: ["submitted", "assigned"] },
    { label: "Review in progress", statuses: ["under_review", "in_review"] },
    { label: "Changes requested", statuses: ["changes_requested", "revision_requested", "needs_revision"] },
    { label: "Awaiting final decision", statuses: ["forwarded"] },
    { label: "Completed / closed", statuses: ["completed", "approved", "certified", "rejected", "closed"] },
  ].map((stage) => ({ ...stage, value: projects.filter((p) => stage.statuses.includes(p.status)).length }));
  return <section className="cw-surface"><div className="cw-surface-head"><div><h2>Assessment progress</h2><p className="cw-surface-subtitle">{periodLabel} · Status of your assigned projects</p></div><ClipboardCheck size={17} color="var(--cw-faint)" /></div>{projects.length ? <div className="cw-stage-list">{stages.map((stage, i) => <div key={stage.label}><div className="cw-stage-label"><span>{stage.label}</span><strong>{stage.value} {stage.value === 1 ? "project" : "projects"}</strong></div><div className="cw-stage-track"><span style={{width:`${stage.value / projects.length * 100}%`,background:["var(--cw-primary-soft)", "var(--cw-primary)", "var(--cw-warning)", "var(--cw-info)", "var(--cw-success)"][i]}} /></div></div>)}</div> : <Empty Icon={ClipboardCheck} title="No assignments in this period">Your assigned projects will appear here when they are ready for review.</Empty>}</section>;
}

function MonthCoverage({ audit }) {
  return <div><div className="cw-month-cells" aria-label={`${audit.confirmed_bills} confirmed out of ${audit.expected_bills} expected bills`}>{(audit.month_status || []).map((month) => <span key={month.month} title={`${month.month}: ${pretty(month.status)}`} className={`cw-month-cell is-${month.status}`}><span className="cw-sr-only">{month.month}: {pretty(month.status)}.</span></span>)}</div><small className="cw-coverage-count">{audit.confirmed_bills} / {audit.expected_bills} confirmed</small></div>;
}

function WorkTable({ data, role, meta }) {
  const [tab, setTab] = useState(role === "reviewer" ? "projects" : "audits");
  const [search, setSearch] = useState("");
  const [showAll, setShowAll] = useState(false);
  const records = tab === "audits" ? data.audits : data.projects;
  const filtered = (records || []).filter((record) => `${record.name} ${record.city || ""} ${record.status}`.toLowerCase().includes(search.toLowerCase()));
  const items = showAll ? filtered : filtered.slice(0, 5);
  return <section className="cw-surface"><div className="cw-table-header"><div><h2>{role === "reviewer" ? "Your assessment portfolio" : role === "auditor" ? "Your assigned buildings" : "Audit & assessment portfolio"}</h2><p className="cw-surface-subtitle">{data.period_label} · Open a record to continue your work</p></div><Link className="cw-btn-link" to={tab === "projects" ? meta.projects || meta.work : meta.work}>Workspace<ArrowUpRight size={13} /></Link></div>
    <div className="cw-table-tools"><div className="cw-table-tabs" aria-label="Portfolio type">{role !== "reviewer" && <button type="button" aria-pressed={tab === "audits"} onClick={() => { setTab("audits"); setShowAll(false); }}>Energy audits<span className="cw-count">{data.audits.length}</span></button>}{role !== "auditor" && <button type="button" aria-pressed={tab === "projects"} onClick={() => { setTab("projects"); setShowAll(false); }}>Digital assessments<span className="cw-count">{data.projects.length}</span></button>}</div><label className="cw-table-search"><Search size={13} /><span className="cw-sr-only">Search portfolio</span><input value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Search records…" /></label></div>
    {items.length === 0 ? <Empty Icon={Building2} title={search ? "No matching records" : "No records for this period"}>{search ? "Try a different building name or status." : "Choose another year or open your workspace to start an assessment."}</Empty> : <div className="cw-table-scroll"><table className="cw-data-table"><thead><tr><th>Building / project</th><th>Status</th><th>{tab === "audits" ? "Monthly bill coverage" : "Assessment type"}</th><th>{tab === "audits" ? "Audit period" : "Created"}</th><th><span className="cw-sr-only">Open</span></th></tr></thead><tbody>{items.map((item) => <tr key={item.id}><td><Link to={item.href || (tab === "audits" ? meta.work : meta.projects)} className="cw-table-title">{item.name}</Link><span className="cw-table-detail">{tab === "audits" ? <><MapPin size={10} />{item.city || "Location not added"}</> : pretty(item.project_type || "Building assessment")}</span></td><td><Status value={item.status} /></td><td>{tab === "audits" ? <MonthCoverage audit={item} /> : pretty(item.certification_type || "Digital assessment")}</td><td>{tab === "audits" ? (item.start || "—") : date(item.created_at, {year:"numeric"}) || "—"}</td><td><Link className="cw-row-link" to={item.href || (tab === "audits" ? meta.work : meta.projects)} aria-label={`Open ${item.name}`}><ArrowUpRight size={13} /></Link></td></tr>)}</tbody></table></div>}
    <div className="cw-table-footer"><span>{items.length} of {filtered.length} records{search ? " matching your search" : ` in ${data.period_label}`}</span>{filtered.length > 5 ? <button className="cw-btn-link" onClick={() => setShowAll(!showAll)}>{showAll ? "Show fewer" : "Show all"}<ArrowRight size={12} /></button> : <span>Year filter applied</span>}</div>
  </section>;
}

function AttentionList({ data, role, meta }) {
  const tasks = role === "reviewer" ? data.projects.filter((p) => !done(p.status) && p.status !== "forwarded").map((p) => ({id:p.id,title:p.name,description:pretty(p.status),href:p.href,Icon:ClipboardCheck})) : [
    ...(data.stats.missing_bills ? [{id:"missing-bills",title:`${data.stats.missing_bills} bill records to upload`,description:"Complete missing monthly records to strengthen your assessment.",href:meta.work,Icon:FileText,priority:"high"}] : []),
    ...(data.stats.review_pending_bills ? [{id:"pending-bills",title:`${data.stats.review_pending_bills} bills awaiting confirmation`,description:"Review extracted fields before they contribute to your analysis.",href:meta.work,Icon:ClipboardCheck}] : []),
    ...(data.actions || []).filter((a) => !done(a.status)).map((a) => ({...a,description:a.audit_name,Icon:ClipboardList})),
  ];
  return <section className="cw-surface"><div className="cw-surface-head"><div><h2>{role === "reviewer" ? "Review priorities" : "Needs your attention"}</h2><p className="cw-surface-subtitle">The next steps that keep work moving</p></div><span className="cw-count">{tasks.length}</span></div>{tasks.length ? <div className="cw-task-list">{tasks.slice(0,4).map((task) => <Link to={task.href || meta.work} key={task.id} className="cw-task"><span className={`cw-task-icon ${task.priority === "high" ? "is-amber" : ""}`}><task.Icon size={15} /></span><div><strong>{task.title}</strong><p>{task.description}</p>{task.deadline && <span className="cw-task-date"><CalendarDays size={10} />Due {date(task.deadline)}</span>}</div><ArrowUpRight size={12} /></Link>)}</div> : <Empty Icon={CheckCheck} title="You're up to date">No open actions for the selected reporting period.</Empty>}</section>;
}

function RecentActivity({ items }) {
  return <section className="cw-surface"><div className="cw-surface-head"><div><h2>Recent activity</h2><p className="cw-surface-subtitle">Latest updates across your workspace</p></div><Clock3 size={16} color="var(--cw-faint)" /></div>{items.length ? <div className="cw-activity-list">{items.slice(0,4).map((item) => <div key={item.id} className="cw-activity"><span className={`cw-activity-marker ${item.read ? "" : "is-new"}`}><Check size={11} /></span><div className="cw-activity-copy">{item.href ? <Link to={item.href}><strong>{item.title}</strong></Link> : <strong>{item.title}</strong>}<p>{item.message}</p></div><time dateTime={item.created_at}>{date(item.created_at)}</time></div>)}</div> : <Empty Icon={Clock3} title="Activity will appear here">New requests, assignments and review updates stay connected to your account.</Empty>}</section>;
}

function SiteVisits({ visits, meta }) {
  const upcoming = visits.filter((v) => ["proposed","confirmed"].includes(v.status) && (v.selected ? [v.selected] : v.slots || []).some((slot) => new Date(slot).getTime() > Date.now()));
  return <section className="cw-surface"><div className="cw-surface-head"><div><h2>Site visit schedule</h2><p className="cw-surface-subtitle">Coordinate your next building inspection</p></div><CalendarDays size={16} color="var(--cw-faint)" /></div>{upcoming.length ? <div className="cw-task-list">{upcoming.slice(0,3).map((visit) => <Link key={visit.id} to={visit.href || meta.work} className="cw-task"><span className="cw-task-icon"><CalendarDays size={15} /></span><div><strong>{visit.audit_name}</strong><p>{visit.purpose || "Building inspection"}</p><span className="cw-task-date">{visit.selected ? date(visit.selected, {hour:"numeric",minute:"2-digit"}) : "Time to be confirmed"}</span></div><Status value={visit.status} /></Link>)}</div> : <Empty Icon={CalendarDays} title="No upcoming visits">Confirmed and proposed visits appear here when scheduled.</Empty>}</section>;
}

export default function WorkspaceDashboard({ role = "client" }) {
  const { user } = useSession();
  const [params, setParams] = useSearchParams();
  const rawYear = Number(params.get("year"));
  const year = Number.isInteger(rawYear) && rawYear >= 2000 && rawYear <= 2100 ? rawYear : new Date().getFullYear();
  const period = params.get("period") === "financial" ? "financial" : "calendar";
  const buildingId = role === "client" || role === "admin" ? params.get("building") || "" : "";
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [reload, setReload] = useState(0);
  const [downloading, setDownloading] = useState(false);
  const meta = roleMeta[role] || roleMeta.client;
  const Icon = meta.Icon;

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true); setError("");
    api.get("/workspace/dashboard", { params: { year, period, ...(buildingId ? {building_id:buildingId} : {}) }, signal:controller.signal }).then(({data: result}) => {
      if (!controller.signal.aborted) setData(result);
    }).catch((e) => { if (!controller.signal.aborted) setError(apiError(e.response?.data?.detail)); }).finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [year, period, buildingId, role, reload]);
  const years = useMemo(() => [...new Set([new Date().getFullYear(), year, ...(data?.available_years || [])])].sort((a,b) => b-a), [data?.available_years, year]);
  const changeFilter = (key, value) => { const next = new URLSearchParams(params); if (value) next.set(key, value); else next.delete(key); setParams(next); };
  const downloadTemplate = async () => {
    setDownloading(true);
    try {
      const result = await api.get("/energy/template", {responseType:"blob"});
      const url = URL.createObjectURL(result.data);
      const anchor = document.createElement("a"); anchor.href = url; anchor.download = "ClimateWallah_Building_Data_Template.xlsx"; anchor.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      toast.success("Building data template downloaded");
    } catch (e) { toast.error("Couldn't download the template. Please try again."); }
    finally { setDownloading(false); }
  };

  let statsCards = [];
  if (data) {
    const s = data.stats;
    const coverage = s.expected_bills ? `${Math.round(s.confirmed_bills / s.expected_bills * 100)}%` : "—";
    if (role === "reviewer") statsCards = [
      {label:"Assigned assessments",value:number(s.projects),Icon:FolderIcon,detail:<>In the selected reporting period</>,tone:"forest"},
      {label:"Awaiting your review",value:number(s.pending_review_projects ?? s.active_projects),Icon:ClipboardCheck,detail:<>Assigned reviews and requested revisions</>,tone:"amber"},
      {label:"Review submissions",value:number(s.reviewed_projects ?? s.completed_projects),Icon:FileCheck2,detail:<>Submitted for final decision or closed</>,tone:"blue"},
      {label:"Review completion",value:s.projects ? `${Math.round((s.reviewed_projects ?? s.completed_projects) / s.projects * 100)}%` : "—",Icon:CheckCheck,detail:<>{s.reviewed_projects ?? s.completed_projects} of {s.projects} reviews submitted or closed</>,tone:"forest"},
    ]; else if (role === "auditor") statsCards = [
      {label:"Assigned audits",value:number(s.audits),Icon:Building2,detail:<><strong>{s.active_audits} active</strong> in this reporting period</>,tone:"forest"},
      {label:"Professional reports",value:number(s.professional_reports),Icon:FileCheck2,detail:<>Issued review records, excluding revoked</>,tone:"blue"},
      {label:"Bill completeness",value:coverage,Icon:ClipboardCheck,detail:<>{s.confirmed_bills} of {s.expected_bills} bill records confirmed</>,tone:"amber"},
      {label:"Upcoming visits",value:number(s.upcoming_visits),Icon:CalendarDays,detail:<>Proposed or confirmed inspections</>,tone:"forest"},
    ]; else if (role === "admin") statsCards = [
      {label:"Buildings in portfolio",value:number(s.buildings),Icon:Building2,detail:<>Buildings with work in this reporting period</>,tone:"forest"},
      {label:"Energy audits",value:number(s.audits),Icon:Zap,detail:<><strong>{s.active_audits} active</strong> · {s.completed_audits} completed</>,tone:"amber"},
      {label:"Digital assessments",value:number(s.projects),Icon:Layers3,detail:<><strong>{s.active_projects} active</strong> · {s.completed_projects} completed</>,tone:"blue"},
      {label:"Bill completeness",value:coverage,Icon:ClipboardCheck,detail:<>{s.confirmed_bills} of {s.expected_bills} bill records confirmed</>,tone:"forest"},
    ]; else statsCards = [
      {label:"Energy audits",value:number(s.audits),Icon:Zap,detail:<><strong>{s.active_audits} active</strong> · {s.completed_audits} completed</>,tone:"forest"},
      {label:"Digital assessments",value:number(s.projects),Icon:Layers3,detail:<><strong>{s.active_projects} active</strong> · {s.completed_projects} completed</>,tone:"blue"},
      {label:"Verified electricity",value:compact(s.total_kwh),unit:s.total_kwh != null ? "kWh" : "",Icon:Leaf,detail:<>From available confirmed bill records</>,tone:"forest"},
      {label:"Bill completeness",value:coverage,Icon:ClipboardCheck,detail:<>{s.confirmed_bills} of {s.expected_bills} bill records confirmed</>,tone:"amber"},
    ];
  }

  return <div className="cw-dashboard" data-testid={`${role}-enterprise-dashboard`}>
    <div className="cw-dashboard-head"><div><p className="cw-eyebrow">{meta.eyebrow}</p><h1>{meta.title}</h1><p>Welcome back{user?.name ? `, ${user.name.split(" ")[0]}` : ""}. Here is where things stand.</p></div><div className="cw-dashboard-date"><CalendarDays size={13} />{new Date().toLocaleDateString("en-IN",{day:"numeric",month:"long",year:"numeric"})}</div></div>
    <div className="cw-dashboard-filterbar"><div className="cw-filters"><div className="cw-filter-control"><CalendarDays size={13} /><label htmlFor="cw-dashboard-year">Reporting year</label><select id="cw-dashboard-year" aria-label="Reporting year" value={year} onChange={(e) => changeFilter("year",e.target.value)}>{years.map((y) => <option key={y} value={y}>{period === "financial" ? `FY ${y}–${String(y+1).slice(2)}` : y}</option>)}</select></div><div className="cw-filter-control"><select aria-label="Reporting period" value={period} onChange={(e) => changeFilter("period",e.target.value)}><option value="calendar">Calendar year · Jan–Dec</option><option value="financial">Financial year · Apr–Mar</option></select></div>{(role === "client" || role === "admin") && <div className="cw-filter-control"><Building2 size={13} /><select aria-label="Filter by building" value={buildingId} onChange={(e) => changeFilter("building",e.target.value)}><option value="">All buildings</option>{(data?.buildings || []).map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</select></div>}<button className="cw-btn" aria-label="Refresh dashboard" title="Refresh dashboard" onClick={() => setReload((v) => v+1)} disabled={loading}><RefreshCw size={13} className={loading ? "animate-spin" : ""} /></button></div>{role !== "reviewer" ? <button className="cw-btn" onClick={downloadTemplate} disabled={downloading}>{downloading ? <Loader2 size={13} className="animate-spin" /> : <ArrowDownToLine size={13} />}Data template</button> : <Link to={meta.work} className="cw-btn"><ClipboardList size={13} />Review queue</Link>}</div>
    {loading ? <div className="cw-loading-lines" aria-busy="true" aria-label="Loading workspace data"><div className="cw-loading-block" /><div className="cw-stat-grid">{[1,2,3,4].map((i) => <div key={i} className="cw-loading-block" />)}</div><div className="cw-loading-block" style={{height:280}} /><span className="cw-sr-only">Loading your workspace…</span></div> : error ? <div className="cw-dashboard-error" role="alert"><TriangleAlert size={23} /><div><h2>We couldn't load your workspace</h2><p>{error}</p><button className="cw-btn" onClick={() => setReload((v) => v+1)}><RefreshCw size={13} />Try again</button></div></div> : data && <>
      <section className="cw-hero-band"><div><span className="cw-hero-kicker"><Leaf size={12} />{data.period_label} OVERVIEW {(user?.is_demo || data.quality?.demo_records_included) && <span className="cw-demo-label">{user?.is_demo ? "DEMO WORKSPACE" : "INCLUDES SAMPLE RECORDS"}</span>}</span><h2>{meta.heading}</h2><p>{meta.description}</p><div className="cw-hero-meta"><span><ShieldCheck size={12} />{role === "reviewer" ? `${data.stats.projects} assigned assessment${data.stats.projects === 1 ? "" : "s"}` : `${data.stats.buildings} building${data.stats.buildings === 1 ? "" : "s"} in your portfolio`}</span><Link to={meta.work} className="inline-flex items-center gap-1 text-inherit hover:underline">{meta.action}<Icon size={12} /></Link></div></div><BuildingIllustration /></section>
      {(role === "auditor" && user?.auditor_status !== "approved") && <div className="cw-note-banner is-warning"><Info size={16} /><span>Your auditor profile is {pretty(user?.auditor_status || "pending")}. <Link to="/auditor/energy" className="underline">Open your workspace</Link> to check credentials and approval before assignments become available.</span></div>}
      {(role === "reviewer" && user?.reviewer_status !== "approved") && <div className="cw-note-banner is-warning"><Info size={16} /><span>Your reviewer profile is {pretty(user?.reviewer_status || "pending")}. <Link to="/reviewer/account" className="underline">View your application and plan</Link> for the next steps.</span></div>}
      <div className="cw-stat-grid">{statsCards.map((card) => <StatCard key={card.label} {...card} />)}</div>
      <div className="cw-dashboard-grid">{role === "reviewer" ? <ReviewStages projects={data.projects} periodLabel={data.period_label} /> : <ConsumptionChart monthly={data.monthly} periodLabel={data.period_label} />}{role === "reviewer" ? <AttentionList data={data} role={role} meta={meta} /> : <Coverage stats={data.stats} />}</div>
      {(role === "client" || role === "admin") && data.buildings.length > 0 && <section><div className="cw-section-heading"><h2>{buildingId ? "Selected building" : "Your building portfolio"}</h2><Link className="cw-btn-link" to={meta.work}>Manage buildings<ArrowUpRight size={13} /></Link></div><div className="cw-building-grid">{(buildingId ? data.buildings.filter((b) => b.id === buildingId) : data.buildings.slice(0,3)).map((b) => <button key={b.id} className={`cw-building-card ${buildingId === b.id ? "is-active" : ""}`} onClick={() => changeFilter("building",buildingId === b.id ? "" : b.id)} aria-pressed={buildingId === b.id}><span className="cw-building-icon"><Building2 size={23} strokeWidth={1.3} /></span><span className="cw-building-copy"><strong>{b.name}</strong><small>{b.city || "Location not added"} · {pretty(b.kind || "Building")}</small><p>{b.area ? `${number(b.area)} m² floor area` : "View building records"}</p></span><ArrowUpRight size={13} /></button>)}</div></section>}
      <div className="cw-dashboard-grid"><WorkTable data={data} role={role} meta={meta} />{role === "reviewer" ? <RecentActivity items={data.activity} /> : <AttentionList data={data} role={role} meta={meta} />}</div>
      {role !== "reviewer" && <div className="cw-dashboard-grid"><RecentActivity items={data.activity} /><SiteVisits visits={data.visits} meta={meta} /></div>}
      {role !== "reviewer" && <div className="cw-quality-note"><CircleHelp size={12} /><span>{data.quality?.note || "Consumption figures use confirmed bill records only. Missing months and incomplete coverage require review."}{data.quality?.duplicate_bills_excluded > 0 ? ` ${data.quality.duplicate_bills_excluded} duplicate bill records excluded.` : ""} Financial amounts are bill totals, not a forecast of savings.</span></div>}
      {role === "reviewer" && <div className="cw-quality-note"><ShieldCheck size={12} /><span>Reviewers assess evidence and recommend points. Final assessment decisions remain with the administrator.</span></div>}
    </>}
  </div>;
}

// Keeping the icon reference stable avoids creating a new component on each render.
const FolderIcon = Layers3;
