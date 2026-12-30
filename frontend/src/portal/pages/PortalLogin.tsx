import axios from "axios";
import React, { useState } from "react";
import { Link, useNavigate, useLocation, Navigate } from "react-router-dom";
import { Leaf, Loader2 } from "lucide-react";
import { toast } from "sonner";
import { usePortalAuth, apiError } from "../PortalAuthContext";
import { loginDestination } from "@/lib/sessionPolicy.mjs";

const inpCls = "cw-input";

export default function PortalLogin() {
  const { login, user } = usePortalAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [identifier, setIdentifier] = useState("");
  const [password, setPassword] = useState("");
  const [loading, setLoading] = useState(false);

  if (user) return <Navigate to={loginDestination(user.role, location.state?.from?.pathname)} replace />;

  const submit = async (e:React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setLoading(true);
    try {
      const user = await login(identifier, password);
      toast.success(`Welcome back, ${user.name || "there"}`);
      navigate(loginDestination(user.role, location.state?.from?.pathname), {replace:true});
    } catch (err) {
      toast.error(apiError(axios.isAxiosError(err) ? err.response?.data?.detail : err) || "Login failed");
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="cw-auth-page studio-entry min-h-screen flex items-center justify-center px-4 py-10">
      <section className="studio-intro"><small>CLIMATEWALLAH</small><h2>Sustainability workspace</h2><p>Manage building assessments, energy audits and project reviews.</p></section>
      <div className="w-full max-w-md">
        <Link to="/" className="cw-auth-brand flex items-center justify-center gap-2.5 mb-8">
          <span className="cw-auth-brand-mark h-11 w-11 rounded-xl flex items-center justify-center"><Leaf className="h-6 w-6" /></span>
          <span className="text-2xl">ClimateWallah</span>
        </Link>
        <div className="cw-auth-card p-6 sm:p-8">
          <h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Sign in</h1>
          <p className="text-sm text-[var(--cw-muted)] mt-1 mb-6">Access your sustainability workspace.</p>
          <form onSubmit={submit} className="space-y-4" data-testid="portal-login-form">
            <div>
              <label htmlFor="portal-identifier" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Email or account ID</label>
              <input id="portal-identifier" autoComplete="username" className={inpCls} type="text" value={identifier} onChange={(e) => setIdentifier(e.target.value)}
                placeholder="you@company.com, CLI-000001 or REV-000001" required data-testid="login-email-input" />
            </div>
            <div>
              <label htmlFor="portal-password" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Password</label>
              <input id="portal-password" autoComplete="current-password" className={inpCls} type="password" value={password} onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••" required data-testid="login-password-input" />
            </div>
            <button type="submit" disabled={loading} data-testid="login-submit-btn"
              className="cw-control cw-control-primary w-full">
              {loading && <Loader2 className="h-4 w-4 animate-spin" />} Sign in
            </button>
            <div className="text-right"><Link to="/portal/forgot-password" className="text-sm font-semibold text-[var(--cw-ink)] hover:underline">Forgot password?</Link></div>
          </form>
          <p className="text-sm text-[var(--cw-muted)] mt-6 text-center">
            New client?{" "}
            <Link to="/portal/register" className="text-[var(--cw-ink)] font-semibold hover:underline" data-testid="go-register-link">Create an account</Link>
          </p>
          <div className="my-5 flex items-center gap-3 text-xs text-[var(--cw-muted)]"><span className="h-px flex-1 bg-[var(--cw-line)]" />OR<span className="h-px flex-1 bg-[var(--cw-line)]" /></div>
          <Link to="/portal/reviewer-register" className="cw-control cw-control-secondary w-full">Become a Reviewer</Link>
          <Link to="/portal/auditor-register" className="cw-control cw-control-secondary mt-3 w-full">Become an Energy Auditor</Link>
        </div>
        <p className="text-xs text-[var(--cw-muted)] text-center mt-6">Admin access is invitation-only. Reviewer profiles require verification.</p>
      </div>
    </div>
  );
}

