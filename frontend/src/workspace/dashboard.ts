import type {Month} from "./ConsumptionChart";
import type {Preferences} from "./DashboardPreferences";

export interface WorkItem {
  id:string; name:string; status:string; href?:string; city?:string; created_at?:string;
  project_type?:string; certification_type?:string; start?:string;
  confirmed_bills?:number; expected_bills?:number; month_status?:{month:string;status:string}[];
}
export type Audit = WorkItem & {confirmed_bills:number;expected_bills:number};
export interface Visit {
  id:string; status:string; purpose?:string; audit_name:string; selected?:string; slots?:string[]; href?:string;
}
export interface Dashboard {
  stats:{
    active_audits:number; completed_audits:number; audits:number; projects:number; buildings:number;
    active_projects:number; completed_projects:number; pending_review_projects?:number;
    professional_reports:number; reviewed_projects?:number; upcoming_visits:number;
    total_kwh:number|null; expected_bills:number; confirmed_bills:number;
    missing_bills:number; review_pending_bills:number;
  };
  projects:WorkItem[]; audits:Audit[]; visits:Visit[]; monthly:Month[];
  actions:{id:string;status:string;title:string;audit_name:string;deadline?:string;href?:string;priority?:string}[];
  activity:{id:string;title:string;message:string;read:boolean;href?:string;created_at:string}[];
  buildings:{id:string;name:string;city?:string;kind?:string;area?:number}[];
  preferences?:Preferences; period_label:string; available_years?:number[];
  quality?:{demo_records_included?:boolean;note?:string;duplicate_bills_excluded:number};
}
