import {api} from "./api";

export interface Project {
  id:string; name:string; status:string; city?:string; certification_type?:string;
  reporting_year?:number; created_at?:string; built_up_area?:number; built_up_unit?:string;
  site_area?:number; under_configuration?:boolean; claimed_total:number; total_max:number;
  project_type?:string; occupancy_type?:string; expert_requested?:boolean; draft_stage?:string; band:string;
  client?:{name:string;organization?:string};
}
export interface ReviewerAccount {
  profile?:{reviewer_status?:string;requires_subscription?:boolean};
  subscription?:{active:boolean;status:string};
}
export interface Certification {
  code:string; name:string; full_name:string; description?:string; accent?:string;
  coming_soon?:boolean; configured_project_types?:unknown[];
}
export interface Invoice {
  id:string; invoice_number:string; kind:string; amount_paise:number; provider:string;
  service_label?:string; transaction_id?:string; paid_at:string;
}
export interface Payment {
  id:string; quote?:{label:string}; amount_paise:number; created_at?:string;
  provider_order_id?:string; status:"created"|"failed"|"applying"|"apply_failed";
}
interface WorkspaceResponses {
  "/client/projects":Project[];
  "/reviewer/assignments":Project[];
  "/reviewer/account":ReviewerAccount;
  "/public/certification-types":Certification[];
  "/client/payment-history":Payment[];
  "/client/invoices":Invoice[];
  "/reviewer/invoices":Invoice[];
}
export function read<Path extends keyof WorkspaceResponses>(path:Path) {
  return api.get<WorkspaceResponses[Path]>(path);
}
