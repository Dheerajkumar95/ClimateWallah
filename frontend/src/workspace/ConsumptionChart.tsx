import React, {useId, useState} from "react";
import {ChartNoAxesColumn, ChartSpline} from "lucide-react";
import "./consumption.css";

const measures = [
  {id:"kwh", label:"kWh", title:"Electricity consumption"},
  {id:"payable", label:"₹ INR", title:"Electricity bill value"},
  {id:"voltage", label:"V", title:"Supply voltage"},
 ] as const;
type Measure = typeof measures[number]["id"];
export type Month = {
  month:string; label?:string; expected:number; confirmed:number;
  kwh?:number|null; payable?:number|null; voltage_min?:number|null; voltage_max?:number|null;
} & Partial<Record<`${Measure}_records`,number>>;
type Reading = {low:number;high:number};
type Point = Reading & {x:number;y:number;top:number};
const format = new Intl.NumberFormat("en-IN", {maximumFractionDigits:2});
const axis = new Intl.NumberFormat("en-IN", {notation:"compact", maximumSignificantDigits:3});
const pct = (n:number) => n + "%";
const monthFormat = new Intl.DateTimeFormat("en-IN", {month:"short", year:"numeric", timeZone:"UTC"});
const monthName = (m:Month) => monthFormat.format(new Date(m.month + "-01T00:00:00Z"));

function reading(row:Month, id:Measure) {
  const low = id === "voltage" ? row.voltage_min : row[id];
  const high = id === "voltage" ? row.voltage_max : low;
  return typeof low==="number" && typeof high==="number" && Number.isFinite(low) && Number.isFinite(high) ? {low, high} : null;
}

function display(point:Reading|null, id:Measure) {
  if (!point) return "No verified value";
  const value = format.format(point.low);
  if (id === "payable") return "₹" + value;
  if (id === "kwh") return value + " kWh";
  return (point.high === point.low ? value : value + "–" + format.format(point.high)) + " V";
}

// Horizontal tangents keep each segment inside the two readings. A missing
// month or a range breaks the curve instead of inventing a single reading.
function wave(points:(Point|null)[]) {
  const paths:{start:number;end?:number;d:string}[] = [];
  let prev:Point|null = null;
  for (const p of points) {
    if (!p || p.high !== p.low) {prev = null; continue;}
    if (!prev) paths.push({start:p.x, d:"M" + p.x + " " + p.y});
    else {
      const mid = (p.x + prev.x) / 2;
      paths[paths.length-1].d += " C" + [mid,prev.y,mid,p.y,p.x,p.y].join(" ");
    }
    paths[paths.length-1].end = p.x;
    prev = p;
  }
  return paths.filter(path => path.start !== path.end);
}

