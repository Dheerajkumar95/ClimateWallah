import React from "react";
import {Leaf,Check} from "lucide-react";
import {Link} from "react-router-dom";
export default function ProfessionalHeader({role,step}:{role:"Reviewer"|"Auditor";step:number}){
 return <>
        <Link to="/portal/login" className="mb-6 inline-flex items-center gap-2 text-sm text-[var(--cw-muted)] hover:text-[var(--cw-ink)]">Back to sign in</Link>
        <div className="mb-7 flex items-center gap-3">
          <span className="flex h-11 w-11 items-center justify-center rounded-xl bg-[var(--cw-primary-soft)]"><Leaf className="h-6 w-6 text-[var(--cw-ink)]" /></span>
          <div><div className="text-xl font-semibold text-[var(--cw-ink)]">Become a {role}</div><div className="text-sm text-[var(--cw-muted)]">Join the ClimateWallah professional review network</div></div>
        </div>

        <div className="mb-5 grid grid-cols-3 gap-2">
          {["Profile & email", "Verification", "Documents & approval"].map((label, index) => (
            <div key={label} className={`min-w-0 break-words rounded-xl border px-3 py-3 text-center text-sm font-semibold ${index <= step ? "border-[var(--cw-primary)] bg-[var(--cw-primary-soft)] text-[var(--cw-ink)]" : "border-[var(--cw-line)] bg-white text-[var(--cw-muted)]"}`}>
              <span className="mr-1.5 inline-flex h-5 w-5 items-center justify-center rounded-full bg-white">{index < step ? <Check className="h-3 w-3" /> : index + 1}</span>{label}
            </div>
          ))}
        </div>

 </>;
}
