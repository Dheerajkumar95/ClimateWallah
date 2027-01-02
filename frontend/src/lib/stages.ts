/** The stages of a certification project. A client chooses one or both when creating it. */
export const STAGES = ["Precertification", "Certification"] as const;

export const stageLabel = (stage: string) => stage === "Precertification" ? "Pre-certification" : stage;

/** Older records name one stage only. A project without stages gives an empty list. */
export function projectStages(project: {evidence_stage?: string; evidence_stages?: string[] | null}): string[] {
  if (project.evidence_stages?.length) return project.evidence_stages;
  return project.evidence_stage ? [project.evidence_stage] : [];
}

/** Options of a document list. With two stages the value carries the stage, because both can name the same document. */
export const documentValue = (stage: string, document = "") => stage + "\n" + document;
export function splitDocument(value: string): {stage: string; document: string} {
  const at = value.indexOf("\n");
  return {stage: value.slice(0, at), document: value.slice(at + 1)};
}
