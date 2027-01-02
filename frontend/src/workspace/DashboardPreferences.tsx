import React, {useState} from "react";
import {ArrowDown, ArrowUp, Check, RotateCcw, SlidersHorizontal} from "lucide-react";
import {toast} from "sonner";
import {Panel} from "@/theme/Controls";
import {api} from "@/lib/api";
import "./preferences.css";

type Card = {id:string;label:string;available?:boolean};
export type Preferences = {order:string[];hidden:string[];density:"comfortable"|"compact"};
const defaults:Preferences = {order:[], hidden:[], density:"comfortable"};

function ordered<T extends Card>(cards:T[], prefs?:Preferences|null) {
  const rank = new Map((prefs?.order || []).map((id,i)=>[id,i]));
  return [...cards].sort((a,b)=>(rank.get(a.id) ?? Infinity) - (rank.get(b.id) ?? Infinity));
}

export function visibleCards<T extends Card>(cards:T[], prefs?:Preferences|null) {
  return ordered(cards,prefs).filter(c=>c.available !== false && !prefs?.hidden?.includes(c.id));
}

export default function DashboardPreferences({cards, value, onSave}:{cards:Card[];value?:Preferences|null;onSave(value:Preferences):void}) {
  const [draft, setDraft] = useState<Preferences|null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const all = ordered(cards,draft);
  const choices = all.filter(c=>c.available !== false);
  const visible = visibleCards(choices,draft);
  function move(index:number, step:number) {
    if (!draft) return;
    const ids = all.map(c=>c.id);
    const first = ids.indexOf(choices[index].id);
    const second = ids.indexOf(choices[index+step].id);
    [ids[first],ids[second]] = [ids[second],ids[first]];
    setDraft({...draft,order:ids});
  }
  function toggle(id:string) {
    if (!draft) return;
    const hidden = draft.hidden.includes(id) ? draft.hidden.filter(key=>key!==id) : [...draft.hidden,id];
    setDraft({...draft,hidden});
  }
  async function save() {
    setBusy(true);
    setError("");
    try {
      const result = await api.put<Preferences>("/workspace/dashboard/preferences",draft);
      onSave(result.data);
      setDraft(null);
      toast.success("Dashboard preferences saved");
    } catch {
      setError("Could not save your dashboard. Your changes are still here. Please retry.");
    } finally {setBusy(false);}
  }
  return <>
    <button type="button" className="cw-btn pref-open" aria-haspopup="dialog"
      onClick={()=>{setError("");setDraft(value || defaults);}}>
      <SlidersHorizontal size={15}/> Customize
    </button>
    {draft && <Panel title="Customize dashboard" close={()=>{if(!busy) setDraft(null);}}>
      <div className="cw-pref">
        <p>Choose your summary cards and move the most important ones to the top. Only your account changes.</p>
        <fieldset disabled={busy}>
          <legend>Card size</legend>
          <div className="pref-density">{(["comfortable","compact"] as const).map(mode=>
            <button type="button" key={mode} aria-pressed={draft.density===mode} onClick={()=>setDraft({...draft,density:mode})}>
              {mode==="compact"?"Compact":"Comfortable"}
            </button>)}</div>
          <h3>Summary cards · {visible.length} of {choices.length} shown</h3>
          {choices.map(({id,label},index)=><div className="pref-card" key={id}>
            <label><input type="checkbox" checked={!draft.hidden.includes(id)} onChange={()=>toggle(id)}/>
              <span aria-hidden="true"><Check size={14} strokeWidth={3}/></span>{label}</label>
            <button type="button" disabled={!index} aria-label={"Move "+label+" up"} onClick={()=>move(index,-1)}><ArrowUp size={16}/></button>
            <button type="button" disabled={index===choices.length-1} aria-label={"Move "+label+" down"} onClick={()=>move(index,1)}><ArrowDown size={16}/></button>
          </div>)}
          <p role="status">{visible.length ? "First card · "+visible[0].label : "Summary cards are hidden. Your work remains accessible."}</p>
          {error && <p role="alert">{error}</p>}
          <div className="pref-footer">
            <button type="button" onClick={()=>{setDraft(defaults);setError("");}}><RotateCcw size={14}/> Reset all</button>
            <button type="button" onClick={()=>setDraft(null)}>Cancel</button>
            <button type="button" className="pref-save" onClick={save}>{busy?"Saving…":"Save changes"}</button>
          </div>
        </fieldset>
      </div>
    </Panel>}
  </>;
}
