import React from "react";
import {Gender, Input} from "./parts";
import "./kyc.css";

export interface Personal {phone?: string; alternate_phone: string; gender: string; citizenship: string}
export const NO_ANSWERS: Personal = {alternate_phone: "", gender: "", citizenship: "Indian"};

/** The additional questions of both application forms. The auditor form has no phone field of its own. */
export default function PersonalFields({value, change, phone}: {value: Personal; change: (value: Personal) => void; phone?: boolean}) {
  const put = (key: keyof Personal) => (e: React.ChangeEvent<HTMLInputElement>) => change({...value, [key]: e.target.value});
  return <div className="kyc-grid">
    {phone && <Input label="Mobile number" required type="tel" autoComplete="tel" value={value.phone || ""} onChange={put("phone")}/>}
    <Input label="Alternate mobile number (optional)" type="tel" value={value.alternate_phone} onChange={put("alternate_phone")}/>
    <Gender required value={value.gender} change={gender => change({...value, gender})}/>
    <Input label="Citizenship" required minLength={2} maxLength={64} value={value.citizenship} onChange={put("citizenship")}/>
  </div>;
}
