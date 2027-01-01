import React, {useCallback, useEffect, useState} from "react";
import {Link} from "react-router-dom";
import {toast} from "sonner";
import {api, apiError} from "@/lib/api";
import {Btn, Details, Loader, PageHead} from "@/admin/components/ui";
import {ask} from "@/theme/ask";
import BankFields from "./BankFields";
import DocumentCard from "./DocumentCard";
import PhoneCheck from "./PhoneCheck";
import {Box, Gender, History, Input, Status} from "./parts";
import {day, DETAIL_KEYS, DETAIL_LABELS, GENDERS, moment, placed, PLACES, ROLE_NAMES, type KycDetails, type KycForm} from "./kyc";
import "./kyc.css";

const STATES = ["Andaman and Nicobar Islands", "Andhra Pradesh", "Arunachal Pradesh", "Assam", "Bihar", "Chandigarh", "Chhattisgarh", "Dadra and Nagar Haveli and Daman and Diu", "Delhi",
  "Goa", "Gujarat", "Haryana", "Himachal Pradesh", "Jammu and Kashmir", "Jharkhand", "Karnataka", "Kerala", "Ladakh", "Lakshadweep", "Madhya Pradesh", "Maharashtra", "Manipur", "Meghalaya",
  "Mizoram", "Nagaland", "Odisha", "Puducherry", "Punjab", "Rajasthan", "Sikkim", "Tamil Nadu", "Telangana", "Tripura", "Uttar Pradesh", "Uttarakhand", "West Bengal"];
const WORDS: Record<KycForm["status"], string> = {
  draft: "Fill in the form and send it. You can save it and continue later.",
  under_review: "Your details are being checked. You will get a notice and an email when there is a decision.",
  changes_requested: "Please correct the points below and send the form again. Everything else is kept.",
  approved: "Your identity and documents are verified.",
  rejected: "Your verification was not accepted. Contact the ClimateWallah team if you think this is a mistake.",
};
const PROMISES = {
  accurate: "My details are true and the documents are genuine and belong to me.",
  independent: "I work independently and confidentially, and I tell ClimateWallah about a conflict of interest before I accept a project.",
  data_use: "ClimateWallah may use these details and documents to check my identity and qualification and to pay me. I chose the identity document myself.",
};

