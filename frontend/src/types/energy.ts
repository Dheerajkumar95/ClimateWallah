import type {EditedMark} from '@/components/files/editing';
import type {AssignmentEntry, DraftProject} from "./portal";

/** Shapes returned by the energy audit API, shared by the client, auditor and administrator screens. */

export type AuditRole = string;
export type Period = string;

/** Submits one change. The workspace owns the busy state, the error message and the refresh. */
export type Run = <Value>(action: () => Promise<Value>, reload?: boolean, successMessage?: string) => Promise<{ok: boolean; value?: Value}>;

export type CellValue = string | number | boolean | null | undefined;
export type Cells = Record<string, CellValue>;

export interface CellDefinition {
  type?: string;
  label?: string;
  options?: (string | number | {value: string | number; label: string})[];
  max_length?: number;
  integer?: boolean;
  min?: number;
  max?: number;
  placeholder?: string;
  required?: boolean;
  unit?: string;
  guidance?: string;
  bill_derived?: boolean;
  computed?: boolean;
  source_cell?: string;
}

export interface FieldGroup {
  id: string;
  title?: string;
  description?: string;
  type?: string;
  fields?: {cell: string}[];
  columns?: {key: string; label: string}[];
  row_start?: number;
  row_end?: number;
  initial_rows?: number;
  fixed_rows?: boolean;
}

export interface FormSection {
  id: string;
  title: string;
  description?: string;
  groups?: FieldGroup[];
  allow_not_applicable?: boolean;
  defaults?: Cells;
  cells?: Record<string, CellDefinition>;
  calculated_cells?: Record<string, unknown>;
  fixed_cells?: Record<string, CellValue>;
}
export interface FormSchema {sections: FormSection[]}

export interface SectionEntry {
  complete?: boolean;
  not_applicable?: boolean;
  notes?: string;
  cells?: Cells;
}

export interface AuditForm {
  revision: number;
  sections: Record<string, SectionEntry | undefined>;
  calculated?: Record<string, Cells | undefined>;
  expected?: Period[];
  start?: Period;
  current_section?: string;
  bill_period_locked?: boolean;
  migration_notes?: {section_id: string; message: string}[];
}

/** One time-of-day slot copied from a bill. */
export interface TariffSlot {
  label?: string;
  start?: string;
  end?: string;
  unit?: string;
  units?: string | number | null;
  adjustment?: string | number | null;
}

/** Values read from one bill. Field names come from the extraction schema. */
export type BillData = {
  tod?: TariffSlot[];
  kwh?: number | string | null;
  payable?: number | string | null;
  recorded_demand?: number | string | null;
  pf?: number | string | null;
  demand_unit?: string | null;
};

export interface EnergyBill {
  id: string;
  month: Period;
  confirmed?: boolean;
  sha256?: string;
  revision?: number;
  extraction_status?: string;
  data?: BillData;
  demand_verification?: {status?: string; reason?: string; source?: string} | null;
}

export interface EnergyDocument {
  /** Present when the file was changed in the editor. */
  edited?: EditedMark;
  id: string;
  label: string;
  filename: string;
  created_at: string;
}

export interface SiteVisit {
  id: string;
  purpose: string;
  status: string;
  selected?: string;
  cancel_reason?: string;
  observations?: string;
  slots: string[];
}

export interface AuditMessage {
  id: string;
  author_id: string;
  author_name?: string;
  role: string;
  created_at: string;
  text: string;
}

export interface InformationRequest {
  id: string;
  status: string;
  reason: string;
  created_at: string;
  months?: Period[];
  responses?: {id: string; created_at: string; actor_name?: string; actor_role?: string; message: string}[];
}

export interface TimelineEvent {
  id?: string;
  created_at: string;
  event: string;
  actor_name?: string;
  actor_role?: string;
  details?: {message?: string; reason?: string; month?: Period; auditor_name?: string};
}

export interface Recommendation {
  kind: string;
  title: string;
  status: string;
  detail: string;
  proposed_contract?: number | null;
  unit?: string;
  estimated_saving_inr?: number | null;
  period?: string;
  evidence?: {detail: string; label: string}[];
}

export interface EnergyReport {
  status: string;
  summary?: {
    confirmed_bills?: number;
    total_kwh?: number | null;
    total_payable?: number | null;
    epi_screening?: number | null;
    applicable_area_m2?: number | null;
    area_basis?: string;
  };
  ai?: {status?: string; message?: string; summary?: string};
  generated_at?: string;
  narrative?: {summary?: string; next_steps?: string[]};
  recommendations?: Recommendation[];
  missing_information?: {detail?: string; message?: string}[];
  assumptions?: {
    demand_headroom_fraction?: number;
    tod_shift_fraction?: number;
    tariff_basis?: string;
    scope?: string;
  };
}

/** What decides whether a person may edit a section of an audit. */
export type AuditRights = Pick<DraftProject, "status" | "auditor_edit" | "draft_authorized" | "shared_access">;

export interface EnergyAudit extends DraftProject {
  id: string;
  name?: string;
  city?: string;
  start?: Period;
  expected?: Period[];
  bills?: EnergyBill[];
  documents?: EnergyDocument[];
  visits?: SiteVisit[];
  messages?: AuditMessage[];
  requests?: InformationRequest[];
  timeline?: TimelineEvent[];
  report?: EnergyReport | null;
  form?: {revision?: number};
  form_progress?: {completed: number; total: number};
  analysis?: {confirmed_bills?: number};
  assignment_history?: AssignmentEntry[];
  workflow_version?: number;
  expert_stage?: string;
  chat_access?: boolean;
  is_demo?: boolean;
  demo_batch_id?: string | null;
}

/** An audit in the workspace list, including invitations that are not accepted yet. */
export interface AuditListItem extends EnergyAudit {
  pending?: boolean;
  level?: string;
  expires?: string;
  version?: number;
  can_delete?: boolean;
}

export interface Auditor {
  id: string;
  name: string;
  qualification?: string;
  credential?: string;
  auditor_status?: string;
  active?: boolean;
  available?: boolean;
  is_demo?: boolean;
  demo_batch_id?: string | null;
  active_assignments?: number;
  max_workload?: number;
}

/** Section permissions of one team member. */
export type SectionRights = Record<string, string>;

export interface AuditTeamModel {
  version: number;
  enabled?: boolean;
  auditor?: boolean;
  sections: {id: string; title: string}[];
  presets: Record<string, SectionRights>;
  team: {id: string; uid?: string; name: string; email?: string; designation?: string}[];
  members: {
    uid: string;
    team_id?: string;
    name?: string;
    level: string;
    accepted?: boolean;
    expires?: string;
    chat?: boolean;
    sections: SectionRights;
  }[];
  history: {
    actor: string;
    action: string;
    at: string;
    enabled?: boolean;
    level?: string;
    names?: string[];
    chat?: boolean;
    sections?: SectionRights;
    before?: {level?: string; sections?: SectionRights; chat?: boolean} | null;
  }[];
}

export interface BillPreview {
  url: string;
  month: Period;
  blob: Blob;
}
