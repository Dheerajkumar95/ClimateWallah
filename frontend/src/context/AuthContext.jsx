import React, { createContext, useContext, useEffect, useState, useCallback, useRef } from 'react';
import { api, apiError } from '@/lib/api';
import { onSessionEvent, resetSession, lockSession } from '@/lib/session';
import SessionGuard from './SessionGuard';

const AuthContext = createContext(null);
const same = (a,b) => a?.id === b?.id && a?.role === b?.role;

export function AuthProvider({ children }) {
  const [user, updateUser] = useState(null);
  const [expired, lock] = useState(false);
  const [unavailable, setUnavailable] = useState(false);
  const revision = useRef(0);
  const current = useRef(null);
  const invalidate = useCallback(() => { revision.current += 1; },[]);
  const expire = useCallback(()=>{lockSession(); lock(true);},[]);
  const apply = useCallback(value => {
    current.current = value;
    updateUser(value);
    setUnavailable(false);
    lock(false);
  },[]);
  const check = useCallback(async () => {
    const ticket = ++revision.current;
    try {
      const {data} = await api.get('/auth/me',{timeout:12000});
      if (ticket !== revision.current) return;
      if (current.current && !same(current.current,data)) { window.location.reload(); return; }
      apply(data);
    } catch (e) {
      if (ticket !== revision.current) return;
      if (e.response?.status !== 401) { setUnavailable(true); return; }
      if (current.current) expire();
      else apply(false);
    }
  },[apply,expire]);
  const clear = useCallback(type => {
    revision.current++;
    resetSession(type);
    apply(false);
  },[apply]);
  useEffect(() => {
    check();
    const off = onSessionEvent(type => {
      if (type === 'logout') clear();
      else {
        if (current.current) expire();
        check();
      }
    });
    window.addEventListener('cw:expired',expire);
    return () => { invalidate(); off(); window.removeEventListener('cw:expired',expire); };
  }, [check,clear,expire,invalidate]);
  useEffect(() => {
    if (!unavailable) return;
    const timer = setInterval(check,15000);
    window.addEventListener('online',check);
    return () => {clearInterval(timer); window.removeEventListener('online',check);};
  }, [unavailable,check]);
  const setUser = useCallback(value => {
    if (!value) { clear('logout'); return; }
    const signedIn = !same(current.current,value);
    revision.current++;
    apply(value);
    if (signedIn) { resetSession('login'); check(); }
  },[apply,check,clear]);
  const login = async (identifier,password,adminOnly=false) => {
    const ticket = ++revision.current;
    const {data} = await api.post(adminOnly ? '/admin/auth/login' : '/auth/login',{identifier,password});
    const principal = adminOnly ? {...data,role:'admin'} : data;
    if (ticket === revision.current) setUser(principal);
    return principal;
  };
  const verifyOtp = async (email,otp) => {
    const {data} = await api.post('/auth/client/verify-otp',{email,otp});
    setUser(data);
    return data;
  };
  const logout = async () => {
    try { await api.post('/auth/logout'); }
    catch(e) { if (e.response?.status !== 401) throw e; }
    clear('logout');
  };
  const resume = async password => {
    const {data} = await api.post(user.role==='admin'?'/admin/auth/login':'/auth/login',
      {identifier:user.email || user.login_id || user.public_id,password});
    if (!same(user,data)) { await logout(); return; }
    resetSession('login');
    apply(data);
    await check();
  };
  return <AuthContext.Provider value={{user,setUser,login,logout,check,verifyOtp}}>
    {children}
    {unavailable && !expired && <div role="alert" className="fixed left-1/2 top-4 z-[1000] w-[min(94vw,470px)] -translate-x-1/2 rounded-xl bg-white p-4 shadow-xl">
      Connection interrupted. We couldn’t verify your session. <button type="button" className="underline" onClick={check}>Retry</button>
    </div>}
    <SessionGuard {...{user,expired,expire,resume,check}} leave={logout}/>
  </AuthContext.Provider>;
}
export function useSession() { return useContext(AuthContext); }
export function useAuth() {
  const session = useSession();
  return {...session,login:(identifier,password)=>session.login(identifier,password,true)};
}
export {apiError};
