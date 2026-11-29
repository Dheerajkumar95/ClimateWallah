import React, { createContext, useContext, useEffect, useState, useCallback, useRef } from 'react';
import { api, apiError, setCsrfSession } from '@/lib/api';
const AuthContext = createContext(null);
export function AuthProvider({ children }) {
  const [user, updateUser] = useState(null);
  const userRef = useRef(null);
  const revision = useRef(0);
  const applyUser = useCallback(value => {
    const next = typeof value === 'function' ? value(userRef.current) : value;
    userRef.current = next;
    setCsrfSession(next);
    updateUser(next);
  }, []);
  const setUser = useCallback(value => { revision.current += 1; applyUser(value); }, [applyUser]);
  const check = useCallback(async () => {
    const ticket = ++revision.current;
    try {
      const {data} = await api.get('/auth/me');
      if (ticket === revision.current) applyUser(data);
    } catch (e) { if (ticket === revision.current) applyUser(false); }
  }, [applyUser]);
  useEffect(() => { check(); return () => { revision.current += 1; }; }, [check]);
  const login = async (identifier, password, adminOnly = false) => {
    const ticket = ++revision.current;
    try {
      const {data} = await api.post(adminOnly ? '/admin/auth/login' : '/auth/login', {identifier,password});
      const principal = adminOnly ? {...data, role:'admin'} : data;
      if (ticket === revision.current) applyUser(principal);
      return principal;
    } catch (e) { if (ticket === revision.current) await check(); throw e; }
  };
  const verifyOtp = async (email, otp) => {
    const {data} = await api.post('/auth/client/verify-otp', {email,otp});
    setUser(data); return data;
  };
  const logout = async () => {
    await api.post('/auth/logout');
    setUser(false);
  };
  return <AuthContext.Provider value={{user,setUser,login,logout,check,verifyOtp}}>{children}</AuthContext.Provider>;
}
export function useSession() { return useContext(AuthContext); }
export function useAuth() {
  const session = useSession();
  return {...session, login:(identifier,password)=>session.login(identifier,password,true)};
}
export {apiError};
