import type {ReactNode} from "react";
import type {Answers, AssignmentEntry, CertificationTemplate, OfficialRecord, Person, Reviewer, Score, ScoreChange, TimelineEntry, VerificationDocument} from "./portal";
import type {HomeContent} from "./site";
import type {Preferences} from "@/workspace/DashboardPreferences";

export type SelectOption = string | {value: string; label: string};

export interface AdminField {
  name: string;
  label: string;
  type?: "text" | "textarea" | "html" | "number" | "image" | "document" | "switch" | "select" | "tags";
  help?: string;
  placeholder?: string;
  rows?: number;
  options?: SelectOption[];
  full?: boolean;
}

/** A content record edited through a generic form. Its own field list says which other keys it has. */
export interface AdminRecord {
  id: string;
  title?: string;
  name?: string;
  status?: string;
  active?: boolean;
  featured?: boolean;
  [field: string]: unknown;
}

export interface AdminColumn {
  key: string;
  label: string;
  render?: (item: AdminRecord) => ReactNode;
}

interface Contact {
  id: string;
  name: string;
  email: string;
  phone?: string;
  company?: string;
  message?: string;
  status: string;
  admin_note?: string;
  created_at?: string;
}

export interface Lead extends Contact {
  source?: string;
  interested_service?: string;
  follow_up_date?: string;
}

export interface Booking extends Contact {
  service?: string;
  project_type?: string;
  project_location?: string;
  preferred_date?: string;
  preferred_time?: string;
  meeting_mode?: string;
}

export interface Enquiry extends Contact {
  subject?: string;
  service_of_interest?: string;
  source_page?: string;
}

export interface StoredFile {
  id: string;
  url: string;
  original_name?: string;
}

export interface CapabilityFile {
  url?: string;
  original_name?: string;
  size?: number;
  updated_at?: string;
}

export interface AdminLegalPage {
  slug: string;
  title: string;
  content?: string;
}

export interface HomeForm extends HomeContent {
  hero_title?: string;
  hero_image?: string;
  hero_overlay_opacity?: number;
  cta_primary_text?: string;
  cta_primary_link?: string;
  cta_secondary_text?: string;
  cta_secondary_link?: string;
}

export type PermissionLevel = "view" | "manage";

export interface AdminAccount {
  id?: string;
  name: string;
  email: string;
  password?: string;
  active: boolean;
  permissions: Record<string, PermissionLevel>;
  blocked_actions?: string[];
}

export interface AdminAccess {
  modules: string[];
  accounts: AdminAccount[];
  /** Action name to the module that owns it. */
  actions?: Record<string, string>;
}

export interface GrantChange {
  at: string;
  by: string;
  active: boolean;
  permissions?: Record<string, PermissionLevel>;
  blocked_actions?: string[];
}

export interface AISettingsView {
  model: string;
  enabled: boolean;
  configured?: boolean;
  has_key?: boolean;
  key_source?: string;
  updated_at?: string;
  credential_error?: boolean;
}

/** Certification project as listed and opened by an administrator. */
export interface AdminProject {
  id: string;
  name: string;
  status: string;
  project_type: string;
  certification_type?: string;
  occupancy_type?: string;
  under_configuration?: boolean;
  claimed_total?: number;
  total_max?: number;
  created_at?: string;
  updated_at?: string;
  client?: Person;
  reviewer?: Person | null;
  reviewer_id?: string | null;
  expert_requested?: boolean;
  draft_stage?: string;
  draft_authorized?: boolean;
  is_demo?: boolean;
  demo_batch_id?: string;
}

export interface AdminProjectDetail extends AdminProject {
  assignment_version?: number;
  assignment?: {due_date?: string; priority?: string; instructions?: string} | null;
  assignment_history?: AssignmentEntry[];
  expert_request?: {note?: string} | null;
  building_info?: Record<string, unknown>;
  location?: Record<string, unknown>;
  template?: CertificationTemplate;
  claimed_score?: Score;
  recommended_score?: Score;
  responses?: Answers;
  reviewer_recommendations?: Answers;
  final_responses?: Answers;
  score_history?: ScoreChange[];
  official_record?: OfficialRecord | null;
  timeline?: TimelineEntry[];
}

export interface PortalClient extends Person {
  id: string;
  city?: string;
  email_verified?: boolean;
  project_count?: number;
  created_at?: string;
  projects?: AdminProject[];
}

export interface ReviewerDetail extends ReviewerApplication {
  created_at?: string;
  projects?: AdminProject[];
}

export interface ReviewerApplication extends Reviewer {
  public_id?: string;
  phone?: string;
  city?: string;
  organization?: string;
  experience_years?: number;
  rating_systems?: string[];
  documents?: VerificationDocument[];
  reviewer_status?: string;
  reviewer_admin_comment?: string;
}

export interface NewReviewer {
  name: string;
  email: string;
  password: string;
  specialisation: string;
  project_types: string[];
  max_workload: number | string;
}

export interface CertificateForm {
  number: string;
  issued_date: string;
  valid_until: string;
  notes: string;
}

export interface AssignmentForm {
  due_date: string;
  priority: string;
  instructions: string;
}

/** Points for an owner occupied and a tenant occupied building. */
export interface PointLimits {
  owner?: number;
  tenant?: number;
}

