import React from "react";
import {type HistoryEntry, GENDERS, moment, named} from "./kyc";

export function Box({title, note, children, id}: React.PropsWithChildren<{title: string; note?: React.ReactNode; id?: string}>) {
  return <section className="cw-card kyc-box" id={id} aria-label={title}><h2>{title}</h2>{note && <p className="kyc-note">{note}</p>}{children}</section>;
}

export function Input({label, help, wide, children, ...rest}: {label: string; help?: React.ReactNode; wide?: boolean} & React.ComponentProps<"input">) {
  return <label className={`kyc-field${wide ? " kyc-wide" : ""}`}><span>{label}{rest.required && <b aria-hidden="true"> *</b>}</span>
    {children || <input className="cw-input" {...rest}/>}{help && <small>{help}</small>}</label>;
}

export function Gender({value, change, required, disabled}: {value: string; change: (value: string) => void; required?: boolean; disabled?: boolean}) {
  return <Input label="Gender" required={required}><select className="cw-input" required={required} disabled={disabled} value={value} onChange={e => change(e.target.value)}>
    <option value="">Choose</option>{Object.entries(GENDERS).map(([key, label]) => <option key={key} value={key}>{label}</option>)}
  </select></Input>;
}

export function Status({value}: {value?: string}) {
  const tone = ["approved", "completed"].includes(value || "") ? "good" : ["rejected", "suspended"].includes(value || "") ? "bad" : "wait";
  return <span className={`kyc-status kyc-${tone}`}>{named(value)}</span>;
}

export function History({rows}: {rows: HistoryEntry[]}) {
  if (!rows.length) return <p className="kyc-note">Nothing has happened yet.</p>;
  return <ol className="kyc-history">{[...rows].reverse().map((row, i) => <li key={i}>
    <strong>{named(row.action)}</strong><span>{moment(row.at)}{row.by && ` · ${row.by}`}</span>{row.comment && <p>{row.comment}</p>}
  </li>)}</ol>;
}
