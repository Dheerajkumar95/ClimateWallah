import type {Certification} from "@/lib/workspace";
import type {GeoLocation} from "@/types/portal";
import type { ApiFailure } from "@/lib/api";
import React, { useEffect, useState } from "react";
import { useNavigate, useParams } from "react-router-dom";
import { Loader2, Check, ChevronLeft, ChevronRight } from "lucide-react";
import { toast } from "sonner";
import { api } from "@/lib/api";
import { apiError } from "../PortalAuthContext";
import { PageHeader, Card, inpCls } from "./ui";
import {STAGES, stageLabel} from "@/lib/stages";
import { GeoLocationField } from "../components/GeoLocationField";

const STEPS = ["Details", "Building Info", "Location"];

const AREA_UNITS = ["sq.m", "sq.ft"];

export default function CreateProject() {
  const navigate = useNavigate();
  const { certificationCode = "IGBC" } = useParams();
  const [certification, setCertification] = useState<Certification | null>(null);
  const [step, setStep] = useState(0);
  const [saving, setSaving] = useState(false);
  const [form, setForm] = useState({
    name: "", certification_type: certificationCode.toUpperCase(), project_type: "Commercial", occupancy_type: "owner",
    building_info: {
      space_title: "", occupancy_category: "", built_up_area: "", built_up_unit: "sq.m",
      target_area: "", target_unit: "sq.m", site_area: "", num_floors: "", num_buildings: "1",
      permanent_occupancy: "", visitor_occupancy: "", construction_type: "New",
      part_of_larger: false, parent_development: "", start_date: "", completion_date: "",
      description: "",
    },
    location: { address1: "", address2: "", city: "", state: "", country: "India", pincode: "", geo: null as GeoLocation | null },
    privacy: { confidential: false, owner_developer: "", organization: "", architect: "", main_contact: "" },
    settings: { stages: ["Precertification"] as string[], target_rating: "Gold" },
    team: [],
  });

  useEffect(() => {
    api.get(`/public/certification-types/${certificationCode}`)
      .then(({ data }) => {
        if (data.coming_soon) return navigate("/portal/projects/new", { replace: true });
        setCertification(data);
        setForm(prev => ({ ...prev, certification_type: data.code,
          project_type: data.code === "IGBC" ? "Commercial" : data.configured_project_types?.[0] || "Commercial" }));
      })
      .catch(() => {
        toast.error("Certification pathway is unavailable");
        navigate("/portal/projects/new", { replace: true });
      });
  }, [certificationCode, navigate]);

  const set = (path: string, value: unknown) => {
    setForm((f) => {
      const next: Record<string, unknown> = { ...f };
      if (path.includes(".")) {
        const [a, b] = path.split(".");
        next[a] = { ...next[a] as object, [b]: value };
      } else next[path] = value;
      return next as typeof f;
    });
  };

  const next = () => {
    if (step === 0 && form.name.trim().length < 2) return toast.error("Enter at least two characters for the project name.");
    if (step === 0 && certification?.code === "IGBC" && !form.settings.stages.length) return toast.error("Select at least one submission stage.");
    if (step === 1 && !(Number(form.building_info.target_area) > 0 || Number(form.building_info.built_up_area) > 0))
      return toast.error("Enter a positive built-up or certification area.");
    setStep(s => Math.min(STEPS.length - 1, s + 1));
  };
  const prev = () => setStep((s) => Math.max(0, s - 1));

  const submit = async () => {
    if (saving) return;
    if (!form.name.trim()) { toast.error("Project name is required"); setStep(0); return; }
    if (!(Number(form.building_info.target_area) > 0 || Number(form.building_info.built_up_area) > 0)) {
      toast.error("Enter a valid target certification or built-up area");
      setStep(1);
      return;
    }
    setSaving(true);
    try {
      const { data } = await api.post("/client/projects", {...form, settings: {...form.settings, stage: form.settings.stages[0]}});
      toast.success("Project created");
      navigate(`/portal/projects/${data.id}`);
    } catch (err) {
      toast.error(apiError((err as ApiFailure).response?.data?.detail) || "Could not create project");
    } finally {
      setSaving(false);
    }
  };

  if (!certification || certification.code !== certificationCode.toUpperCase()) return <p role="status">Loading pathway…</p>;
  return (
    <div data-testid="create-project">
      <PageHeader
        title={`Create ${certification?.name || certificationCode.toUpperCase()} Project`}
        subtitle={`${certification?.full_name || "Certification pathway"} · complete the project setup below.`}
      />

      {/* Stepper */}
      <div className="studio-filter studio-steps">
        {STEPS.map((s, i) => (
          <React.Fragment key={s}>
            <button disabled={i > step || saving} aria-current={step === i ? "step" : undefined} onClick={() => setStep(i)} className="flex items-center gap-2 shrink-0" data-testid={`step-${i}`}>
              <span className={`h-7 w-7 rounded-full flex items-center justify-center text-xs font-semibold ${i < step ? "bg-natural-green text-deep-forest-green" : i === step ? "bg-deep-forest-green text-white" : "bg-warm-beige text-charcoal/50"}`}>
                {i < step ? <Check className="h-4 w-4" /> : i + 1}
              </span>
              <span className={`text-sm ${i === step ? "text-charcoal font-medium" : "text-charcoal/60"}`}>{s}</span>
            </button>
            {i < STEPS.length - 1 && <span className="hidden sm:block h-px w-6 bg-border shrink-0" />}
          </React.Fragment>
        ))}
      </div>

      <Card className="space-y-5">
        {step === 0 && (
          <>
            <div>
              <label htmlFor="create-project-project-name" className="block text-sm font-medium text-charcoal/80 mb-1.5">Project name *</label>
              <input id="create-project-project-name" className={inpCls} value={form.name} onChange={(e) => set("name", e.target.value)} placeholder="e.g. Green HQ Tower" data-testid="cp-name" />
            </div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              <div>
                <label htmlFor="create-project-project-type" className="block text-sm font-medium text-charcoal/80 mb-1.5">Project type</label>
                <select id="create-project-project-type" className={inpCls} value={form.project_type} onChange={(e) => set("project_type", e.target.value)} data-testid="cp-type">
                  {certification.code === "IGBC" ? <>
                    <option value="Commercial">Commercial</option>
                    <option disabled value="Residential">Residential — Coming soon</option>
                  </> : (certification.configured_project_types as string[]).map(t => <option key={t}>{t}</option>)}
                </select>
              </div>
              <div>
                <label htmlFor="create-project-occupancy" className="block text-sm font-medium text-charcoal/80 mb-1.5">Occupancy</label>
                <select id="create-project-occupancy" className={inpCls} value={form.occupancy_type} onChange={(e) => set("occupancy_type", e.target.value)} data-testid="cp-occupancy">
                  <option value="owner">Owner-occupied</option>
                  <option value="tenant">Tenant-occupied</option>
                </select>
              </div>
            </div>
            {certification.code === "IGBC" && <fieldset data-testid="cp-stages">
              <legend className="block text-sm font-medium text-charcoal/80 mb-1.5">Submission stage *</legend>
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                {STAGES.map(stage => <label key={stage} className={`flex items-center gap-2.5 rounded-lg border px-3 py-3 text-sm ${form.settings.stages.includes(stage) ? "border-natural-green bg-[#f2f7f4] font-medium" : "border-border"}`}>
                  <input type="checkbox" className="h-4 w-4 accent-natural-green" checked={form.settings.stages.includes(stage)} data-testid={`cp-stage-${stage}`}
                    onChange={e => set("settings.stages", STAGES.filter(s => s === stage ? e.target.checked : form.settings.stages.includes(s)))}/>
                  {stageLabel(stage)}</label>)}
              </div>
              <p className="mt-2 text-xs text-charcoal/70">{form.settings.stages.length === 2
                ? "Each requirement will ask for the documents of both stages before you can submit."
                : "Each requirement will ask only for the documents of the selected stage. Select both if you need both."}</p>
            </fieldset>}
          </>
        )}

        {step === 1 && (
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div className="sm:col-span-2"><label htmlFor="create-project-building-space-title" className="block text-sm font-medium text-charcoal/80 mb-1.5">Building / space title</label><input id="create-project-building-space-title" className={inpCls} value={form.building_info.space_title} onChange={(e) => set("building_info.space_title", e.target.value)} data-testid="cp-space-title" /></div>
            <div><label htmlFor="create-project-occupancy-category" className="block text-sm font-medium text-charcoal/80 mb-1.5">Occupancy category</label><input id="create-project-occupancy-category" className={inpCls} value={form.building_info.occupancy_category} onChange={(e) => set("building_info.occupancy_category", e.target.value)} placeholder="e.g. Office, Retail" /></div>
            <div><label htmlFor="create-project-construction-type" className="block text-sm font-medium text-charcoal/80 mb-1.5">Construction type</label>
              <select id="create-project-construction-type" className={inpCls} value={form.building_info.construction_type} onChange={(e) => set("building_info.construction_type", e.target.value)}>
                {["New", "Existing", "Major Renovation"].map((t) => <option key={t}>{t}</option>)}
              </select></div>
            <div className="grid grid-cols-[1fr_90px] gap-2"><div><label htmlFor="create-project-gross-built-up-area" className="block text-sm font-medium text-charcoal/80 mb-1.5">Gross built-up area</label><input id="create-project-gross-built-up-area" type="number" className={inpCls} value={form.building_info.built_up_area} onChange={(e) => set("building_info.built_up_area", e.target.value)} data-testid="cp-area" /></div><div><label htmlFor="create-project-unit" className="block text-sm font-medium text-charcoal/80 mb-1.5">Unit</label><select id="create-project-unit" className={inpCls} value={form.building_info.built_up_unit} onChange={(e) => set("building_info.built_up_unit", e.target.value)}>{AREA_UNITS.map((u) => <option key={u}>{u}</option>)}</select></div></div>
            <div className="grid grid-cols-[1fr_90px] gap-2"><div><label htmlFor="create-project-target-certification-area" className="block text-sm font-medium text-charcoal/80 mb-1.5">Target certification area</label><input id="create-project-target-certification-area" type="number" className={inpCls} value={form.building_info.target_area} onChange={(e) => set("building_info.target_area", e.target.value)} /></div><div><label htmlFor="create-project-unit-2" className="block text-sm font-medium text-charcoal/80 mb-1.5">Unit</label><select id="create-project-unit-2" className={inpCls} value={form.building_info.target_unit} onChange={(e) => set("building_info.target_unit", e.target.value)}>{AREA_UNITS.map((u) => <option key={u}>{u}</option>)}</select></div></div>
            <div><label htmlFor="create-project-site-area" className="block text-sm font-medium text-charcoal/80 mb-1.5">Site area (sq.m)</label><input id="create-project-site-area" type="number" className={inpCls} value={form.building_info.site_area} onChange={(e) => set("building_info.site_area", e.target.value)} /></div>
            <div><label htmlFor="create-project-number-of-buildings" className="block text-sm font-medium text-charcoal/80 mb-1.5">Number of buildings</label><input id="create-project-number-of-buildings" type="number" className={inpCls} value={form.building_info.num_buildings} onChange={(e) => set("building_info.num_buildings", e.target.value)} /></div>
            <details className="sm:col-span-2">
              <summary className="cursor-pointer py-2 text-sm font-medium">Additional building details</summary>
              <div className="grid gap-4 sm:grid-cols-2 py-3">
            <div><label htmlFor="create-project-number-of-floors" className="block text-sm font-medium text-charcoal/80 mb-1.5">Number of floors</label><input id="create-project-number-of-floors" type="number" className={inpCls} value={form.building_info.num_floors} onChange={(e) => set("building_info.num_floors", e.target.value)} data-testid="cp-floors" /></div>
            <div><label htmlFor="create-project-permanent-occupancy" className="block text-sm font-medium text-charcoal/80 mb-1.5">Permanent occupancy</label><input id="create-project-permanent-occupancy" type="number" className={inpCls} value={form.building_info.permanent_occupancy} onChange={(e) => set("building_info.permanent_occupancy", e.target.value)} /></div>
            <div><label htmlFor="create-project-visitor-transient-occupancy" className="block text-sm font-medium text-charcoal/80 mb-1.5">Visitor / transient occupancy</label><input id="create-project-visitor-transient-occupancy" type="number" className={inpCls} value={form.building_info.visitor_occupancy} onChange={(e) => set("building_info.visitor_occupancy", e.target.value)} /></div>
            <div><label htmlFor="create-project-start-date" className="block text-sm font-medium text-charcoal/80 mb-1.5">Start date</label><input id="create-project-start-date" type="date" className={inpCls} value={form.building_info.start_date} onChange={(e) => set("building_info.start_date", e.target.value)} /></div>
            <div><label htmlFor="create-project-expected-completion" className="block text-sm font-medium text-charcoal/80 mb-1.5">Expected completion</label><input id="create-project-expected-completion" type="date" className={inpCls} value={form.building_info.completion_date} onChange={(e) => set("building_info.completion_date", e.target.value)} /></div>
            <label className="sm:col-span-2 flex items-center gap-2 text-sm text-charcoal/80"><input type="checkbox" className="h-4 w-4 accent-natural-green" checked={form.building_info.part_of_larger} onChange={(e) => set("building_info.part_of_larger", e.target.checked)} /> Part of a larger development?</label>
            {form.building_info.part_of_larger && <div className="sm:col-span-2"><input className={inpCls} placeholder="Parent development name" value={form.building_info.parent_development} onChange={(e) => set("building_info.parent_development", e.target.value)} /></div>}
            <div className="sm:col-span-2"><label htmlFor="create-project-project-description" className="block text-sm font-medium text-charcoal/80 mb-1.5">Project description</label><textarea id="create-project-project-description" rows={3} className={inpCls + " resize-y"} value={form.building_info.description} onChange={(e) => set("building_info.description", e.target.value)} /></div>
              </div>
            </details>
          </div>
        )}

        {step === 2 && (
          <div className="space-y-4">
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              <div className="sm:col-span-2"><label htmlFor="create-project-address-line-1" className="block text-sm font-medium text-charcoal/80 mb-1.5">Address line 1</label><input id="create-project-address-line-1" className={inpCls} value={form.location.address1} onChange={(e) => set("location.address1", e.target.value)} data-testid="cp-address" /></div>
              <div className="sm:col-span-2"><label htmlFor="create-project-address-line-2" className="block text-sm font-medium text-charcoal/80 mb-1.5">Address line 2</label><input id="create-project-address-line-2" className={inpCls} value={form.location.address2} onChange={(e) => set("location.address2", e.target.value)} /></div>
              <div><label htmlFor="create-project-city" className="block text-sm font-medium text-charcoal/80 mb-1.5">City</label><input id="create-project-city" className={inpCls} value={form.location.city} onChange={(e) => set("location.city", e.target.value)} data-testid="cp-city" /></div>
              <div><label htmlFor="create-project-state" className="block text-sm font-medium text-charcoal/80 mb-1.5">State</label><input id="create-project-state" className={inpCls} value={form.location.state} onChange={(e) => set("location.state", e.target.value)} /></div>
              <div><label htmlFor="create-project-country-region" className="block text-sm font-medium text-charcoal/80 mb-1.5">Country / region</label><input id="create-project-country-region" className={inpCls} value={form.location.country} onChange={(e) => set("location.country", e.target.value)} /></div>
              <div><label htmlFor="create-project-postal-code" className="block text-sm font-medium text-charcoal/80 mb-1.5">Postal code</label><input id="create-project-postal-code" className={inpCls} value={form.location.pincode} onChange={(e) => set("location.pincode", e.target.value)} /></div>
            </div>
            <div>
              <div className="block text-sm font-medium text-charcoal/80 mb-2">Geo location <span className="text-xs text-charcoal/60">(kept private)</span></div>
              <GeoLocationField value={form.location.geo} onChange={(g) => set("location.geo", g)}
                onResolveAddress={(a) => setForm((f) => ({ ...f, location: { ...f.location, city: a.city || f.location.city, state: a.state || f.location.state, country: a.country || f.location.country, pincode: a.pincode || f.location.pincode } }))} />
            </div>
          <details className="sm:col-span-2">
            <summary className="cursor-pointer text-sm font-medium">Privacy, contacts and target rating</summary>
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <label className="sm:col-span-2 flex items-center gap-2 text-sm text-charcoal/80"><input type="checkbox" className="h-4 w-4 accent-natural-green" checked={form.privacy.confidential} onChange={(e) => set("privacy.confidential", e.target.checked)} data-testid="cp-confidential" /> Keep project-data submissions confidential</label>
            <div><label htmlFor="create-project-project-owner-developer" className="block text-sm font-medium text-charcoal/80 mb-1.5">Project owner / developer</label><input id="create-project-project-owner-developer" className={inpCls} value={form.privacy.owner_developer} onChange={(e) => set("privacy.owner_developer", e.target.value)} /></div>
            <div><label htmlFor="create-project-organisation" className="block text-sm font-medium text-charcoal/80 mb-1.5">Organisation</label><input id="create-project-organisation" className={inpCls} value={form.privacy.organization} onChange={(e) => set("privacy.organization", e.target.value)} /></div>
            <div><label htmlFor="create-project-architect-consultant" className="block text-sm font-medium text-charcoal/80 mb-1.5">Architect / consultant</label><input id="create-project-architect-consultant" className={inpCls} value={form.privacy.architect} onChange={(e) => set("privacy.architect", e.target.value)} /></div>
            <div><label htmlFor="create-project-main-project-contact" className="block text-sm font-medium text-charcoal/80 mb-1.5">Main project contact</label><input id="create-project-main-project-contact" className={inpCls} value={form.privacy.main_contact} onChange={(e) => set("privacy.main_contact", e.target.value)} /></div>
            <div className="sm:col-span-2"><label htmlFor="create-project-target-rating" className="block text-sm font-medium text-charcoal/80 mb-1.5">Target rating</label>
              <select id="create-project-target-rating" className={inpCls} value={form.settings.target_rating} onChange={(e) => set("settings.target_rating", e.target.value)}>{["Certified", "Silver", "Gold", "Platinum"].map((r) => <option key={r}>{r}</option>)}</select></div>
          </div>
          </details>
          </div>
        )}

        <div className="flex items-center justify-between pt-2 border-t border-border">
          <button onClick={prev} disabled={step === 0} className="inline-flex items-center gap-1.5 text-sm text-charcoal/70 disabled:opacity-40"><ChevronLeft className="h-4 w-4" /> Back</button>
          {step < STEPS.length - 1 ? (
            <button onClick={next} data-testid="cp-next" className="inline-flex items-center gap-1.5 rounded-lg bg-deep-forest-green text-off-white px-4 py-2.5 text-sm font-medium hover:bg-[#20DB72] transition-colors">Next <ChevronRight className="h-4 w-4" /></button>
          ) : (
            <button onClick={submit} disabled={saving} data-testid="cp-submit" className="inline-flex items-center gap-2 rounded-lg bg-deep-forest-green text-off-white px-5 py-2.5 text-sm font-medium hover:bg-[#20DB72] transition-colors disabled:opacity-60">{saving && <Loader2 className="h-4 w-4 animate-spin" />} Create project</button>
          )}
        </div>
      </Card>
    </div>
  );
}

