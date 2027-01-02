import React from "react";
import type {EditedMark, FileChange} from "./editing";
import "./files.css";

/** Tells everyone who sees the file that it was edited, by whom, what changed, and where the original is. */
export default function EditedNote({edited, href}: {edited?: EditedMark; href?: (change: FileChange, version: number) => string}) {
  const changes = edited?.changes;
  if (!changes?.length) return null;
  const last = changes[changes.length - 1]!;
  return <details className="fe-note">
    <summary><b>Edited</b> by {last.by} · {new Date(last.at).toLocaleString()}</summary>
    <ol>{changes.map((change, i) => <li key={i}>
      <b>{change.by}</b>{change.role && ` (${change.role})`} · {new Date(change.at).toLocaleString()}
      <ul>{change.steps.map((step, n) => <li key={n}>{step}</li>)}</ul>
      {href && <a href={href(change, i)} target="_blank" rel="noopener noreferrer">{i ? `Open version ${i + 1} before this change` : "Open the original file"}</a>}
    </li>)}</ol>
  </details>;
}
