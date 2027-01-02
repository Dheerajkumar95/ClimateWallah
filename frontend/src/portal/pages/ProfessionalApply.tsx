import type {VerificationDocument} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import EarningTerms from "@/workspace/EarningTerms";
import React, { useEffect, useRef, useState } from "react";
import { FileCheck2, Loader2, ShieldCheck, UploadCloud } from "lucide-react";
import ProfessionalHeader from "../components/ProfessionalHeader";
import { useNavigate } from "react-router-dom";
import { toast } from "sonner";
import { api } from "@/lib/api";
import { kycOn } from "@/kyc/kyc";
import PersonalFields, { NO_ANSWERS } from "@/kyc/PersonalFields";
import { apiError, usePortalAuth } from "../PortalAuthContext";

const inputClass = "cw-input";
const PROJECT_TYPES = ["Commercial", "Residential", "Hotel", "Hospital"];
const FALLBACK_RATING_SYSTEMS = ["IGBC", "WELL", "LEED"];

// Both roles apply on the same page. Only the addresses, the professional questions and the shortest password differ.
const ROLES = {
  reviewer: { register: "/auth/reviewer/register", verify: "/auth/reviewer/verify-otp", password: 8 },
  auditor: { register: "/energy/auditor/apply", verify: "/energy/auditor/verify", password: 12 },
};

