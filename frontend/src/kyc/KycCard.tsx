import React, {useEffect, useState} from "react";
import {Link} from "react-router-dom";
import {BadgeCheck} from "lucide-react";
import {api, apiError} from "@/lib/api";
import {Status} from "./parts";
import type {KycForm, Professional} from "./kyc";
import "./kyc.css";

/** The entry to the verification on the account page. */
export default function KycCard({role}: {role: Professional}) {
  const [form, setForm] = useState<KycForm | null>(null);
  const [error, setError] = useState("");
  useEffect(() => { api.get("/professional/kyc").then(r => setForm(r.data)).catch(e => setError(apiError(e))); }, []);
  const open = form && (form.status === "draft" || form.status === "changes_requested");
  return <section className="cw-card kyc-box kyc-banner" aria-label="Verification">
    <h2><BadgeCheck size={20}/> {open ? "Complete your verification" : "Verification"} {form && <Status value={form.status}/>}</h2>
    {error ? <p role="alert">{error}</p> : !form ? <p role="status">Loading…</p> : <>
      <p>{form.status === "draft" ? "Your account is open. ClimateWallah now needs your address, identity, education and bank details before you can receive work."
        : form.status === "changes_requested" ? form.comment : form.status === "under_review" ? "Your details are being checked." : form.status === "approved" ? "Your identity and documents are verified." : form.comment}</p>
      <div className="kyc-actions"><Link className={`cw-control ${open ? "cw-control-primary" : "cw-control-secondary"}`} to={`/${role}/kyc`}>{open ? "Continue verification" : "View verification"}</Link>
        <Link className="cw-control cw-control-ghost" to={`/${role}/role-change`}>Wrong role?</Link></div>
    </>}
  </section>;
}
