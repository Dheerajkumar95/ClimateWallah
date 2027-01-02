import type {EditedMark} from "@/components/files/editing";
import type {HistoryEntry} from "./collaboration";
import type {Subscription} from "./subscription";

/** Shapes shared by the certification client, reviewer and administrator screens. */

export type ProjectStatus = string;

export interface Person {
  id?: string;
  name: string;
  email?: string;
  phone?: string;
  organization?: string;
}

/** One criterion response. Client, reviewer and final values share a record. */
export interface Answer {
  met?: boolean;
  claimed_points?: number | string | null;
  recommended_points?: number | string | null;
  final_points?: number | string | null;
  notes?: string;
  feedback?: string;
  pathway?: string;
  inputs?: (string | number | boolean | null)[];
  exceptions?: Record<string, string>;
}
export type Answers = Record<string, Answer>;

export interface Decision extends Answer {
  status?: string;
  reply?: string;
  author?: string;
  previous?: Answer | null;
}

export interface Criterion {
  id: string;
  code?: string;
  name: string;
  description?: string;
  mandatory?: boolean;
  max_points: number;
  /** Requested document lines, grouped by certification stage. */
  documents?: Record<string, string[]>;
  guide_id?: string;
  tutorial_url?: string;
}

export interface Category {
  id: string;
  name: string;
  max_points: number;
  criteria: Criterion[];
}

export interface Threshold {
  min: number;
  max: number;
  band: string;
}

export interface CertificationTemplate {
  name?: string;
  under_configuration?: boolean;
  total_max: number;
  categories: Category[];
  thresholds?: Threshold[];
}

export interface Score {
  claimed_total: number;
  total_max: number;
  band?: string;
  categories?: Record<string, number>;
}

export interface EvidenceFile {
  /** Present when the file was changed in the editor. */
  edited?: EditedMark;
  id: string;
  url?: string;
  filename?: string;
  original_name?: string;
  stage?: string;
  document?: string;
  status?: string;
  uploaded_by?: string;
  uploaded_role?: string;
  review?: {comment?: string};
}
export type Evidence = Record<string, EvidenceFile[]>;

export interface OfficialRecord {
  decision?: string;
  band?: string;
  final_total?: number;
  total_max?: number;
  certificate_number?: string;
  issued_date?: string;
  valid_until?: string;
  notes?: string;
  certificate_pdf_url?: string;
  docket_pdf_url?: string;
  review_report_pdf_url?: string;
}

export interface TimelineEntry {
  event: string;
  at: string;
  actor?: string;
  note?: string;
}

export interface AssignmentEntry {
  id: string;
  at: string;
  by?: string;
  action?: string;
  reason?: string;
  previous_name?: string;
  new_name?: string;
  reviewer_id?: string;
  reviewer_name?: string;
  after?: {instructions?: string} | null;
}

export interface ScoreChange {
  criterion: string;
  kind: string;
  actor?: string;
  at: string;
  reason?: string;
}

/** Confirmation collected before work moves to another professional. */
export interface Transfer {
  reason?: string;
  confirmed?: boolean;
}

export interface VerificationDocument {
  id: string;
  document_type: string;
  original_name?: string;
  status?: string;
}

export interface Reviewer {
  id: string;
  name: string;
  email: string;
  specialisation?: string;
  project_types?: string[];
  active?: boolean;
  available?: boolean;
  eligible?: boolean;
  eligibility_reason?: string;
  active_assignments?: number;
  max_workload?: number;
  completed_reviews?: number;
  subscription_state?: Subscription;
  is_demo?: boolean;
  demo_batch_id?: string;
}

/** Preparation work that a client shares with an assigned professional. */
export interface DraftProject {
  id: string;
  name?: string;
  status: string;
  updated_at?: string;
  shared?: boolean;
  shared_access?: Record<string, string>;
  auditor_id?: string | null;
  auditor_edit?: boolean;
  reviewer_id?: string | null;
  assisted?: boolean;
  assignment?: {instructions?: string} | null;
  assignment_version?: number;
  assignee?: {name?: string} | null;
  expert_request?: {note?: string} | null;
  current_category_index?: number;
  completed_categories?: string[];
  template?: Partial<CertificationTemplate>;
  draft_stage?: string;
  draft_reply?: string;
  draft_note?: string;
  draft_professional?: string;
  draft_submit?: boolean;
  draft_authorized?: boolean;
}

export interface ProjectRecord extends DraftProject {
  name: string;
  project_type: string;
  occupancy_type: string;
  certification_type?: string;
  under_configuration?: boolean;
  reviewer_comment?: string;
  official_record?: OfficialRecord | null;
  responses?: Answers;
}

/** An assessment section with its place in the client's sequence. */
export interface AssessmentStep {
  id: string;
  slug: string;
  name: string;
  state: string;
  max_points: number;
  review_keys?: string[];
  required_remaining?: number;
}

