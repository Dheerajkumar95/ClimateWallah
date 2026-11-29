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

  if (user && user !== false) return <Navigate to={user.role === "admin" ? loginDestination("admin", location.state?.from?.pathname) : roleHome(user.role)} replace />;

  const submit = async (e) => {
    e.preventDefault();
    setError("");
    setLoading(true);
    try {
      await login(identifier, password);
      navigate(loginDestination("admin", location.state?.from?.pathname), { replace: true });
    } catch (err) {
      setError(apiError(err.response?.data?.detail) || "Invalid credentials");
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="cw-auth-page min-h-screen flex items-center justify-center px-6 py-10" data-testid="admin-login-page">
      <div className="w-full max-w-md">
        <div className="cw-auth-brand flex items-center gap-2.5 justify-center mb-8">
          <span className="cw-auth-brand-mark h-11 w-11 rounded-xl flex items-center justify-center"><Leaf className="h-6 w-6" /></span>
          <span className="text-2xl">ClimateWallah</span>
        </div>
        <div className="cw-auth-card rounded-2xl p-8">
          <h1 className="text-2xl font-serif text-deep-forest-green">Sign in</h1>
          <p className="text-sm text-charcoal/60 mt-1">Access your administration workspace.</p>
          <form onSubmit={submit} className="mt-6 space-y-4">
            <div>
              <label htmlFor="admin-identifier" className="block text-sm font-medium text-charcoal/80 mb-1.5">Admin ID or email</label>
              <input id="admin-identifier" autoComplete="username" data-testid="login-identifier" value={identifier} onChange={(e) => setIdentifier(e.target.value)} required autoFocus
                className="w-full bg-white border border-border rounded-lg px-3.5 py-2.5 text-sm outline-none focus:ring-2 focus:ring-natural-green" />
            </div>
            <div>
              <label htmlFor="admin-password" className="block text-sm font-medium text-charcoal/80 mb-1.5">Password</label>
              <div className="relative">
                <input id="admin-password" autoComplete="current-password" data-testid="login-password" type={show ? "text" : "password"} value={password} onChange={(e) => setPassword(e.target.value)} required
                  className="w-full bg-white border border-border rounded-lg px-3.5 py-2.5 pr-11 text-sm outline-none focus:ring-2 focus:ring-natural-green" />
                <button type="button" data-testid="toggle-password" aria-label={show ? 'Hide password' : 'Show password'} onClick={() => setShow((v) => !v)} className="cw-auth-password-toggle absolute right-2 top-1/2 -translate-y-1/2 text-charcoal/50 hover:text-charcoal">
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
