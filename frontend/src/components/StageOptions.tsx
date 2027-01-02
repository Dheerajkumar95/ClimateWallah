import React from "react";
import {documentValue, stageLabel} from "@/lib/stages";

/** Options of a document list for the chosen stages. With two stages every option names its own. */
export default function StageOptions({stages, documents, general}: {stages: readonly string[]; documents?: Record<string, string[]>; general: string}) {
  return <>{(stages.length ? stages : [""]).flatMap(stage => ["", ...(documents?.[stage] || [])].map(title =>
    <option key={documentValue(stage, title)} value={documentValue(stage, title)}>
      {(stages.length > 1 ? stageLabel(stage) + " · " : "") + (title || general)}
    </option>))}</>;
}