export interface ProjectAssessment {
  project: ProjectRecord;
  score: Score;
  sections: AssessmentStep[];
  timeline: TimelineEntry[];
  editable: boolean;
  under_configuration?: boolean;
  complimentary?: boolean;
  evidence_stage?: string;
  /** One or two stages, as chosen when the project was created. */
  evidence_stages?: string[] | null;
  review_payment?: {status?: string; transaction_id?: string} | null;
  reviewer_comment?: string;
  official_record?: OfficialRecord | null;
  decisions?: Record<string, Decision | undefined>;
  missing_evidence?: string[];
}

/** A criterion with the project's own answer, files and review outcome. */
export interface SectionCriterion extends Criterion {
  evidence?: EvidenceFile[];
  response?: Answer;
  decision?: Decision;
  final?: Answer;
  history?: HistoryEntry[];
}

export interface SectionAssessment {
  editable: boolean;
  section_revision?: number;
  section: Omit<Category, "criteria"> & {
    criteria: SectionCriterion[];
  };
  score: Score;
  summary: {name: string; project_type: string; occupancy_type: string; status: string};
  sections: AssessmentStep[];
  evidence_stage?: string;
  /** One or two stages, as chosen when the project was created. */
  evidence_stages?: string[] | null;
  prev_slug?: string | null;
  next_slug?: string | null;
  is_last?: boolean;
}

/** A project as opened by its assigned reviewer. */
export interface ReviewProject extends ProjectRecord {
  client?: Person;
  score?: Score;
  evidence?: Evidence;
  evidence_stage?: string;
  /** One or two stages, as chosen when the project was created. */
  evidence_stages?: string[] | null;
  score_history?: HistoryEntry[];
  decisions?: Record<string, Decision | undefined>;
}

/** Publishes one reviewer decision. Resolves to false when the server refuses it. */
export type PublishDecision = (item: Criterion, action: string, answer: Answer) => Promise<boolean>;

export interface GeoLocation {
  lat: number | null;
  lng: number | null;
  accuracy: number | null;
  source: string;
  captured_at?: string;
}

export interface PostalAddress {
  city: string;
  state: string;
  country: string;
  pincode: string;
}

export interface ReviewMonth {
  month: string;
  count: number;
}

export interface PerformanceReport {
  total?: number;
  active?: number;
  returned?: number;
  completed?: number;
  completion?: number | null;
  finalized?: number;
  rejected?: number;
  months?: ReviewMonth[];
  timed?: number;
  median_hours?: number;
  requests?: number;
  resolved?: number;
  dated?: number;
  on_time?: number;
  overdue?: number;
  compared?: number;
  mean_change?: number;
}

export interface ProfessionalAccount {
  profile?: {
    role?: string;
    name?: string;
    phone?: string;
    public_id?: string;
    complimentary?: boolean;
    requires_subscription?: boolean;
    reviewer_status?: string;
    reviewer_admin_comment?: string;
  };
  subscription?: Subscription;
  plan_quote?: {
    total_paise: number;
    subtotal_paise: number;
    gst_paise: number;
    gst_rate: number;
    plan_days: number;
    limit?: number;
  };
  earning_totals?: {
    pending_paise?: number;
    processing_paise?: number;
    available_paise?: number;
    paid_paise?: number;
    projects_completed?: number;
  };
  earnings?: {
    id: string;
    project_id?: string;
    project_name?: string;
    status: string;
    created_at?: string;
    base_paise: number;
    gst_paise: number;
    gross_paise: number;
  }[];
  documents?: VerificationDocument[];
  portfolio?: PerformanceReport;
  limits_enabled?: boolean;
  usage?: number;
  limit?: number;
  period?: string;
  payout_profile?: {
    account_holder_name?: string;
    ifsc?: string;
    gstin?: string;
    gst_registered?: boolean;
    updated_at?: string;
    bank_last4?: string;
    upi_masked?: string;
    verified?: boolean;
  };
  payouts?: {
    id: string;
    utr?: string;
    status?: string;
    amount_paise: number;
    paid_at?: string;
    created_at?: string;
  }[];
}

export interface Notice {
  id: string;
  title: string;
  message: string;
}

/** Automatic evidence checks and possible improvements for a project. */
export interface ReadinessReport {
  points: number;
  gaps: string[];
  missing: string[];
  options: {id: string; label: string; gain: number}[];
  files: {id: string; code: string; file: string; status: string; flags: string[]}[];
  stage?: string;
  evidence_stages?: string[];
}

export interface PassportSubmission {
  revision: number;
  claimed: number;
  at: string;
  changed: string[];
}

export interface CertificationRecord {
  name: string;
  city?: string;
  system?: string;
  rating_version?: string;
  occupancy?: string;
  claimed: number;
  maximum: number;
  internal?: {band?: string; points?: number} | null;
  authority?: {level?: string; number?: string} | null;
  submissions: PassportSubmission[];
  categories: {name: string; claimed: number; maximum: number; final?: number | null}[];
}

export interface AwardFiling {
  revision: number;
  status: string;
  reference?: string;
  next: string[];
  events: {status: string; occurred: string; actor?: string; note?: string}[];
}

export interface AwardRecord {
  eligible: boolean;
  award: {id?: string; verified?: boolean; level?: string; number?: string; delivery?: string};
  filing: AwardFiling;
}
