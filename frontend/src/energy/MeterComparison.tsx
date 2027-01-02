import type {Bill,Comparison} from "./meter";
import React,{useState,useMemo} from "react";
import {TableScroll} from '@/theme/TableScroll';
import {API} from "@/lib/api";
import {compareMeterCsv} from "./meter";

const fmt=(n:number|null)=>n===null?"—":n.toLocaleString("en-IN",{maximumFractionDigits:3});
export default function MeterComparison({audit}:{audit:{id:string;expected:string[];bills?:Bill[]}}){
  const [text,set]=useState(""),[error,fail]=useState(""),[busy,lock]=useState(false);
  const {rows,issue}=useMemo<{rows?:Comparison[];issue?:string}>(()=>{
    if(!text)return {};
    try{return {rows:compareMeterCsv(text,audit.expected,audit.bills||[])};}
    catch(e){return {issue:e instanceof Error ? e.message : "Invalid CSV"};}
  },[text,audit.expected,audit.bills]);
  if(!audit.expected?.length)return null;
  async function select(e:React.ChangeEvent<HTMLInputElement>){
    const file=e.target.files?.[0];e.target.value="";
    if(!file)return;
    lock(true);fail("");set("");
    try{
      if(!file.size||file.size>65536)throw new Error("Choose a CSV between 1 byte and 64 KB.");
      const value=await file.text();
      if(!value.trim())throw new Error("Choose a CSV with monthly totals.");
      set(value);
    }catch(err){fail(err instanceof Error ? err.message : "Unable to read CSV");}finally{lock(false);}
  }
  const comparable=rows?.filter((r):r is Comparison & {delta:number}=>r.delta!==null)||[];
  return <details className="cw-room">
    <summary>Meter and bill comparison</summary>
    <p className="my-3">Use monthly totals from your BMS or meter for the same connection and billing periods. Your CSV stays on this device. Saved bills are unchanged.</p>
    <div className="cr-line">
      <a download="monthly-meter.csv" href={"data:text/csv;charset=utf-8,"+encodeURIComponent("month,kwh\n"+audit.expected.map(m=>m+",").join("\n"))}>CSV format</a>
      <input aria-label="Meter CSV" disabled={busy} className="max-w-full" type="file" accept=".csv" onChange={select}/>
      <a href={API+"/energy/audits/"+audit.id+"/v1/monthly-consumption"}>Export confirmed usage · JSON</a>
    </div>
    {(error||issue)&&<p role="alert">{error||issue}</p>}
    {rows&&<>
      <p>{comparable.length} matching months · Total difference {comparable.length?fmt(comparable.reduce((sum,r)=>sum+r.delta,0))+" kWh":"unavailable"}</p>
      <TableScroll label="Meter comparison"><table className="w-full text-right text-sm">
        <caption>Meter minus confirmed bill, in kWh. Blank readings are excluded.</caption>
        <thead><tr><th>Month</th><th>Bill</th><th>Meter</th><th>Difference</th><th>Change</th></tr></thead>
        <tbody>{rows.map(r=><tr key={r.month} className="border-t"><th className="py-2">{r.month}</th>
          <td>{fmt(r.bill)}</td><td>{fmt(r.meter)}</td><td>{fmt(r.delta)}</td><td>{r.percent===null?"—":fmt(r.percent)+"%"}</td>
        </tr>)}</tbody></table></TableScroll>
      <button onClick={()=>set("")}>Clear local data</button>
    </>}
  </details>;
}
