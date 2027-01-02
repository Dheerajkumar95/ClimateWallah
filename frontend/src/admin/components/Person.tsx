import React from "react";
import type {AdminProject} from "@/types/admin";
import "./person.css";

type Tone = "good" | "wait" | "bad" | "plain";
const TONES: Record<string, Tone> = {
  approved: "good", active: "good", certified: "good", forwarded: "good",
  rejected: "bad", suspended: "bad", expired: "bad", deleted: "bad",
  pending_documents: "wait", pending_review: "wait", changes_requested: "wait", not_started: "wait", under_review: "wait",
};
const NAMES: Record<string, string> = {pending_review: "Under review", not_started: "Not started"};
const named = (value: string) => NAMES[value] || (value.charAt(0).toUpperCase() + value.slice(1)).replace(/_/g, " ");
const DONE = ["forwarded", "certified", "rejected"];

export function Tag({value, prefix = ""}: {value?: string; prefix?: string}) {
  return value ? <span className={`cw-tag cw-tag-${TONES[value] || "plain"}`}>{prefix}{prefix ? named(value).toLowerCase() : named(value)}</span> : null;
}

export function PersonHead({name, id, email, children}: React.PropsWithChildren<{name?: string; id?: string; email?: string}>) {
  const initials = (name || "?").split(/\s+/).filter(Boolean).slice(0, 2).map(word => [...word][0]).join("").toUpperCase();
  return <header className="cw-pro-head">
    <span className="cw-pro-mark" aria-hidden="true">{initials}</span>
    <div><strong>{name || "No name"}</strong><small>{[id, email].filter(Boolean).join(" · ")}</small>
      <div className="cw-pro-tags">{children}</div></div>
  </header>;
}

/** Label and value in two calm columns. An absent value says so instead of leaving a dash. */
export function PersonFacts({items}: {items: [string, React.ReactNode][]}) {
  return <dl className="cw-pro-facts">{items.map(([label, value]) => <div key={label}><dt>{label}</dt>
    <dd className={value || value === 0 ? undefined : "cw-empty"}>{value || value === 0 ? value : "Not given"}</dd></div>)}</dl>;
}

export function PersonProjects({projects}: {projects: AdminProject[]}) {
  const groups: [string, AdminProject[]][] = [["Current projects", projects.filter(p => !DONE.includes(p.status))], ["Completed projects", projects.filter(p => DONE.includes(p.status))]];
  return <>{groups.map(([title, rows]) => <section key={title} aria-label={title}>
    <h3>{title} <small>{rows.length}</small></h3>
    {!rows.length ? <p className="cw-pro-none">{title === "Current projects" ? "No project is assigned now." : "No project is completed yet."}</p> :
      <ul className="cw-pro-rows">{rows.map(p => <li key={p.id}>
        <div><strong>{p.name}</strong><small>{[p.client?.name, p.project_type, p.updated_at && `updated ${p.updated_at.slice(0, 10)}`].filter(Boolean).join(" · ")}</small></div>
        <Tag value={p.status}/></li>)}</ul>}
  </section>)}</>;
}
