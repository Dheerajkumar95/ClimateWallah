import type {Answer, Criterion} from "@/types/portal";
import React from "react";
import {ask} from "@/theme/ask";
import {Checkbox} from "@/theme/Controls";
import {method,pathways} from "./calculations";
export default function Worksheet({item,tenant,response,patch,disabled,expanded=false}: {item: Criterion; tenant?: boolean; response: Answer; patch?: (value: Answer) => void; disabled?: boolean; expanded?: boolean}){
  const choices=pathways(item.id,tenant);
  const rule=method(item.id,tenant,response.pathway);
  if(!rule)return null;
  const values=response.inputs||[];
  const result=rule.calculate(values,item.mandatory?1:item.max_points);
  return <details open={expanded} className="cw-evidence mb-4">
    <summary>Compliance worksheet</summary>
    {!!choices.length&&<label className="mt-3 block text-sm">Calculation method
      <select disabled={disabled} className="mt-1 w-full rounded-lg border p-2" value={response.pathway||choices[0][0]}
        onChange={async e=>{const pathway=e.target.value;if((values.length||response.claimed_points)&&!await ask({title:"Switch calculation method?",message:"This clears the worksheet and its claimed points.",action:"Switch and clear",danger:true}))return;
          patch!({pathway,inputs:[],claimed_points:0})!;}}>
        {choices.map(([key,name])=><option key={key} value={key}>{name}</option>)}
      </select>
    </label>}
    {tenant&&item.id==="gnb4-ee-credit-2"&&<p className="mt-2 text-sm">Check signed green lease evidence covering at least half of tenant spaces.</p>}
    <div className="my-3 grid gap-3 text-sm sm:grid-cols-2">{rule.labels.map((label,i)=>{
      const change=(v: string | boolean | null)=>{const copy=rule.labels.map((_,j)=>values[j]??null);copy[i]=v;patch!({inputs:copy})!;};
      return label.startsWith("#")?<label key={label}>{label.slice(1)}
        <input className="mt-1 block w-full rounded-lg border p-2" type="number" step="any" min="0" disabled={disabled} value={(values[i]??"") as string | number} onChange={e=>change(e.target.value)}/></label>:
        <label key={label}><Checkbox disabled={disabled} checked={!!values[i]} onChange={e=>change(e.target.checked)}/> {label}</label>;
    })}</div>
    {item.id==="gnb4-wc-credit-6" && result!==null && <div className="mb-3 rounded-xl bg-emerald-50 p-3 text-sm">
      <p>Alternate water · {values[1] || 0} / {values[0] || 0} L · {Number(values[0])>0?(100*Number(values[1]||0)/Number(values[0])).toFixed(1)+"%":"—"}</p>
      <p>Water use · {result-Number(!!values[2])}/3 pts</p>
      <p>Net zero water roadmap · {Number(!!values[2])}/1 pt</p>
    </div>}
    <p className="text-sm">{result===null?"Check the input values":item.mandatory?(result?"Checks met":"Checks pending"):"Estimate · "+result+" pts"}</p>
    <p className="text-xs">Indicative for this pathway only. Confirm all conditions in the guideline before claiming.</p>
    {!disabled&&!item.mandatory&&result!==null&&<button type="button" className="mt-2 text-sm font-semibold text-[#19523c]" onClick={()=>patch!({claimed_points:result})!}>Use estimate</button>}
  </details>;
}
