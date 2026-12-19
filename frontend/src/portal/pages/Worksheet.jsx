import React from "react";
import {method} from "./calculations.mjs";
export default function Worksheet({item,tenant,response,patch,disabled}){
  const rule=method(item.id,tenant);
  if(!rule)return null;
  const values=response.inputs||[];
  const result=rule.calculate(values,item.mandatory?1:item.max_points);
  return <details className="cw-evidence mb-4">
    <summary>Compliance worksheet</summary>
    <div className="my-3 grid gap-3 text-sm sm:grid-cols-2">{rule.labels.map((label,i)=>{
      const change=v=>{const copy=rule.labels.map((_,j)=>values[j]??null);copy[i]=v;patch({inputs:copy});};
      return label.startsWith("#")?<label key={label}>{label.slice(1)}
        <input className="mt-1 block w-full rounded-lg border p-2" type="number" min="0" disabled={disabled} value={values[i]??""} onChange={e=>change(e.target.value)}/></label>:
        <label key={label}><input type="checkbox" disabled={disabled} checked={!!values[i]} onChange={e=>change(e.target.checked)}/> {label}</label>;
    })}</div>
    <p className="text-sm">{result===null?"Check the input values":item.mandatory?(result?"Checks met":"Checks pending"):"Estimate · "+result+" pts"}</p>
    <p className="text-xs">Indicative for this pathway only. Confirm all conditions in the guideline before claiming.</p>
    {!disabled&&!item.mandatory&&result!==null&&<button className="mt-2 text-sm font-semibold text-[#19523c]" onClick={()=>patch({claimed_points:result})}>Use estimate</button>}
  </details>;
}