export default function ProfessionalApply({ role }: {role: keyof typeof ROLES}) {
  const auditor = role === "auditor";
  const rules = ROLES[role];
  const navigate = useNavigate();
  const { setUser } = usePortalAuth();
  const [step, setStep] = useState(0);
  const [busy, setBusy] = useState(false);
  const [otp, setOtp] = useState("");
  const [resendCooldown, setResendCooldown] = useState(0);
  const [documents, setDocuments] = useState<VerificationDocument[]>([]);
  const [ratingSystems, setRatingSystems] = useState(FALLBACK_RATING_SYSTEMS);
  const [accepted, setAccepted] = useState({ guidelines: false, declaration: false });
  const [form, setForm] = useState({
    name: "", email: "", phone: "", city: "", organization: "", specialisation: "",
    experience_years: "", qualification: "", credential: "", password: "", confirm_password: "", project_types: [] as string[], rating_systems: [] as string[],
  });

  const [personal, setPersonal] = useState(NO_ANSWERS);

  const update = (key: string, value: unknown) => setForm((current) => ({ ...current, [key]: value }));
  const toggle = (key: "project_types" | "rating_systems", value: string) => update(key, form[key].includes(value) ? form[key].filter((item) => item !== value) : [...form[key], value]);

  useEffect(() => {
    if (auditor) return;
    api.get("/public/certification-types")
      .then(({ data }) => {
        const codes = (data || []).map((item: {code: string}) => item.code).filter(Boolean);
        if (codes.length) setRatingSystems(codes);
      })
      .catch(() => {});
  }, [auditor]);

  useEffect(() => {
    if (resendCooldown <= 0) return undefined;
    const timer = window.setTimeout(() => setResendCooldown((value) => Math.max(0, value - 1)), 1000);
    return () => window.clearTimeout(timer);
  }, [resendCooldown]);

  const sendCode = async () => {
    const { name, email, phone, city, qualification, credential, specialisation } = form;
    // The password of an auditor is sent together with the code.
    await api.post(rules.register, auditor
      ? { name, email, city, qualification, credential, specialization: specialisation, ...(kycOn && { ...personal, phone }) }
      : { name, email, phone, city, organization: form.organization, specialisation, experience_years: Number(form.experience_years || 0), password: form.password,
          project_types: form.project_types, rating_systems: form.rating_systems, ...(kycOn && personal) });
    setResendCooldown(60);
  };

  const register = async (event: React.FormEvent) => {
    event.preventDefault();
    if (form.password !== form.confirm_password) return toast.error("Passwords do not match");
    if (form.password.length < rules.password || !/[a-z]/.test(form.password) || !/[A-Z]/.test(form.password) || !/[0-9]/.test(form.password)) {
      return toast.error(`Use at least ${rules.password} characters with uppercase, lowercase and a number for the password`);
    }
    if (!auditor && (!form.project_types.length || !form.rating_systems.length)) return toast.error("Select at least one project type and certification system");
    setBusy(true);
    try {
      await sendCode();
      toast.success("Verification code sent to your email");
      setOtp("");
      setStep(1);
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setBusy(false); }
  };

  const resend = async () => {
    setBusy(true);
    try {
      if (auditor) await sendCode();
      else { await api.post("/auth/reviewer/resend-otp", { email: form.email }); setResendCooldown(60); }
      toast.success("New code sent");
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setBusy(false); }
  };

  const verify = async (event: React.FormEvent) => {
    event.preventDefault();
    setBusy(true);
    try {
      const { data } = await api.post(rules.verify, { email: form.email, otp, ...(auditor && { password: form.password }) });
      setUser(data);
      toast.success("Email verified");
      if (kycOn || auditor) return navigate(`/${role}/account`, { replace: true });
      setStep(2);
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setBusy(false); }
  };

  const upload = async (documentType: string, file?: File) => {
    if (!file) return;
    setBusy(true);
    try {
      const body = new FormData();
      body.append("document_type", documentType);
      body.append("file", file);
      const { data } = await api.post("/reviewer/onboarding/documents", body);
      setDocuments((current) => [...current.filter((item) => item.document_type !== documentType), data]);
      toast.success(`${documentType} uploaded`);
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setBusy(false); }
  };

  const submitApplication = async () => {
    if (!documents.some((item) => item.document_type === "identity") || !documents.some((item) => item.document_type === "qualification")) {
      return toast.error("Upload both identity and professional qualification documents");
    }
    if (!accepted.guidelines || !accepted.declaration) return toast.error("Accept both declarations to continue");
    setBusy(true);
    try {
      await api.post("/reviewer/onboarding/submit", { guidelines_accepted: accepted.guidelines, declaration_accepted: accepted.declaration });
      toast.success("Application submitted for admin verification");
      navigate("/reviewer/account", { replace: true });
    } catch (error) {
      toast.error(apiError((error as ApiFailure).response?.data?.detail));
    } finally { setBusy(false); }
  };

  return (
    <div className="cw-auth-page min-h-screen bg-[var(--cw-canvas)] px-4 py-10">
      <div className="mx-auto w-full max-w-3xl">
        <ProfessionalHeader role={role} step={step}/>
        <div className="cw-auth-card p-6 md:p-8">
          {step === 0 && (
            <form onSubmit={register} className="space-y-7">
              <div><h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Professional profile</h1><p className="mt-1 text-sm text-[var(--cw-muted)]">Your account will become active after document verification and a monthly plan purchase.</p></div>
              <EarningTerms/>
              <Section title="Your details">
                <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
                  <Field label="Full name"><input required autoComplete="name" className={inputClass} value={form.name} onChange={(e) => update("name", e.target.value)} /></Field>
                  <Field label="Email"><input required type="email" autoComplete="email" className={inputClass} value={form.email} onChange={(e) => update("email", e.target.value)} /></Field>
                  {(!auditor || kycOn) && <Field label="Phone"><input required type="tel" autoComplete="tel" className={inputClass} value={form.phone} onChange={(e) => update("phone", e.target.value)} /></Field>}
                  <Field label="City"><input required className={inputClass} value={form.city} onChange={(e) => update("city", e.target.value)} /></Field>
                </div>
                {kycOn && <PersonalFields value={personal} change={setPersonal} />}
              </Section>
              <Section title="Professional details">
                <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
                  {auditor ? <>
                    <Field label="Qualification"><input required minLength={2} maxLength={500} className={inputClass} value={form.qualification} onChange={(e) => update("qualification", e.target.value)} placeholder="BE Electrical, energy management…" /></Field>
                    <Field label="Auditor credential or registration number"><input required minLength={2} maxLength={150} className={inputClass} value={form.credential} onChange={(e) => update("credential", e.target.value)} /></Field>
                    <Field label="Specialisation"><input required minLength={2} maxLength={150} className={inputClass} value={form.specialisation} onChange={(e) => update("specialisation", e.target.value)} placeholder="HVAC, electrical, lighting…" /></Field>
                  </> : <>
                    <Field label="Organisation"><input className={inputClass} value={form.organization} onChange={(e) => update("organization", e.target.value)} /></Field>
                    <Field label="Specialisation"><input className={inputClass} value={form.specialisation} onChange={(e) => update("specialisation", e.target.value)} placeholder="Green buildings, energy, water…" /></Field>
                    <Field label="Experience (years)"><input min="0" type="number" className={inputClass} value={form.experience_years} onChange={(e) => update("experience_years", e.target.value)} /></Field>
                  </>}
                </div>
                {!auditor && <>
                  <ChoiceField title="Project types" items={PROJECT_TYPES} selected={form.project_types} onToggle={(value) => toggle("project_types", value)} />
                  <ChoiceField title="Certification experience" items={ratingSystems} selected={form.rating_systems} onToggle={(value) => toggle("rating_systems", value)} />
                </>}
              </Section>
              <Section title="Password">
                <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
                  <Field label="Password"><input required type="password" autoComplete="new-password" maxLength={72} className={inputClass} value={form.password} onChange={(e) => update("password", e.target.value)} /></Field>
                  <Field label="Confirm password"><input required type="password" autoComplete="new-password" maxLength={72} className={inputClass} value={form.confirm_password} onChange={(e) => update("confirm_password", e.target.value)} /></Field>
                </div>
                <p className="text-xs text-[var(--cw-muted)]">Use at least {rules.password} characters with uppercase, lowercase and a number.</p>
              </Section>
              <PrimaryButton busy={busy}>Send verification code</PrimaryButton>
            </form>
          )}

          {step === 1 && (
            <form onSubmit={verify} className="mx-auto max-w-md space-y-5 py-5 text-center">
              <span className="mx-auto flex h-14 w-14 items-center justify-center rounded-2xl bg-[var(--cw-primary-soft)]"><ShieldCheck className="h-7 w-7 text-[var(--cw-ink)]" /></span>
              <div><h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Verify your email</h1><p className="mt-2 text-sm text-[var(--cw-muted)]">Enter the 6-digit code sent to <strong>{form.email}</strong>. It is valid for 5 minutes.</p></div>
              <input aria-label="6-digit code" required inputMode="numeric" pattern="[0-9]{6}" maxLength={6} value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, ""))} className={`${inputClass} cw-auth-code text-center text-2xl tracking-[.45em]`} />
              <PrimaryButton busy={busy}>Verify email</PrimaryButton>
              <button type="button" disabled={resendCooldown > 0 || busy} onClick={resend} className="text-sm font-medium text-[var(--cw-ink)] hover:underline disabled:text-[var(--cw-faint)] disabled:no-underline">{resendCooldown > 0 ? `Resend in ${resendCooldown}s` : "Resend code"}</button>
              <div><button type="button" disabled={busy} onClick={() => setStep(0)} className="text-sm text-[var(--cw-muted)] underline hover:text-[var(--cw-ink)]">Change my details</button></div>
            </form>
          )}

          {step === 2 && (
            <div className="space-y-6">
              <div><h1 className="text-2xl font-semibold text-[var(--cw-ink)]">Verification documents</h1><p className="mt-1 text-sm text-[var(--cw-muted)]">Upload readable PDF/JPG/PNG documents. Admin will verify these before approval.</p></div>
              <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
                <DocumentUpload label="Identity / PAN document" type="identity" onUpload={upload} uploaded={documents.find((item) => item.document_type === "identity")} />
                <DocumentUpload label="Professional qualification" type="qualification" onUpload={upload} uploaded={documents.find((item) => item.document_type === "qualification")} />
              </div>
              <div className="rounded-xl border border-[var(--cw-line)] bg-[var(--cw-canvas)] p-5">
                <h2 className="font-semibold text-[var(--cw-ink)]">Reviewer guidelines</h2>
                <ul className="mt-3 list-disc space-y-2 pl-5 text-sm leading-6 text-[var(--cw-muted)]">
                  <li>Review evidence independently, confidentially and without conflict of interest.</li>
                  <li>Use only the published checklist and provide clear comments for every correction.</li>
                  <li>Final certification is issued by ClimateWallah Admin, not by the reviewer.</li>
                  <li>A monthly reviewer plan is required for new assignments; expiry never removes already-earned payouts.</li>
                </ul>
              </div>
              <CheckRow checked={accepted.guidelines} onChange={(value) => setAccepted({ ...accepted, guidelines: value })}>I have read and accept the reviewer guidelines.</CheckRow>
              <CheckRow checked={accepted.declaration} onChange={(value) => setAccepted({ ...accepted, declaration: value })}>I declare that the submitted details and documents are genuine.</CheckRow>
              <button type="button" onClick={submitApplication} disabled={busy} className="cw-control cw-control-primary w-full">
                {busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <FileCheck2 className="h-4 w-4" />} Submit for verification
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

function Section({ title, children }: {title: string; children: React.ReactNode}) { return <section className="space-y-4"><h2 className="border-b border-[var(--cw-line)] pb-2 text-base font-semibold text-[var(--cw-ink)]">{title}</h2>{children}</section>; }

function Field({ label, children }: {label: string; children: React.ReactNode}) { return <label className="block"><span className="mb-1.5 block text-sm font-medium text-[var(--cw-ink)]">{label}</span>{children}</label>; }

function ChoiceField({ title, items, selected, onToggle }: {title: string; items: string[]; selected: string[]; onToggle: (item: string) => void}) {
  return <div><div className="mb-2 text-sm font-medium text-[var(--cw-ink)]">{title}</div><div className="flex flex-wrap gap-2">{items.map((item) => <button key={item} type="button" onClick={() => onToggle(item)} aria-pressed={selected.includes(item)} className={`min-h-11 rounded-lg border px-3 py-2 text-sm ${selected.includes(item) ? "border-[var(--cw-primary)] bg-[var(--cw-primary-soft)] font-semibold text-[var(--cw-ink)]" : "border-[var(--cw-line)] text-[var(--cw-muted)]"}`}>{item}</button>)}</div></div>;
}

function PrimaryButton({ busy, children }: {busy: boolean; children: React.ReactNode}) { return <button disabled={busy} className="cw-control cw-control-primary w-full">{busy && <Loader2 className="h-4 w-4 animate-spin" />}{children}</button>; }

function CheckRow({ checked, onChange, children }: {checked: boolean; onChange: (checked: boolean) => void; children: React.ReactNode}) { return <label className="flex cursor-pointer items-start gap-3 rounded-xl border border-[var(--cw-line)] p-4 text-sm text-[var(--cw-ink)]"><input type="checkbox" checked={checked} onChange={(e) => onChange(e.target.checked)} className="mt-0.5 h-4 w-4 accent-[var(--cw-primary)]" /><span>{children}</span></label>; }

function DocumentUpload({ label, type, onUpload, uploaded }: {label: string; type: string; onUpload: (type: string, file?: File) => void; uploaded?: VerificationDocument}) {
  const ref = useRef<HTMLInputElement>(null);
  return (
    <div className={`rounded-xl border p-5 ${uploaded ? "border-[var(--cw-primary)] bg-[var(--cw-primary-soft)]" : "border-dashed border-[var(--cw-line)] bg-white"}`}>
      <UploadCloud className="mb-3 h-6 w-6 text-[var(--cw-ink)]" />
      <div className="font-medium text-[var(--cw-ink)]">{label}</div>
      <div className="mt-1 truncate text-xs text-[var(--cw-muted)]">{uploaded?.original_name || "PDF, PNG, JPG or WEBP · max 15 MB"}</div>
      <input ref={ref} hidden type="file" accept=".pdf,.png,.jpg,.jpeg,.webp" onChange={(e) => onUpload(type, e.target.files?.[0])} />
      <button type="button" onClick={() => ref.current?.click()} className="cw-control cw-control-secondary mt-4">{uploaded ? "Replace file" : "Choose file"}</button>
    </div>
  );
}