export interface ChecklistItem {
  id: string;
  code: string;
  name: string;
  description?: string;
  mandatory?: boolean;
  max_owner?: number;
  max_tenant?: number;
  evidence_required?: boolean;
  active?: boolean;
  order?: number;
  guide_id?: string;
  tutorial_url?: string;
  documents?: Record<string, string[]>;
}

export interface ChecklistCategory {
  id: string;
  name: string;
  order?: number;
  active?: boolean;
  max_points?: PointLimits;
  criteria: ChecklistItem[];
}

export interface ChecklistTemplate {
  name?: string;
  version?: string;
  total_max?: PointLimits;
  categories?: ChecklistCategory[];
}

export interface PaymentSettingsView {
  mode: string;
  can_manage?: boolean;
  revision?: number;
  razorpay_enabled?: boolean;
  key_id_masked?: string;
  key_secret_masked?: string;
  webhook_secret_masked?: string;
}

export interface AreaTier {
  id: string;
  label: string;
  max_sqft: number | string;
  base_paise: number;
  expert_paise?: number;
}

export type ProfessionalRole = "reviewer" | "auditor";
export type PlanField = "monthly_plan_paise" | "plan_days" | "monthly_limit";
export type PlanKey = `${ProfessionalRole}_${PlanField}`;

export interface BillingSettings extends Record<PlanKey, number> {
  can_price?: boolean;
  can_payout?: boolean;
  gst_rate: number | string;
  reviewer_project_earning_paise: number;
  auditor_project_earning_paise?: number;
  energy_standard_paise: number;
  energy_expert_paise: number;
  area_tiers: AreaTier[];
}

export interface Earning {
  id: string;
  status: string;
  kind?: string;
  project_id?: string;
  project_name?: string;
  reviewer_id: string;
  reviewer?: Person;
  approved_at?: string;
  created_at?: string;
  base_paise: number;
  gross_paise: number;
  gst_rate: number;
}

export interface EarningGroup {
  reviewer_id: string;
  reviewer?: Person;
  month: string;
  items: Earning[];
  amount: number;
}

export interface Payout {
  id: string;
  reviewer_id: string;
  reviewer?: Person;
  provider: string;
  amount_paise: number;
  status: string;
  transaction_id?: string;
  utr?: string;
  razorpay_payout_id?: string;
  created_at?: string;
}

export interface AuditEntry {
  id: string;
  created_at?: string;
  action?: string;
  entity_type?: string;
  entity_id?: string;
  actor_id?: string;
  actor_email?: string;
  summary?: string;
}

export interface CertificationCounts {
  clients?: number;
  reviewers?: number;
  projects?: number;
  unassigned?: number;
  under_review?: number;
  changes_requested?: number;
  awaiting_admin?: number;
  certified?: number;
  pending_reviewer_applications?: number;
  expired_reviewer_plans?: number;
  approved_earnings_paise?: number;
}

export interface CertificationAnalytics {
  completion_rate?: number;
  average_turnaround_days?: number;
  total_revenue_paise?: number;
  paid_transactions?: number;
  monthly_revenue?: {month?: string; revenue_paise?: number}[];
}

export interface CertificationTypeRecord {
  id?: string;
  code: string;
  name: string;
  full_name?: string;
  description?: string;
  accent?: string;
  active: boolean;
  coming_soon?: boolean;
  price_multiplier: number | string;
  display_order: number | string;
}

export type WebsiteTotal =
  "total_leads" | "new_leads" | "total_bookings" | "new_bookings" | "total_enquiries" | "new_enquiries" |
  "assessment_completions" | "certification_completions" | "follow_up_leads" | "total_projects" |
  "published_projects" | "total_services" | "total_industries" | "total_team" | "total_blogs" |
  "draft_blogs" | "resource_downloads";
export interface WebsiteTotals extends Partial<Record<WebsiteTotal, number>> {
  preferences?: Preferences | null;
  recent_enquiries?: Enquiry[];
}

export interface EarningBalance {
  _id: {kind: string; status: string};
  amount: number;
}

export interface ReportGroup {
  _id: {service: string; state: string; role?: string};
  gross: number;
  refund: number;
  count: number;
}

export interface Transaction {
  id: string;
  name?: string;
  public_id?: string;
  owner_id?: string;
  reference?: string;
  created_at: string;
  service: string;
  plan?: string;
  invoice_number?: string;
  provider?: string;
  state: string;
  amount_paise: number;
  refunded_paise: number;
}

export interface BillingReport {
  groups: ReportGroup[];
  rows: Transaction[];
  total: number;
  page_size: number;
  can_export?: boolean;
}

export interface AssessmentSubmission extends Omit<Contact, "status"> {
  overall_score: number;
  band?: string;
  category_scores?: Record<string, number>;
  gaps?: string[];
}

export interface CertificationSubmission extends Omit<Contact, "status"> {
  building_type?: string;
  location?: string;
  construction_type?: string;
  desired_outcome?: string;
  suggestions?: {framework: string; why?: string}[];
}

export type OverviewKey = "total" | "active" | "pending" | "completed" | "client" | "reviewer" | "auditor" | "revenue";
/** Two equal periods per metric, previous first. A delegated administrator receives a subset. */
export type Series = Partial<Record<OverviewKey, number[]>>;

export interface OverviewRecord {
  id: string;
  module: string;
  name: string;
  status: string;
  created_at?: string;
  updated_at?: string;
}

export interface OverviewReport {
  days: string[];
  series: Series;
  cards: OverviewKey[];
  updated: string;
  queue: OverviewRecord[];
  recent: OverviewRecord[];
}
