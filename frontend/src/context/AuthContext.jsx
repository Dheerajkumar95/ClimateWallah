import React, { createContext, useContext, useEffect, useState, useCallback, useRef } from 'react';
import { api, apiError } from '@/lib/api';
const AuthContext = createContext(null);
export function AuthProvider({ children }) {
  const [user, updateUser] = useState(null);
  const revision = useRef(0);
  const setUser = useCallback(value => { revision.current += 1; updateUser(value); }, []);
  const check = useCallback(async () => {
    const ticket = ++revision.current;
    try {
      const {data} = await api.get('/auth/me');
      if (ticket === revision.current) updateUser(data);
    } catch (e) { if (ticket === revision.current) updateUser(false); }
  }, []);
  useEffect(() => { check(); return () => { revision.current += 1; }; }, [check]);
  const login = async (identifier, password, adminOnly = false) => {
    const ticket = ++revision.current;
    try {
      const {data} = await api.post(adminOnly ? '/admin/auth/login' : '/auth/login', {identifier,password});
      const principal = adminOnly ? {...data, role:'admin'} : data;
      if (ticket === revision.current) updateUser(principal);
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
