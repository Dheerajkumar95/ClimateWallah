import type {BillingReport, EarningBalance, ReportGroup} from "@/types/admin";
import React, { useEffect, useState } from "react";
import { Download, RefreshCw } from "lucide-react";
import { toast } from "sonner";
import { api } from "@/lib/api";
import { money } from "@/lib/razorpay";
import "./finance.css";

const path = "/admin/portal/billing-report";
const services = {certification:"Building certification", energy:"Energy audit", reviewer:"Reviewer plan", auditor:"Auditor plan", other:"Other"};
const states = {successful:"Successful", failed:"Failed", pending:"Pending", attention:"Needs attention", refunded:"With refunds"};
const empty = {q:"", start:"", end:"", role:"", service:"", state:""};
const date = new Intl.DateTimeFormat("en-IN", {timeZone:"Asia/Kolkata", day:"numeric", month:"short", year:"numeric"});

function Select({label, options, value, change}: {label: string; options: Record<string, string>; value: string; change: (value: string) => void}) {
  return <label>{label}<select value={value} onChange={e => change(e.target.value)}>
    <option value="">All</option>{Object.entries(options).map(([key,text]) => <option key={key} value={key}>{text}</option>)}
  </select></label>;
}

function Breakdown({title, values}: {title: string; values: [string, number][]}) {
  const max = Math.max(1, ...values.map(([,n]) => n));
  return <div><h3>{title}</h3>{values.map(([label,n]) => <div key={label} className="fin-line">
    <span>{label}</span><strong>{money(n)}</strong><div><i style={{width:(100*n/max)+"%"}}/></div>
  </div>)}</div>;
}

function ProfessionalBalances({revision}: {revision: number | string}) {
  const [rows, setRows] = useState<EarningBalance[] | false | null>(null);
  useEffect(() => {
    const ctrl = new AbortController();
    api.get(path+"/balances",{signal:ctrl.signal}).then(r => setRows(r.data))
      .catch(() => {if (!ctrl.signal.aborted) setRows(false);});
    return () => ctrl.abort();
  },[revision]);
  if (!rows) return <p role="status">{rows === false ? "Professional balances unavailable. Refresh to retry." : "Loading professional balances…"}</p>;
  const sums = (kind: string) => Object.entries({pending:"Pending approval",approved:"Awaiting payout",processing:"In transfer",paid:"Paid"})
    .map(([key,label]): [string, number]=>[label,rows.find(r=>r._id.kind===kind && r._id.status===key)?.amount || 0]);
  return <section className="cw-billing-section cw-raised cw-fin">
    <h2>Professional earnings</h2><p>All projects · Current balances, independent of payment filters</p>
    <div className="fin-split"><Breakdown title="Reviewers" values={sums("project_review")}/>
      <Breakdown title="Auditors" values={sums("energy_audit")}/></div>
  </section>;
}

