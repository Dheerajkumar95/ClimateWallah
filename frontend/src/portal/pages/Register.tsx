import type { ApiFailure } from "@/lib/api";
import React, { useEffect, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { Leaf, Loader2, MailCheck } from "lucide-react";
import { toast } from "sonner";
import { api } from "@/lib/api";
import { usePortalAuth, apiError } from "../PortalAuthContext";

const inpCls = "cw-input";

export default function Register() {
  const { verifyOtp } = usePortalAuth();
  const navigate = useNavigate();
  const [step, setStep] = useState("details"); // details | otp
  const [form, setForm] = useState({ name: "", email: "", organization: "", phone: "", password: "" });
  const [otp, setOtp] = useState("");
  const [loading, setLoading] = useState(false);
  const [resendCooldown, setResendCooldown] = useState(0);

  const set = (k: string) => (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>) => setForm((f) => ({ ...f, [k]: e.target.value }));

  useEffect(() => {
    if (resendCooldown <= 0) return undefined;
    const timer = window.setTimeout(() => setResendCooldown((value) => Math.max(0, value - 1)), 1000);
    return () => window.clearTimeout(timer);
  }, [resendCooldown]);

  const sendOtp = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    try {
      await api.post("/auth/client/register", form);
      toast.success("Verification code sent to your email");
      setStep("otp");
      setResendCooldown(60);
    } catch (err) {
      toast.error(apiError((err as ApiFailure).response?.data?.detail) || "Registration failed");
    } finally {
      setLoading(false);
    }
  };

  const verify = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    try {
      const user = await verifyOtp(form.email, otp);
      toast.success(`Welcome, ${user.name}!`);
      navigate(new URLSearchParams(window.location.search).has("invite") ? "/portal/team" : "/portal/dashboard");
    } catch (err) {
      toast.error(apiError((err as ApiFailure).response?.data?.detail) || "Verification failed");
    } finally {
      setLoading(false);
    }
  };

  const resend = async () => {
    try {
      await api.post("/auth/client/resend-otp", { email: form.email });
      toast.success("A new code has been sent");
      setResendCooldown(60);
    } catch (err) {
      toast.error(apiError((err as ApiFailure).response?.data?.detail) || "Could not resend");
    }
  };

  return (
    <div className="cw-auth-page studio-entry min-h-screen bg-[var(--cw-canvas)] flex items-center justify-center px-4 py-10">
      <section className="studio-intro"><small>CLIMATEWALLAH</small><h2>Create your workspace</h2><p>Set up your account to start a building project.</p></section>
      <div className="w-full max-w-md">
        <Link to="/" className="cw-auth-brand flex items-center justify-center gap-2.5 mb-8">
          <span className="cw-auth-brand-mark h-11 w-11 rounded-xl flex items-center justify-center"><Leaf className="h-6 w-6 text-[var(--cw-primary)]" /></span>
          <span className="font-semibold text-2xl text-[var(--cw-ink)]">ClimateWallah Portal</span>
        </Link>
        <div className="cw-auth-card p-6 sm:p-8">
          {step === "details" ? (
            <>
              <h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Create your account</h1>
              <p className="text-sm text-[var(--cw-muted)] mt-1 mb-6">Register as a client to start a certification project.</p>
              <form onSubmit={sendOtp} className="space-y-4" data-testid="register-form">
                <div>
                  <label htmlFor="register-full-name" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Full name</label>
                  <input id="register-full-name" className={inpCls} value={form.name} onChange={set("name")} required data-testid="reg-name-input" />
                </div>
                <div>
                  <label htmlFor="register-email" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Email</label>
                  <input id="register-email" className={inpCls} type="email" value={form.email} onChange={set("email")} required data-testid="reg-email-input" />
                </div>
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                  <div>
                    <label htmlFor="register-organization" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Organization</label>
                    <input id="register-organization" className={inpCls} value={form.organization} onChange={set("organization")} required data-testid="reg-org-input" />
                  </div>
                  <div>
                    <label htmlFor="register-phone" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Phone</label>
                    <input id="register-phone" className={inpCls} value={form.phone} onChange={set("phone")} required data-testid="reg-phone-input" />
                  </div>
                </div>
                <div>
                  <label htmlFor="register-password" className="block text-sm font-medium text-[var(--cw-copy)] mb-1.5">Password</label>
                  <input id="register-password" className={inpCls} type="password" value={form.password} onChange={set("password")} required data-testid="reg-password-input" />
                  <p className="mt-1 text-xs text-[var(--cw-muted)]">Min 8 chars with upper, lower and a number.</p>
                </div>
                <button type="submit" disabled={loading} data-testid="reg-submit-btn"
                  className="cw-control cw-control-primary w-full">
                  {loading && <Loader2 className="h-4 w-4 animate-spin" />} Send verification code
                </button>
              </form>
              <p className="text-sm text-[var(--cw-muted)] mt-6 text-center">
                Already registered?{" "}
                <Link to="/portal/login" className="text-[var(--cw-ink)] font-medium hover:underline">Sign in</Link>
              </p>
            </>
          ) : (
            <>
              <div className="flex items-center gap-2 text-[var(--cw-primary)] mb-2"><MailCheck className="h-5 w-5" /><span className="text-sm font-medium">Check your inbox</span></div>
              <h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Enter your code</h1>
              <p className="text-sm text-[var(--cw-muted)] mt-1 mb-6">We sent a 6-digit code to <strong>{form.email}</strong>. It expires in 5 minutes.</p>
              <form onSubmit={verify} className="space-y-4" data-testid="otp-form">
                <input aria-label="6-digit code"
                  className={inpCls + " cw-auth-code text-center text-2xl tracking-[0.5em] font-semibold"}
                  value={otp}
                  onChange={(e) => setOtp(e.target.value.replace(/\D/g, "").slice(0, 6))}
                  inputMode="numeric" maxLength={6} placeholder="000000" required data-testid="otp-input" />
                <button type="submit" disabled={loading || otp.length < 6} data-testid="otp-submit-btn"
                  className="cw-control cw-control-primary w-full">
                  {loading && <Loader2 className="h-4 w-4 animate-spin" />} Verify & continue
                </button>
              </form>
              <div className="flex items-center justify-between mt-6 text-sm">
                <button onClick={() => setStep("details")} className="text-[var(--cw-muted)] hover:underline">Edit details</button>
                <button disabled={resendCooldown > 0 || loading} onClick={resend} className="text-[var(--cw-ink)] font-medium hover:underline disabled:text-[var(--cw-faint)] disabled:no-underline" data-testid="resend-otp-btn">{resendCooldown > 0 ? `Resend in ${resendCooldown}s` : "Resend code"}</button>
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}

