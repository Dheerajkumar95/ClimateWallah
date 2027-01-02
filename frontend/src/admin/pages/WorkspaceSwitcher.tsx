import type {SignedInSession} from "@/lib/principal";
import type {OverviewKey, OverviewRecord, OverviewReport} from "@/types/admin";
import type {LucideIcon} from "lucide-react";
import type {Principal} from "@/lib/principal";
import React,{useEffect,useState} from "react";
import {firstName} from "@/lib/names";
import {Link,useSearchParams} from "react-router-dom";
import {Folder,TrendingUp,Clock,CheckCircle2,Users,ClipboardList,Zap,IndianRupee,RefreshCw,SlidersHorizontal,Maximize2,Minimize2,Building2,ChevronRight} from "lucide-react";
import {toast} from "sonner";
import WorkspaceDashboard from "@/workspace/WorkspaceDashboard";
import {Panel} from "@/theme/Controls";
import {useAuth} from "@/context/AuthContext";
import {api} from "@/lib/api";
import {Count,Spark,StatusRing,summary,Trend,Trends} from "./OverviewCharts";
import "./overviewMotion.css";

const info: Record<string, [string, LucideIcon, string]>={
  total:["Total projects",Folder,"Projects created during the selected period."],
  active:["Active projects",TrendingUp,"Open projects outside the assignment and final review queues."],
  pending:["Pending review",Clock,"Submitted projects awaiting assignment or forwarded for a decision."],
  completed:["Completed",CheckCircle2,"Closed assessments include certified and rejected decisions."],
  client:["New clients",Users,"Client registrations in the selected period."],
  reviewer:["New reviewers",ClipboardList,"Reviewer registrations in the selected period."],
  auditor:["New auditors",Zap,"Auditor registrations in the selected period."],
  revenue:["Revenue",IndianRupee,"Paid INR orders less processed refunds, grouped by payment date."]
};
function stamp(time?: string){
  return time ? new Date(time).toLocaleString("en-IN",{day:"numeric",month:"short",hour:"2-digit",minute:"2-digit",timeZone:"Asia/Kolkata"}) : "—";
}
function RecordList({items,open}: {items: OverviewRecord[]; open: (record: OverviewRecord) => void}) {
  return items.length?items.map(item=><button className="ov-record" key={item.module+item.id} onClick={()=>open(item)}>
    <span className="ov-icon">{item.module==="energy"?<Zap size={17}/>:<Building2 size={17}/>}</span>
    <span><b>{item.name || "Untitled project"}</b><small>{item.module==="energy"?"Energy audit":"Certification"} · {String(item.status||"").replaceAll("_"," ")}</small></span>
    <small>{stamp(item.updated_at||item.created_at)}</small><ChevronRight size={15}/>
  </button>):<p>No projects to show.</p>;
}
function Customize({data,close,save}: {data: OverviewReport; close: () => void; save: (cards: OverviewKey[]) => void}){
  const [cards,set]=useState(data.cards),[busy,wait]=useState(false),[error,fail]=useState("");
  async function submit(){
    wait(true);fail("");
    try{
      const r=await api.put("/admin/overview/cards",{cards});
      save(r.data.cards);toast.success("Overview updated");
    }catch{fail("Could not save cards. Check your access and try again.");}
    finally{wait(false);}
  }
  return <Panel title="Customize overview" close={()=>{if(!busy)close();}}>
    <div className="ov-panel"><p>Choose up to four cards. Selection order sets the display order.</p>
    {(Object.keys(data.series) as OverviewKey[]).map(k=><label key={k}><input type="checkbox" checked={cards.includes(k)} disabled={busy||(!cards.includes(k)&&cards.length>=4)}
      onChange={()=>set(cards.includes(k)?cards.filter(x=>x!==k):[...cards,k])}/>{info[k][0]}</label>)}
    {error && <p role="alert">{error}</p>}
    <div className="ov-row"><button disabled={busy} onClick={()=>set((Object.keys(data.series) as OverviewKey[]).slice(0,4))}>Reset</button>
      <button className="ov-primary" disabled={!cards.length||busy} onClick={submit}>{busy?"Saving…":"Save changes"}</button></div></div>
  </Panel>;
}
function Overview({user}: {user: Principal}){
  const [period,range]=useState("30"),[reload,refresh]=useState(0),[data,update]=useState<OverviewReport | null>(null);
  const [focus,toggle]=useState(false),[modal,open]=useState<string | OverviewRecord | null>(null),[loading,load]=useState(true),[error,fail]=useState(false);
  useEffect(()=>{
    const controller=new AbortController();
    load(true);fail(false);
    api.get("/admin/overview",{params:{period},signal:controller.signal}).then(r=>{
      if(!controller.signal.aborted) update(r.data);
    }).catch(()=>{if(!controller.signal.aborted)fail(true);}).finally(()=>{if(!controller.signal.aborted)load(false);});
    return ()=>controller.abort();
  },[period,reload]);
  useEffect(()=>{
    if(!focus)return;
    const key=(e: KeyboardEvent)=>{if(e.key==="Escape"&&!document.querySelector("dialog[open]"))toggle(false);};
    window.addEventListener("keydown",key);
    return ()=>window.removeEventListener("keydown",key);
  },[focus]);
  const hour=Number(new Date().toLocaleString("en-GB",{hour:"2-digit",timeZone:"Asia/Kolkata",hourCycle:"h23"}));
  const close=()=>open(null);
  const series=data?.series;
  const record=typeof modal==="object"?modal:null;
  const detail=typeof modal==="string"&&info[modal]?summary(series![modal as OverviewKey]!):null;
  return <div className={"ov "+(focus?"ov-focus":"")} data-testid="admin-enterprise-dashboard">
    <div className="ov-row ov-head">
      <div><h1>Good {hour<12?"morning":hour<17?"afternoon":"evening"}, {firstName(user.name)||"Admin"}</h1>
        <p>{data?"Updated "+stamp(data.updated)+" IST · Demo data excluded":"Enterprise overview"}</p></div>
      <div className="ov-tools">
        <select aria-label="Overview period" value={period} onChange={e=>{update(null);range(e.target.value);}}>
          <option value="7">Last 7 days</option><option value="30">Last 30 days</option><option value="12m">Last 12 months</option>
        </select>
        <button aria-label="Refresh overview" title="Refresh overview" onClick={()=>refresh(x=>x+1)} disabled={loading}><RefreshCw size={16} className={loading?"ov-spin":""}/></button>
        <button aria-label={focus?"Exit focus mode":"Focus mode"} title="Toggle focus mode" onClick={()=>toggle(!focus)}>{focus?<Minimize2 size={16}/>:<Maximize2 size={16}/>}</button>
        {!!data?.cards.length && <button className="ov-primary" disabled={loading} onClick={()=>open("custom")}><SlidersHorizontal size={16}/>Customize</button>}
      </div>
    </div>
    {error&&<p role="alert">Could not refresh the overview. {data?"Showing the last successful update. ":""}<button onClick={()=>refresh(x=>x+1)}>Retry</button></p>}
    {!data&&loading&&<div className="ov-skeleton" aria-label="Loading overview" role="status"/>}
    {data&&<>
      {!data.cards.length&&<p>Your account has no project, billing or people metrics. Use your assigned modules in the sidebar.</p>}
      <div className="ov-cards">{data.cards.map((key,index)=>{
        const [label,Icon]=info[key],s=summary(series![key]!);
        return <button key={key} className="ov-box ov-card" style={{animationDelay:index*45+"ms"}} onClick={()=>open(key)}>
          <span className="ov-name"><span className="ov-icon"><Icon size={18}/></span>{label}</span>
          <Count value={s.value} cash={key==="revenue"}/>
          {key!=="revenue"&&s.value>0&&<Spark values={s.current}/>}
          <Trend change={s.change}/> <small>vs prior period</small>
        </button>;
      })}</div>
      <div className="ov-split"><Trends key={period} data={data}/>{series!.total&&<StatusRing series={series!} open={open}/>}</div>
      {series!.total&&<div className="ov-split">{(["queue","recent"] as const).map(k=><section className="ov-box" key={k}>
        <div className="ov-row"><h2>{k==="queue"?"Pending approvals":"Recent activity"}</h2>
          {data[k].length>3&&<button className="ov-link" onClick={()=>open(k)}>Show more ↗</button>}</div>
        <p>{k==="queue"?"Assignment and final decisions":"Latest project updates"} · All dates</p>
        <RecordList items={data[k].slice(0,3)} open={open}/>
      </section>)}</div>}
      <div className="ov-row"><small>Project status reflects the current stage of projects created in the selected period.</small>
        {!user.delegated&&<Link to="/admin?portfolio=1">Year & building portfolio ↗</Link>}</div>
    </>}
    {modal==="custom"?<Customize data={data!} close={close} save={cards=>{update({...data!,cards});close();}}/>:modal&&
      <Panel title={record?record.name:detail?info[modal as OverviewKey][0]:modal==="queue"?"Pending approvals":"Recent activity"} close={close}>
        <div className="ov-panel">
          {detail?<><p>{info[modal as OverviewKey][2]}</p><Count value={detail.value} cash={modal==="revenue"}/>
            <p>Previous period</p><Count value={detail.prior} cash={modal==="revenue"}/>
            {modal==="revenue"&&<Link to="/admin/certification/billing">Open financial dashboard ↗</Link>}
            {series!.total&&["total","pending","active","completed"].includes(modal as string)&&
              <table className="ov-compare">
                <caption>Project status by creation period</caption>
                <thead><tr><th scope="col">Status</th><th scope="col">Selected</th><th scope="col">Previous</th></tr></thead>
                <tbody>{(["active","pending","completed"] as const).map(key=>{
                  const {value,prior}=summary(series![key]!);
                  return <tr key={key}><th scope="row">{info[key][0]}</th>
                    <td>{value.toLocaleString("en-IN")}</td><td>{prior.toLocaleString("en-IN")}</td></tr>;
                })}</tbody>
              </table>}</>
          :record?<><p>{record.module==="energy"?"AI Energy Audit":"Building Certification"} · {String(record.status).replaceAll("_"," ")}</p>
            <p>Updated {stamp(record.updated_at||record.created_at)} IST</p>
            <Link to={record.module==="energy"?"/admin/energy":"/admin/certification/projects"}>Open project list ↗</Link></>
          :<><p>Latest eight records across all dates</p><RecordList items={data![modal as "queue" | "recent"]} open={open}/></>}
        </div>
      </Panel>}
  </div>;
}
export default function WorkspaceSwitcher(){
  const {user}=useAuth() as SignedInSession;
  const [params]=useSearchParams();
  if(!user!.delegated && (params.has("portfolio")||params.has("year")||params.has("building")||params.has("period")))
    return <><Link className="cw-btn mb-4" to="/admin">← Overview</Link><WorkspaceDashboard role="admin"/></>;
  return <Overview key={user!.id} user={user}/>;
}
