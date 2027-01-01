/**
 * Verification of reviewers and auditors. It needs the Java services and stays hidden until a build switches it on,
 * so the pages of the FastAPI application do not change.
 */
export const kycOn = process.env.REACT_APP_PROFESSIONAL_KYC === "true";

export type Professional = "reviewer" | "auditor";
export type KycStatus = "draft" | "under_review" | "changes_requested" | "approved" | "rejected";

export interface KycField {
  id: string;
  label: string;
  help?: string;
  kind: "document" | "text";
  roles: Professional[];
  required: boolean;
  active: boolean;
  /** Ask for a certificate number and an expiry date. */
  details: boolean;
  system: boolean;
}

export interface KycDocument {
  id: string;
  document_type: string;
  label: string;
  original_name: string;
  size?: number;
  uploaded_at?: string;
  mark?: "ok" | "redo" | "";
  note?: string;
  identity_type?: string;
  identity_label?: string;
  number_last4?: string;
  number?: string;
  expires_on?: string;
}

export interface KycBank {
  account_holder_name?: string;
  bank_last4?: string | null;
  ifsc?: string | null;
  upi_masked?: string | null;
  pan_last4?: string | null;
  updated_at?: string;
}

export const DETAIL_KEYS = ["legal_name", "date_of_birth", "gender", "citizenship", "phone", "alternate_phone",
  "address_line1", "address_line2", "city", "state", "postal_code", "country"] as const;
export type KycDetails = Partial<Record<typeof DETAIL_KEYS[number], string>>;

export interface HistoryEntry {at: string; action: string; comment?: string; by?: string}

export interface KycForm {
  role: Professional;
  status: KycStatus;
  details: KycDetails;
  answers: Record<string, string>;
  comment?: string;
  submitted_at?: string;
  decided_at?: string;
  fields: KycField[];
  documents: KycDocument[];
  bank: KycBank;
  /** True while codes by SMS are switched on. */
  phone_check: boolean;
  phone_verified: boolean;
  missing: string[];
  history: HistoryEntry[];
}

export interface Person {id?: string; name?: string; email?: string; public_id?: string; role?: Professional}
export interface KycRow extends Person {status: KycStatus; submitted_at: string; decided_at?: string; account_status?: string}
export interface RoleStep {from: Professional; to: Professional; at: string; old_id?: string; new_id?: string}
export interface KycReport extends KycRow {
  details: KycDetails;
  answers: Record<string, string>;
  comment?: string;
  consents?: {at?: string};
  fields: KycField[];
  documents: KycDocument[];
  bank: KycBank;
  phone_verified: boolean;
  hints: string[];
  similar: {text: string; account: Person}[];
  history: HistoryEntry[];
  role_history: RoleStep[];
  role_change?: {id: string; status: string} | null;
}
export interface FullBank {account_holder_name?: string; account_number?: string; ifsc?: string; upi_id?: string; pan?: string}

export type RoleStatus = "draft" | "requested" | "checked" | "changes_requested" | "approved" | "rejected" | "completed" | "withdrawn";
export interface RoleDetails {
  qualification?: string;
  credential?: string;
  specialization?: string;
  experience_years?: number;
  specialisation?: string;
  rating_systems?: string[];
  project_types?: string[];
}
export interface RoleFile {id: string; original_name: string; size?: number}
export interface RoleRequest {
  id: string;
  from: Professional;
  to: Professional;
  status: RoleStatus;
  reason: string;
  details: RoleDetails;
  comment?: string;
  files: RoleFile[];
  agreement_text: string;
  agreement?: {text: string; at: string};
  created_at: string;
  submitted_at?: string;
  completed_at?: string;
  history: HistoryEntry[];
  version: number;
}
export interface RoleState {
  role: Professional;
  target: Professional;
  public_id?: string;
  active_work: number;
  known: RoleDetails;
  request: RoleRequest | null;
  past: RoleRequest[];
}
export interface RoleRow {id: string; from: Professional; to: Professional; status: RoleStatus; submitted_at: string; person: Person}
export interface RoleReport extends RoleRequest {
  person: Person & {account_status?: string; role_history?: RoleStep[]};
  current: RoleDetails;
  recommendation?: {approve: boolean; comment: string};
  kyc_status?: KycStatus | null;
  active_work: number;
  can_decide: boolean;
}