export default function ConsumptionChart({monthly = [], periodLabel}:{monthly?:Month[];periodLabel:string}) {
  const gradient = "energy" + useId().replace(/:/g,"");
  const [selected, select] = useState<Measure>("kwh");
  const [bars, setBars] = useState(false);
  const [index, inspect] = useState<number|null>(null);
  const options = measures.filter(m => monthly.some(row => reading(row,m.id)));
  const metric = options.find(m => m.id === selected) || options[0];
  if (!metric) return <section className="cw-surface cw-energy-empty">
    <h2>Energy analytics</h2><p>No verified readings for {periodLabel}.</p>
  </section>;
  const {id} = metric;
  const raw = monthly.map(row => reading(row,id));
  const valid = raw.filter(p=>p!==null);
  const max = Math.max(...valid.map(p => p.high));
  const magnitude = 10 ** Math.floor(Math.log10(max || 1));
  const ceiling = Math.ceil((max || 1) / magnitude * 2) * magnitude / 2;
  const total = valid.reduce((sum,p) => sum + p.low,0);
  const summary = id === "voltage" ? {low:Math.min(...valid.map(p => p.low)),high:max} : {low:total,high:total};
  const x = (i:number) => (i + .5) * 100 / monthly.length;
  const points = raw.map((p,i) => p && ({...p,x:x(i),y:100 - 100*p.low/ceiling,top:100 - 100*p.high/ceiling}));
  const active = index===null ? undefined : monthly[index];
  const measureCount = (row:Month) => row[`${id}_records`] ?? (reading(row,id) ? row.confirmed : 0);
  const caption = (row:Month,i:number) => monthName(row) + " · " + display(points[i],id);
  const coverage = (row:Month) => measureCount(row) + " readings · " + row.confirmed + "/" + row.expected + " bills confirmed";
  return <section className="cw-surface cw-energy-chart" aria-label="Energy analytics">
    <div className="cw-surface-head">
      <div><h2>{metric.title}</h2><p className="cw-surface-subtitle">{periodLabel} · {valid.length} of {monthly.length} months with readings</p></div>
      <div className="cw-chart-tabs" role="group" aria-label="Chart measure">
        {options.map(m => <button type="button" key={m.id} aria-pressed={id===m.id}
          onClick={() => {select(m.id); inspect(null);}}>{m.label}</button>)}
      </div>
    </div>
    <div className="cw-energy-total">
      <strong>{display(summary,id)}</strong>
      <div className="cw-chart-tabs" role="group" aria-label="Chart style">
        {([[false,"Wave",ChartSpline],[true,"Bars",ChartNoAxesColumn]] as const).map(([value,name,Icon]) =>
          <button type="button" key={name} title={name} aria-label={name} aria-pressed={bars===value}
            onClick={() => {setBars(value); inspect(null);}}><Icon size={17}/></button>)}
      </div>
    </div>
    <div className="cw-energy-plot" onPointerLeave={e => {if(e.pointerType==="mouse") inspect(null);}}>
      {[0,25,50,75,100].map(tick => <div key={tick} className="cw-energy-grid" style={{bottom:pct(tick)}} aria-hidden="true">
        <span>{axis.format(ceiling*tick/100)}</span>
      </div>)}
      <div key={id+bars} className="cw-energy-series" aria-hidden="true">
        {!bars && <svg viewBox="0 0 100 100" preserveAspectRatio="none">
          <defs><linearGradient id={gradient} x2="0%" y2="100%" gradientUnits="userSpaceOnUse">
            <stop stopColor="currentColor" stopOpacity=".26"/><stop offset="1" stopColor="currentColor" stopOpacity=".02"/>
          </linearGradient></defs>
          {wave(points).map(({start,d,end}) => <g key={start}>
            <path d={d+" L"+end+" 100 H"+start+" Z"} fill={"url(#"+gradient+")"}/>
            <path d={d} fill="none" vectorEffect="non-scaling-stroke" stroke="currentColor" strokeWidth="2.5"/>
          </g>)}
        </svg>}
        {points.map((p,i) => p ? <React.Fragment key={i}>
          {(bars || p.low!==p.high) && <i className="cw-energy-bar" style={{left:pct(p.x),top:pct(p.top),
            height:pct((p.low===p.high ? 100 : p.y)-p.top),width:"min(18px,"+pct(55/monthly.length)+")"}}/>}
          <i className="cw-energy-dot" style={{left:pct(p.x),top:pct(p.y)}}/>
          {p.low!==p.high && <i className="cw-energy-dot" style={{left:pct(p.x),top:pct(p.top)}}/>}
        </React.Fragment> : <i key={i} className="cw-energy-gap" style={{left:pct(x(i))}}>–</i>)}
      </div>
      {monthly.map((row,i) => <button type="button" key={row.month} className="cw-month-target"
        aria-label={caption(row,i)+" · "+coverage(row)} aria-pressed={i===index}
        onPointerEnter={e => {if(e.pointerType==="mouse") inspect(i);}}
        onFocus={() => inspect(i)} onBlur={() => inspect(null)} onClick={() => inspect(i)}
        onKeyDown={e => {
          if(e.key==="Escape") inspect(null);
          if(e.key==="ArrowLeft" || e.key==="ArrowRight") {
            e.preventDefault();
            const other = e.key==="ArrowLeft" ? e.currentTarget.previousElementSibling : e.currentTarget.nextElementSibling;
            if(other instanceof HTMLElement && other.matches(".cw-month-target")) other.focus();
          }
        }}>
        <span>{(row.label || monthName(row)).slice(0,3)}</span>
      </button>)}
      {active && index!==null && <div role="status" className="cw-energy-pop" style={{"--position":pct(x(index)),top:(points[index]?.top ?? 100)<48?"62%":"5%"} as React.CSSProperties}>
        <strong>{caption(active,index)}</strong><span>{coverage(active)}</span>
      </div>}
    </div>
    <p className="cw-energy-note">{id==="voltage" ? "Supply voltage on confirmed bills. Vertical ranges show distinct minimum and maximum values." :
      "Confirmed bills only. Gaps mark months with no verified reading. Partial months may be incomplete."}</p>
  </section>;
}
