import type {Answers, Criterion, Decision, Evidence, EvidenceFile} from "./portal";

/** Shapes of the project room: discussion, team access, contributions and history. */

export interface RoomSection {
  id: string;
  name: string;
  can_edit?: boolean;
  criteria: Criterion[];
}

export interface RoomView {
  /** Which payload was requested: the checklist includes sections, responses and evidence. */
  view: string;
  me: string;
  name: string;
  city?: string;
  role?: string;
  status: string;
  permissions?: string[];
  version: number;
  stage: string;
  evidence_stages?: string[];
  tenant?: boolean;
  editable?: boolean;
  locked?: boolean;
  expert_stage?: string;
  sections: RoomSection[];
  responses: Answers;
  decisions: Record<string, Decision | undefined>;
  evidence: Evidence;
}

export interface RoomMessage {
  id: string;
  kind: string;
  sender: string;
  name: string;
  role?: string;
  body?: string;
  created_at: string;
  due?: string;
  done?: boolean;
  filename?: string;
  original_name?: string;
  updated_by?: string;
  last_update?: {actor: string; at: string};
  seen: string[];
  delivered: string[];
}

export interface MessagePage {
  rows: RoomMessage[];
  more: boolean;
  revision: string;
  unchanged?: boolean;
  unread?: string[];
}

/** The part of a file record that an attachment link needs. */
export type AttachedFile = Pick<EvidenceFile, "id" | "filename" | "original_name" | "document" | "stage" | "edited">;

export interface AccessPerson {
  id?: string;
  uid?: string;
  name: string;
  email?: string;
  designation?: string;
  level?: string;
  permissions?: string[];
  sections?: Record<string, string> | null;
  accepted?: boolean;
  blocked?: boolean;
  expires?: string;
}

/** Access given to one person, as sent to the API. */
export interface AccessGrant {
  uid: string;
  level: string;
  sections: Record<string, string> | null;
  permissions: string[];
  manage_team: boolean;
  submit: boolean;
  resend?: boolean;
}

export interface AccessModel {
  owner?: boolean;
  locked?: boolean;
  expert?: boolean;
  assisted?: boolean;
  version: number;
  assignment_version?: number;
  members: (AccessPerson & {id: string})[];
  team: (AccessPerson & {uid: string})[];
  presets: Record<string, string[]>;
  sections: {slug: string; name: string}[];
}

export interface TeamMember {
  id: string;
  uid: string;
  name: string;
  email: string;
  designation: string;
  level?: string;
  status: string;
  expires: string;
  history: {actor: string; kind: string; at: string}[];
}

export interface TeamProject {
  id: string;
  name: string;
  status: string;
  members?: {id: string; accepted?: boolean; expires: string}[];
}

export interface TeamDirectory {
  members: TeamMember[];
  projects: TeamProject[];
  incoming: {id: string; inviter: string; designation: string; expires: string}[];
}

/** One entry of the project activity or of a requirement's change history. */
export interface HistoryEntry {
  at: string;
  kind?: string;
  event?: string;
  title?: string;
  actor?: string;
  role?: string;
  reason?: string;
  note?: string;
  criterion?: string;
  file?: string;
  file_id?: string;
  filename?: string;
  message_id?: string;
  attachment?: AttachedFile;
  member?: {name?: string};
  before?: object;
  after?: {file?: string} & object;
  from?: string;
  to?: string;
  enabled?: boolean;
}
