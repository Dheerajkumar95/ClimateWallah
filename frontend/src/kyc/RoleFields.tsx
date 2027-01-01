import React, {useEffect, useState} from "react";
import {api} from "@/lib/api";
import {Details} from "@/admin/components/ui";
import {Input} from "./parts";
import type {Professional, RoleDetails} from "./kyc";

const TYPES = ["Commercial", "Residential", "Hotel", "Hospital"];

function Choices({title, items, value, change}: {title: string; items: string[]; value: string[]; change: (value: string[]) => void}) {
  return <fieldset className="kyc-choices"><legend>{title} *</legend>{items.map(item => <label key={item} className="kyc-check">
    <input type="checkbox" checked={value.includes(item)} onChange={e => change(e.target.checked ? [...value, item] : value.filter(v => v !== item))}/><span>{item}</span></label>)}</fieldset>;
}

/** What the registration of the new role asks for. */
export function RoleFields({role, value, change}: {role: Professional; value: RoleDetails; change: (value: RoleDetails) => void}) {
  const [systems, setSystems] = useState<string[]>([]);
  useEffect(() => {
    if (role === "reviewer") api.get("/public/certification-types").then(r => setSystems(r.data.map((t: {code: string}) => t.code))).catch(() => {});
  }, [role]);
  if (role === "auditor") return <div className="kyc-grid">
    <Input label="Qualification" required minLength={2} maxLength={500} value={value.qualification || ""} onChange={e => change({...value, qualification: e.target.value})}/>
    <Input label="Auditor credential or registration number" required minLength={2} maxLength={150} value={value.credential || ""} onChange={e => change({...value, credential: e.target.value})}/>
    <Input label="Specialization" required minLength={2} maxLength={150} value={value.specialization || ""} onChange={e => change({...value, specialization: e.target.value})}/>
  </div>;
  return <><div className="kyc-grid">
    <Input label="Experience in years" required type="number" min={0} max={80} value={value.experience_years ?? ""} onChange={e => change({...value, experience_years: e.target.value === "" ? undefined : Number(e.target.value)})}/>
    <Input label="Specialisation" maxLength={500} value={value.specialisation || ""} onChange={e => change({...value, specialisation: e.target.value})}/>
  </div>
  <Choices title="Project types" items={TYPES} value={value.project_types || []} change={project_types => change({...value, project_types})}/>
  <Choices title="Certification systems" items={systems} value={value.rating_systems || []} change={rating_systems => change({...value, rating_systems})}/></>;
}

export const complete = (role: Professional, d: RoleDetails) => role === "auditor"
  ? [d.qualification, d.credential, d.specialization].every(text => (text || "").trim().length > 1)
  : d.experience_years !== undefined && !!d.project_types?.length && !!d.rating_systems?.length;

export function RoleFacts({role, value}: {role: Professional; value: RoleDetails}) {
  return <Details items={role === "auditor" ? [["Qualification", value.qualification], ["Credential", value.credential], ["Specialization", value.specialization]]
    : [["Experience", value.experience_years === undefined ? "" : `${value.experience_years} years`], ["Specialisation", value.specialisation], ["Project types", value.project_types?.join(", ")], ["Certification systems", value.rating_systems?.join(", ")]]}/>;
}