export default function FinanceDashboard({revision}: {revision: number | string}) {
  const [draft, edit] = useState(empty);
  const [request, setRequest] = useState<{params: Partial<typeof empty>; page: number}>({params:{},page:1});
  const [result, setResult] = useState<BillingReport | false | null>(null);
  const [exporting, setExporting] = useState(false);
  const [refresh, reload] = useState(0);
  const {params,page} = request;
  useEffect(() => {
    const ctrl = new AbortController();
    setResult(null);
    api.get(path, {params:{...params,page},signal:ctrl.signal})
      .then(r=>{if (!ctrl.signal.aborted) setResult(r.data);})
      .catch(()=>{if (!ctrl.signal.aborted) setResult(false);});
    return () => ctrl.abort();
  },[request,params,page,revision,refresh]);

  async function download() {
    setExporting(true);
    try {
      const {data} = await api.get(path+"/export",{params,responseType:"blob"});
      const href = URL.createObjectURL(data);
      const anchor = document.createElement("a");
      anchor.href=href;
      anchor.download="ClimateWallah-transactions.csv";
      anchor.click();
      setTimeout(()=>URL.revokeObjectURL(href),1000);
    } catch { toast.error("Could not export transactions. Check billing access and retry."); }
    finally { setExporting(false); }
  }

  const groups = (result as BillingReport | null)?.groups || [];
  const sum = (key: "gross" | "refund" | "count", condition: (group: ReportGroup["_id"]) => boolean = ()=>true) => groups.reduce((n,g)=>n+(condition(g._id)?g[key]:0),0);
  const gross = sum("gross"), refund = sum("refund");
  const net = (keys: string[]) => sum("gross", x=>keys.includes(x.service))-sum("refund", x=>keys.includes(x.service));
  const update = (key: keyof typeof empty) => (value: string) => edit({...draft,[key]:value});
  const applied = Object.fromEntries(Object.entries(draft).filter(([,v])=>v));
  const dirty = JSON.stringify(applied)!==JSON.stringify(params);
  return <>
    <section className="cw-billing-section cw-raised cw-fin" aria-label="Financial dashboard">
      <div className="fin-head"><div><h2>Financial dashboard</h2><p>Orders created in India time · INR including GST</p></div>
        <button className="cw-control cw-control-secondary" onClick={()=>reload(n=>n+1)}><RefreshCw size={15}/> Refresh report</button></div>
      <form className="fin-filter" onSubmit={e=>{e.preventDefault();setRequest({params:applied,page:1});}}>
        <label>Search transactions<input type="search" maxLength={100} placeholder="Name, invoice or reference" value={draft.q} onChange={e=>update("q")(e.target.value)}/></label>
        <label>From<input type="date" max={draft.end} value={draft.start} onChange={e=>update("start")(e.target.value)}/></label>
        <label>Through<input type="date" min={draft.start} value={draft.end} onChange={e=>update("end")(e.target.value)}/></label>
        <Select label="Customer" options={{client:"Client",reviewer:"Reviewer",auditor:"Auditor"}} value={draft.role} change={update("role")}/>
        <Select label="Service" options={services} value={draft.service} change={update("service")}/>
        <Select label="Payment status" options={states} value={draft.state} change={update("state")}/>
        <div className="fin-actions"><button className="cw-control cw-control-primary">Apply filters</button>
          <button type="button" className="cw-control cw-control-secondary" onClick={()=>{edit(empty);setRequest({params:{},page:1});}}>Reset</button></div>
      </form>
      {dirty && <p role="status">Apply filters to update results and export.</p>}
      {!result ? <p role="status">{result===false?"Report unavailable. Refresh to retry.":"Loading transactions…"}</p> : <>
        <div className="fin-totals">{[["Net collections",gross-refund],["Gross collections",gross],["Processed refunds",refund]].map(([k,v])=>
          <div key={k}><span>{k}</span><strong>{money(v)}</strong></div>)}</div>
        <div className="fin-counts">{Object.entries(states).filter(([key])=>key!=="refunded").map(([key,label])=>
          <span key={key}>{label} <b>{sum("count",x=>x.state===key)}</b></span>)}</div>
        <div className="fin-split">
          <Breakdown title="Net by service" values={Object.entries(services).filter(([k])=>k!=="other"||groups.some(g=>g._id.service==="other")).map(([k,v]): [string, number]=>[v,net([k])])}/>
          <Breakdown title="Net by customer" values={[["Clients",net(["energy","certification"])],["Reviewers",net(["reviewer"])],["Auditors",net(["auditor"])]]}/>
        </div>
        <div className="fin-head"><h3>Transactions · {result.total}</h3>
          {result.can_export && <button className="cw-control cw-control-secondary" disabled={dirty||exporting||!result.total} onClick={download}>
            <Download size={16}/>{exporting?"Preparing CSV…":"Export CSV"}</button>}</div>
        {result.rows.map(row=><article key={row.id} className="fin-row">
          <div><strong>{row.name || row.public_id || row.owner_id}</strong><small>{row.reference} · {date.format(new Date(row.created_at))}</small></div>
          <div>{(services as Record<string, string>)[row.service]}<small>{row.plan==="expert"?"Expert assistance":row.invoice_number || row.provider}</small></div>
          <span className={"fin-pill "+row.state}>{row.refunded_paise ? (row.refunded_paise===row.amount_paise?"Refunded":"Part refunded") : (states as Record<string, string>)[row.state]}</span>
          <div><strong>{money(row.amount_paise)}</strong>{row.refunded_paise>0 && <small>Refund {money(row.refunded_paise)}</small>}</div>
        </article>)}
        {!result.total && <p>No matching orders. Try resetting the filters.</p>}
        {result.total>result.page_size && <div className="fin-actions">
          <button className="cw-control" disabled={page===1} onClick={()=>setRequest({params,page:page-1})}>Previous</button>
          <span>{page} / {Math.ceil(result.total/result.page_size)}</span>
          <button className="cw-control" disabled={page*result.page_size>=result.total} onClick={()=>setRequest({params,page:page+1})}>Next</button>
        </div>}
      </>}
    </section>
    <ProfessionalBalances revision={revision+":"+refresh}/>
  </>;
}