export interface SmsView {
  enabled: boolean;
  provider?: string | null;
  providers: {id: string; label: string; settings: {key: string; label: string; secret: boolean; saved: boolean; value?: string | null}[]}[];
  updated_at?: string;
}

export const ROLE_NAMES: Record<Professional, string> = {reviewer: "Reviewer", auditor: "Auditor"};
export const GENDERS: Record<string, string> = {female: "Female", male: "Male", other: "Other", undisclosed: "Prefer not to say"};
export const IDENTITIES: Record<string, string> = {aadhaar: "Aadhaar (first 8 digits hidden)", passport: "Passport", driving_licence: "Driving licence", voter_id: "Voter ID"};
export const DETAIL_LABELS: Record<typeof DETAIL_KEYS[number], string> = {
  legal_name: "Full name as on your ID", date_of_birth: "Date of birth", gender: "Gender", citizenship: "Citizenship",
  phone: "Mobile number", alternate_phone: "Alternate mobile number", address_line1: "House, street and area", address_line2: "Landmark",
  city: "City", state: "State", postal_code: "PIN or postal code", country: "Country",
};
export const STATUS: Record<string, string> = {
  draft: "Not sent", under_review: "Under review", changes_requested: "Changes requested", approved: "Approved", rejected: "Rejected",
  requested: "Waiting for a check", checked: "Waiting for the Super Admin", completed: "Completed", withdrawn: "Withdrawn",
  submitted: "Sent", role_changed: "Role changed", agreed: "Agreed by the applicant", pending: "Pending", pending_documents: "Documents pending",
  pending_review: "Under review", suspended: "Suspended",
};
export const named = (status?: string) => STATUS[status || ""] || (status || "—").replace(/_/g, " ");

export const day = (value?: string) => value ? new Date(value).toLocaleDateString("en-IN", {day: "numeric", month: "short", year: "numeric"}) : "—";
export const moment = (value?: string) => value ? new Date(value).toLocaleString("en-IN", {dateStyle: "medium", timeStyle: "short"}) : "—";

/** Only the last four digits are known, the others are shown as X. */
export const identityNumber = (paper: KycDocument) => paper.identity_type === "aadhaar" ? `XXXX XXXX ${paper.number_last4}` : `ends with ${paper.number_last4}`;

const D = [[0, 1, 2, 3, 4, 5, 6, 7, 8, 9], [1, 2, 3, 4, 0, 6, 7, 8, 9, 5], [2, 3, 4, 0, 1, 7, 8, 9, 5, 6], [3, 4, 0, 1, 2, 8, 9, 5, 6, 7], [4, 0, 1, 2, 3, 9, 5, 6, 7, 8],
  [5, 9, 8, 7, 6, 0, 4, 3, 2, 1], [6, 5, 9, 8, 7, 1, 0, 4, 3, 2], [7, 6, 5, 9, 8, 2, 1, 0, 4, 3], [8, 7, 6, 5, 9, 3, 2, 1, 0, 4], [9, 8, 7, 6, 5, 4, 3, 2, 1, 0]];
const P = [[0, 1, 2, 3, 4, 5, 6, 7, 8, 9], [1, 5, 7, 6, 2, 8, 3, 0, 9, 4], [5, 8, 0, 3, 7, 9, 6, 1, 4, 2], [8, 9, 1, 6, 0, 4, 3, 5, 2, 7],
  [9, 4, 5, 3, 1, 2, 6, 8, 7, 0], [4, 2, 8, 6, 5, 7, 3, 9, 0, 1], [2, 7, 9, 3, 8, 0, 6, 4, 1, 5], [7, 0, 4, 6, 9, 1, 3, 2, 5, 8]];

/** The last digit of an Aadhaar number checks the others, so a typing mistake is found without asking anyone. */
export function validAadhaar(value: string) {
  const digits = value.replace(/\D/g, "");
  if (!/^[2-9]\d{11}$/.test(digits)) return false;
  return [...digits].reverse().reduce((sum, digit, i) => D[sum]![P[i % 8]![Number(digit)]!]!, 0) === 0;
}
export const spaced = (value: string) => value.replace(/\D/g, "").slice(0, 12).replace(/(\d{4})(?=\d)/g, "$1 ");

/** The certification cards have no fixed name. Everything else has its own place on the page. */
export const PLACES = {
  identity: ["photo", "identity"],
  money: ["pan", "bank_proof"],
  study: ["class_10", "class_12", "graduation", "experience"],
};
export const placed = new Set<string>(Object.values(PLACES).flat());
