import type {OverviewKey, OverviewReport, Series} from "@/types/admin";
import React,{useEffect,useRef,useState} from "react";

const format = (n: number,cash=false) => (cash?"₹":"")+new Intl.NumberFormat("en-IN",{maximumFractionDigits:2}).format(cash?n/100:n);
const sum = (a: number[]) => a.reduce((x,y)=>x+y,0);
export function summary(arr: number[]) {
  const current=arr.slice(arr.length/2), previous=arr.slice(0,arr.length/2);
  const value=sum(current), prior=sum(previous);
  return {current,previous,value,prior,change:prior?100*(value-prior)/prior:null};
}
export function Count({value,cash}: {value: number; cash?: boolean}) {
  const ref=useRef<HTMLElement>(null);
  useEffect(()=>{
    const el=ref.current;
    if (!value || window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    let start=performance.now(), id: number;
    const tick=(t: number)=>{
      const f=Math.max(0,Math.min(1,(t-start)/650));
      el!.textContent=format(Math.round(value*(1-(1-f)**3)),cash);
      if(f<1) id=requestAnimationFrame(tick);
    };
    id=requestAnimationFrame(tick);
    return ()=>cancelAnimationFrame(id);
  },[value,cash]);
  return <strong className="ov-big" ref={ref}>{format(value,cash)}</strong>;
}
export function Trend({change}: {change: number | null}) {
  return <span className={"ov-trend "+(change==null || !change?"neutral":change<0?"down":"")}>
    {change==null?"No baseline":(change>0?"↗ ":change<0?"↘ ":"")+Math.abs(change).toFixed(1)+"%"}
  </span>;
}
function curve(points: number[][]) {
  return points.map(([x,y],i)=>{
    if(!i) return "M"+x+" "+y;
    const [a,b]=points[i-1],m=(x+a)/2;
    return "C"+m+" "+b+" "+m+" "+y+" "+x+" "+y;
  }).join(" ");
}
export function Spark({values}: {values: number[]}) {
  const max=Math.max(...values,1);
  return <svg aria-hidden="true" className="ov-spark" viewBox="0 0 100 38">
    <path pathLength="1" className="ov-draw" d={curve(values.map((n,i)=>[i*100/(values.length-1),35-n/max*32]))} fill="none" stroke="currentColor" strokeWidth="2"/>
  </svg>;
}
function date(day: string,monthly: boolean) {
  return new Date(day+"T00:00:00Z").toLocaleDateString("en-GB",{timeZone:"UTC",month:"short",...(monthly?{year:"2-digit"}:{day:"numeric"})});
}
export function Trends({data}: {data: OverviewReport}) {
  const [tab,choose]=useState("revenue"),[hover,point]=useState<number | null>(null);
  const keys=(["revenue","total"] as const).filter(k=>data.series[k]);
  const active=keys.includes(tab as "revenue" | "total")?tab as "revenue" | "total":keys[0];
  if(!active) return null;
  const cash=active==="revenue", {value,change,current,previous}=summary(data.series[active]!);
  const n=current.length, monthly=n===12;
  const peak=Math.max(...current,...previous,1);
  const step=10**Math.floor(Math.log10(peak/4));
  const limit=Math.max(4,Math.ceil(peak/4/step)*step*4);
  const xy=(v: number,i: number)=>[i*600/(n-1),200-v/limit*195];
  const line=curve(current.map(xy));
  const pos=hover===null?null:Math.min(hover,n-1);
  const at=(e: React.PointerEvent<HTMLElement>)=>{const r=e.currentTarget.getBoundingClientRect();point(Math.round(Math.max(0,Math.min(1,(e.clientX-r.left)/r.width))*(n-1)));};
  const axis=new Intl.NumberFormat("en-IN",{notation:"compact",maximumFractionDigits:2});
  return <section className="ov-box">
    <div className="ov-row"><h2>{cash?"Revenue overview":"Project volume"}</h2>
      {keys.length>1 && <div className="ov-tabs">{keys.map(k=><button key={k} aria-pressed={active===k} onClick={()=>{choose(k);point(null);}}>{k==="total"?"Projects":"Revenue"}</button>)}</div>}
    </div>
    <div className="ov-row"><div><Count value={value} cash={cash}/> <Trend change={change}/></div>
      <small className="ov-legend">Selected period　<span>Previous</span></small></div>
    <div className="ov-plot" tabIndex={0} role="group" aria-label="Period comparison. Use left and right arrows for details."
      onPointerMove={at} onPointerDown={at} onPointerLeave={()=>point(null)} onBlur={()=>point(null)}
      onKeyDown={e=>{if(["ArrowLeft","ArrowRight"].includes(e.key)){e.preventDefault();point(Math.max(0,Math.min(n-1,(pos??0)+(e.key==="ArrowLeft"?-1:1))));}if(e.key==="Escape")point(null);}}>
      {[0,1,2,3,4].map(j=><div className="ov-rule" key={j} style={{top:(100-j*24.375)+"%"}}><span>{cash?"₹":""}{axis.format(limit*j/(cash?400:4))}</span></div>)}
      <svg key={active+n} viewBox="0 0 600 200" preserveAspectRatio="none" aria-hidden="true">
        <defs><linearGradient id="ovWash" x2="0" y2="1"><stop stopColor="#51bf8b" stopOpacity=".35"/><stop offset="1" stopColor="#51bf8b" stopOpacity=".02"/></linearGradient></defs>
        <path d={line+"V200H0Z"} fill="url(#ovWash)"/>
        <path d={curve(previous.map(xy))} stroke="#91a99f" strokeWidth="2" strokeDasharray="5 5" fill="none" vectorEffect="non-scaling-stroke"/>
        <path className="ov-draw" pathLength="1" d={line} fill="none" stroke="#12845c" strokeWidth="3" vectorEffect="non-scaling-stroke"/>
      </svg>
      {[0,1,2,3,4].map(j=>{const i=Math.round((n-1)*j/4);return <span className={"ov-label "+(j%2?"ov-minor":"")} key={i} style={{left:i*100/(n-1)+"%"}}>{date(data.days[i+n],monthly)}</span>;})}
      {pos!=null && <div className="ov-line" style={{left:100*pos/(n-1)+"%"}}>
        <div role="status" className="ov-tip" style={pos>=(n-1)/2?{right:0}:{left:0}}>
          {date(data.days[pos+n],monthly)} · {format(current[pos],cash)}<br/>{date(data.days[pos],monthly)} · {format(previous[pos],cash)}
        </div></div>}
    </div>
    <small>{cash?"INR collected by payment date, less processed refunds":"Projects created in each interval"} · IST</small>
  </section>;
}
export function StatusRing({series,open}: {series: Series; open: (key: string) => void}) {
  const total=summary(series.total!).value;
  let offset=0;
  const parts=[["completed","Completed","#10654d"],["active","Active projects","#65bb94"],["pending","Pending review","#efb661"]].map(([key,label,color])=>{
    const value=summary(series[key as OverviewKey]!).value,percent=total?100*value/total:0;
    const part={key,label,color,value,percent,offset};offset+=percent;return part;
  });
  return <section className="ov-box"><div className="ov-row"><h2>Project status</h2><button className="ov-link" onClick={()=>open("total")}>Compare status ↗</button></div>
    <div className="ov-ring"><svg viewBox="0 0 180 180" aria-hidden="true">
      <circle cx="90" cy="90" r="73" fill="none" stroke="#edf3f0" strokeWidth="18"/>
      {parts.map(p=><circle key={p.key} cx="90" cy="90" r="73" fill="none" stroke={p.color} strokeWidth="18" pathLength="100"
        strokeDasharray={Math.max(p.percent*.9,p.percent-.85)+" 100"} strokeDashoffset={-p.offset} transform="rotate(-90 90 90)"/>)}
    </svg><div><Count value={total}/><small>Total projects</small></div></div>
    {parts.map(p=><button key={p.key} className="ov-key" onClick={()=>open(p.key)}><i style={{background:p.color}}/>{p.label}<b>{format(p.value)}</b><small>{p.percent.toFixed(1)}%</small></button>)}
  </section>;
}