export default function KycPage() {
  const [form, setForm] = useState<KycForm | null>(null);
  const [details, setDetails] = useState<KycDetails>({});
  const [answers, setAnswers] = useState<Record<string, string>>({});
  const [promises, setPromises] = useState<Record<string, boolean>>({});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  const load = useCallback(async () => {
    try {
      const data: KycForm = (await api.get("/professional/kyc")).data;
      setForm(data);
      setDetails({citizenship: "Indian", country: "India", ...data.details});
      setAnswers(data.answers);
      setError("");
    } catch (e) { setError(apiError(e)); }
  }, []);
  useEffect(() => { load(); }, [load]);

  if (error) return <div className="cw-card" role="alert"><p>{error}</p><Btn variant="outline" onClick={load}>Try again</Btn></div>;
  if (!form) return <Loader/>;
  const open = form.status === "draft" || form.status === "changes_requested";
  const indian = (details.citizenship || "").trim().toLowerCase() === "indian";
  const put = (key: keyof KycDetails) => (e: React.ChangeEvent<HTMLInputElement>) => setDetails({...details, [key]: e.target.value});
  const text = (key: keyof KycDetails, rest: React.ComponentProps<"input"> = {}) => <Input label={DETAIL_LABELS[key]} value={details[key] || ""} onChange={put(key)} maxLength={120} {...rest}/>;
  const papers = (ids: string[]) => form.fields.filter(f => f.kind === "document" && ids.includes(f.id)).map(field =>
    <DocumentCard key={field.id} field={field} paper={form.documents.find(d => d.document_type === field.id)} locked={!open}
      needed={field.required && (field.id !== "pan" || indian)} changed={setForm}/>);
  const extra = form.fields.filter(f => !placed.has(f.id));

  const store = async () => {
    const {data} = await api.put("/professional/kyc", {details, answers});
    setForm(data);
    setDetails(current => ({...current, phone: data.details.phone, alternate_phone: data.details.alternate_phone}));
    return data as KycForm;
  };
  async function save(event?: React.FormEvent) {
    event?.preventDefault();
    setBusy(true);
    try { await store(); toast.success("Saved"); }
    catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }
  async function send() {
    setBusy(true);
    try {
      const saved = await store();
      if (saved.missing.length) { toast.error(`Still missing: ${saved.missing.join(", ")}`); return; }
      if (!await ask({title: "Send your verification?", message: "You cannot change the form while it is being checked.", action: "Send for verification"})) return;
      setForm((await api.post("/professional/kyc/submit", promises)).data);
      window.scrollTo({top: 0});
      toast.success("Your verification was sent");
    } catch (e) { toast.error(apiError(e)); }
    finally { setBusy(false); }
  }

  return <div className="kyc-page" data-testid="kyc-page">
    <PageHead eyebrow={`${ROLE_NAMES[form.role]} account`} title="Verification" subtitle="Your identity, qualification and bank details, checked by ClimateWallah."><Status value={form.status}/></PageHead>
    <section className="cw-card kyc-box kyc-banner" aria-label="Status"><p>{WORDS[form.status]}</p>
      {form.submitted_at && <p className="kyc-note">Sent {moment(form.submitted_at)}{form.decided_at && form.decided_at > form.submitted_at && ` · Decided ${moment(form.decided_at)}`}</p>}
      {form.comment && form.status !== "under_review" && <p className="kyc-warning kyc-lines"><strong>Message from ClimateWallah:</strong> {form.comment}</p>}
      {open && <p className="kyc-note">Registered for the wrong role? <Link to={`/${form.role}/role-change`}>Ask for a role change</Link> before you fill in this form.</p>}
    </section>

    {open ? <form onSubmit={save} aria-label="Personal details and address" className="kyc-page">
      <Box title="Personal details" note="Write the name exactly as on your ID.">
        <div className="kyc-grid">
          {text("legal_name", {required: true})}
          {text("date_of_birth", {type: "date", required: true})}
          <Gender required value={details.gender || ""} change={gender => setDetails({...details, gender})}/>
          {text("citizenship", {required: true, maxLength: 64})}
          <div className="kyc-phone">{text("phone", {type: "tel", required: true, autoComplete: "tel"})}
            {form.phone_check && <PhoneCheck phone={details.phone || ""} verified={form.phone_verified && details.phone === form.details.phone}
              done={data => {setForm(data); setDetails({...details, phone: data.details.phone});}}/>}</div>
          {text("alternate_phone", {type: "tel"})}
        </div>
      </Box>
      <Box title="Address">
        <div className="kyc-grid">
          {text("address_line1", {required: true, maxLength: 250})}
          {text("address_line2", {maxLength: 250})}
          {text("city", {required: true})}
          {text("state", {required: true, list: "kyc-states"})}
          {text("postal_code", {required: true, maxLength: 12})}
          {text("country", {required: true})}
          <datalist id="kyc-states">{STATES.map(state => <option key={state} value={state}/>)}</datalist>
        </div>
        <div className="kyc-actions"><button className="cw-control cw-control-primary" disabled={busy}>Save details and address</button></div>
      </Box>
    </form> : <Box title="Personal details and address">
      <Details items={DETAIL_KEYS.filter(key => form.details[key]).map(key => [DETAIL_LABELS[key], key === "gender" ? GENDERS[form.details.gender!] : key === "date_of_birth" ? day(form.details[key]) : form.details[key]])}/>
    </Box>}

    <Box title="Photo and identity" note="Aadhaar is your choice, you can use another document. Your Aadhaar number is checked in your browser. ClimateWallah receives and stores only the last 4 digits."><div className="kyc-documents">{papers(PLACES.identity)}</div></Box>
    <Box title="PAN and bank account" note="Stored encrypted. Payments go to this account.">
      <BankFields bank={form.bank} name={details.legal_name || ""} indian={indian} locked={!open} saved={async () => setForm((await api.get("/professional/kyc")).data)}/>
      <div className="kyc-documents">{papers(PLACES.money)}</div>
    </Box>
    <Box title="Education and experience"><div className="kyc-documents">{papers(PLACES.study)}</div></Box>
    {!!extra.length && <Box title="Certifications and other details"><div className="kyc-documents">
      {extra.map(field => field.kind === "text" ? <Input key={field.id} wide label={field.label} help={field.help} required={field.required} disabled={!open} maxLength={500}
        value={answers[field.id] || ""} onChange={e => setAnswers({...answers, [field.id]: e.target.value})}/> : papers([field.id]))}
    </div></Box>}

    {open && <Box title="Declarations" id="send">
      {Object.entries(PROMISES).map(([key, words]) => <label key={key} className="kyc-check"><input type="checkbox" checked={!!promises[key]} onChange={e => setPromises({...promises, [key]: e.target.checked})}/><span>{words}</span></label>)}
      {!!form.missing.length && <div className="kyc-warning"><strong>Still missing</strong><ul>{form.missing.map(item => <li key={item}>{item}</li>)}</ul></div>}
      <div className="kyc-actions">
        <Btn disabled={busy || !Object.keys(PROMISES).every(key => promises[key])} onClick={send}>Send for verification</Btn>
        <Btn variant="outline" disabled={busy} onClick={() => save()}>Save and continue later</Btn>
      </div>
    </Box>}
    {!!form.history.length && <Box title="History"><History rows={form.history}/></Box>}
  </div>;
}
