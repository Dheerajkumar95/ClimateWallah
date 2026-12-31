import React, {useState} from "react";
import {Link} from "react-router-dom";

const key = "climatewallah.consent.v1";

type Preferences = {analytics: boolean; media: boolean};

export function readPreferences(): Preferences | null {
  try {
    const saved = JSON.parse(localStorage.getItem(key) as string);
    if (typeof saved?.analytics === "boolean" && typeof saved?.media === "boolean") return saved;
  } catch {}
  return null;
}

export function CookiePreferences() {
  const [choice, setChoice] = useState(readPreferences);
  const [open, setOpen] = useState(!choice);
  const [custom, setCustom] = useState(false);
  const [options, setOptions] = useState(choice || {analytics:false, media:false});
  function save(value: Preferences) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch {}
    setChoice(value);
    setOptions(value);
    setOpen(false);
    window.dispatchEvent(new CustomEvent("cw-consent", {detail:value}));
  }
  const btn = "rounded-lg border border-[#bbcec3] px-3 py-2 text-sm font-medium";
  return <>
    <button type="button" onClick={() => {setCustom(true); setOpen(true);}}>Cookie settings</button>
    {open && <aside role="region" aria-label="Cookie preferences" className="fixed bottom-4 left-4 right-4 z-50 max-h-[85vh] overflow-auto rounded-2xl border bg-white p-5 text-left text-sm text-[#173d30] shadow-xl sm:left-auto sm:max-w-lg">
      <h2 className="mb-2 text-lg font-semibold">Your cookie choices</h2>
      <p>Essential cookies keep you signed in and protect your session. Choose whether to allow optional features on this browser. <Link className="underline" to="/legal/privacy-policy" target="_blank" rel="noopener noreferrer">View privacy</Link></p>
      {custom && <div className="my-3 grid gap-3">
        <label><input type="checkbox" checked disabled/> Essential · always active</label>
        {Object.entries({analytics:"Usage analytics",media:"Embedded media"}).map(([id,label]) =>
          <label key={id}><input type="checkbox" checked={options[id as keyof Preferences]} onChange={e => setOptions({...options,[id]:e.target.checked})}/> {label}</label>)}
      </div>}
      <div className="mt-4 flex flex-wrap gap-2">
        <button className={btn} onClick={() => custom ? save(options) : setCustom(true)}>{custom ? "Save choices" : "Customize"}</button>
        <button className={btn} onClick={() => save({analytics:false,media:false})}>Reject all</button>
        <button className={btn+" bg-[#1c503d] text-white"} onClick={() => save({analytics:true,media:true})}>Accept all</button>
      </div>
    </aside>}
  </>;
}
