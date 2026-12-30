import axios from "axios";
import React, { useState } from "react";
import { useNavigate, useLocation, Navigate } from "react-router-dom";
import { roleHome, loginDestination } from "@/lib/sessionPolicy.mjs";
import { Eye, EyeOff, Leaf, Loader2 } from "lucide-react";
import { useAuth, apiError } from "@/context/AuthContext";

export default function Login() {
  const { user, login } = useAuth();
  const [identifier, setIdentifier] = useState("");
  const [password, setPassword] = useState("");
  const [show, setShow] = useState(false);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();

  if (user) return <Navigate to={user.role === "admin" ? loginDestination("admin", location.state?.from?.pathname) : roleHome(user.role)} replace />;

  const submit = async (e:React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setError("");
    setLoading(true);
    try {
      await login(identifier, password);
      navigate(loginDestination("admin", location.state?.from?.pathname), { replace: true });
    } catch (err) {
      setError(apiError(axios.isAxiosError(err) ? err.response?.data?.detail : err) || "Invalid credentials");
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="cw-auth-page studio-entry min-h-screen flex items-center justify-center px-6 py-10" data-testid="admin-login-page">
      <section className="studio-intro"><small>CLIMATEWALLAH</small><h2>Administration</h2><p>Manage project assignments, reviews and access.</p></section>
      <div className="w-full max-w-md">
        <div className="cw-auth-brand flex items-center gap-2.5 justify-center mb-8">
          <span className="cw-auth-brand-mark h-11 w-11 rounded-xl flex items-center justify-center"><Leaf className="h-6 w-6" /></span>
          <span className="text-2xl">ClimateWallah</span>
        </div>
        <div className="cw-auth-card p-6 sm:p-8">
          <h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Sign in</h1>
          <p className="text-sm text-[var(--cw-muted)] mt-1">Access your administration workspace.</p>
          <form onSubmit={submit} className="mt-6 space-y-4">
            <div>
              <label htmlFor="admin-identifier" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Admin ID or email</label>
              <input id="admin-identifier" autoComplete="username" data-testid="login-identifier" value={identifier} onChange={(e) => setIdentifier(e.target.value)} required autoFocus
                className="cw-input" />
            </div>
            <div>
              <label htmlFor="admin-password" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Password</label>
              <div className="relative">
                <input id="admin-password" autoComplete="current-password" data-testid="login-password" type={show ? "text" : "password"} value={password} onChange={(e) => setPassword(e.target.value)} required
                  className="cw-input cw-auth-password-input" />
                <button type="button" data-testid="toggle-password" aria-label={show ? 'Hide password' : 'Show password'} onClick={() => setShow((v) => !v)} className="cw-auth-password-toggle absolute right-2 top-1/2 -translate-y-1/2 text-[var(--cw-muted)] hover:text-[var(--cw-ink)]">
                  {show ? <EyeOff className="h-5 w-5" /> : <Eye className="h-5 w-5" />}
                </button>
              </div>
            </div>
            {error && <div data-testid="login-error" className="text-sm text-destructive bg-destructive/10 rounded-lg px-3 py-2">{error}</div>}
            <button type="submit" data-testid="login-submit" disabled={loading}
              className="cw-control cw-control-primary w-full">
              {loading ? <><Loader2 className="h-4 w-4 animate-spin" /> Signing in...</> : "Sign in"}
            </button>
          </form>
        </div>
      </div>
    </div>
  );
}

