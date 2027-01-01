import type {Principal,SessionUser} from "@/lib/principal";
type ResumeProps = {user:Principal; resume(password:string):Promise<void>; leave():Promise<void>};
type GuardProps = Omit<ResumeProps,"user"> & {user:SessionUser; expired:boolean; expire():void; check():Promise<void>};
import React, {useEffect, useRef, useState} from 'react';
import {refreshSession, sessionDeadline} from '@/lib/session';
import {apiError} from '@/lib/api';

function Resume({user, resume, leave}:ResumeProps) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [leaving, setLeaving] = useState(false);
  useEffect(() => {
    const el = dialog.current;
    if (!el) return;
    el.showModal();
    const warn = (event:BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ''; };
    window.addEventListener('beforeunload',warn);
    return () => { window.removeEventListener('beforeunload',warn); el.close(); };
  }, []);
  async function submit(event:React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    const field = event.currentTarget.elements.namedItem("password");
    if (!(field instanceof HTMLInputElement)) return;
    const password = field.value;
    field.value = '';
    setBusy(true);
    try { await resume(password); }
    catch (e) { setError(apiError(e)); setBusy(false); }
  }
  return <dialog ref={dialog} aria-labelledby="resume-title" onCancel={event=>event.preventDefault()}
    className="m-auto w-[min(420px,94vw)] rounded-3xl bg-white p-6 shadow-xl backdrop:bg-slate-950/80 backdrop:backdrop-blur-lg">
    <form onSubmit={submit} className="grid gap-4 text-sm text-slate-700">
      <h2 id="resume-title" className="text-xl font-semibold">Session expired</h2>
      <p>Sign in again to continue in this tab. Keep it open to preserve unsaved edits.</p>
      <label>Account<input readOnly autoComplete="username" className="cw-input" value={user.email || user.login_id || user.public_id || ''}/></label>
      <label>Password<input className="cw-input" type="password" name="password" autoComplete="current-password" required/></label>
      {error && <p role="alert" className="text-red-800">{error}</p>}
      <button className="cw-primary" disabled={busy}>Sign in and continue</button>
      {leaving ? <div role="group" aria-label="Discard edits" className="grid gap-3 rounded-xl border border-red-200 bg-red-50 p-4">
        <p>Leave this page and discard unsaved edits?</p>
        <div className="flex flex-wrap gap-2">
          <button type="button" autoFocus className="cw-control cw-control-secondary" disabled={busy} onClick={()=>setLeaving(false)}>Stay here</button>
          <button type="button" className="cw-control cw-control-danger" disabled={busy} onClick={()=>leave().catch(e=>setError(apiError(e)))}>Discard and leave</button>
        </div>
      </div> : <button type="button" disabled={busy} onClick={()=>setLeaving(true)}>Discard edits and leave</button>}
    </form>
  </dialog>;
}

export default function SessionGuard({user, expired, expire, resume, leave, check}:GuardProps) {
  const [warning, warn] = useState(false);
  const [offline, setOffline] = useState(false);
  useEffect(() => {
    if (!user || expired) return;
    let timer:ReturnType<typeof setTimeout>, trailing:ReturnType<typeof setTimeout>, next = 0;
    function schedule() {
      clearTimeout(timer);
      const remaining = sessionDeadline()-Date.now();
      if (!sessionDeadline()) return;
      if (remaining <= 0) { expire(); return; }
      const soon = remaining <= 300000;
      warn(soon);
      timer = setTimeout(schedule,soon ? remaining : remaining-300000);
    }
    function touch() {
      if (document.hidden || !sessionDeadline()) return;
      if (sessionDeadline() <= Date.now()) { expire(); return; }
      clearTimeout(trailing);
      if (Date.now() < next) {
        trailing = setTimeout(touch,next-Date.now());
        return;
      }
      next = Date.now()+60000;
      refreshSession(true).then(()=>setOffline(false)).catch(e=>{
        if (e.response?.status !== 401) { next=Date.now()+10000; setOffline(true); }
      });
    }
    function visible() {
      if (!document.hidden) schedule();
    }
    function online() { check(); }
    schedule();
    if (!document.hidden && sessionDeadline() && sessionDeadline()-Date.now()<6*86400000) touch();
    const events=['pointerdown','keydown','wheel','touchstart'];
    for (const name of events) window.addEventListener(name,touch,{passive:true});
    window.addEventListener('cw:deadline',schedule);
    window.addEventListener('online',online);
    document.addEventListener('visibilitychange',visible);
    return () => {
      clearTimeout(timer);
      clearTimeout(trailing);
      for (const name of events) window.removeEventListener(name,touch);
      window.removeEventListener('cw:deadline',schedule);
      window.removeEventListener('online',online);
      document.removeEventListener('visibilitychange',visible);
    };
  },[user,expired,expire,check]);
  if (!user) return null;
  if (expired) return <Resume {...{user,resume,leave}}/>;
  if (!warning && !offline) return null;
  return <div role="status" className="fixed left-1/2 top-4 z-[999] w-[min(94vw,470px)] -translate-x-1/2 rounded-xl bg-white p-4 text-sm shadow-xl">
    {offline ? 'Unable to renew your session. Keep this tab open and check your connection.' : 'Your session expires in under five minutes. Save your work.'}
    <button type="button" className="ml-2 font-semibold underline" onClick={()=>refreshSession(true).then(()=>setOffline(false)).catch(()=>setOffline(true))}>Stay signed in</button>
  </div>;
}
