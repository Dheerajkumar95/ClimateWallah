// Shapes of the published website content returned by /api/public. Optional fields may be missing in older records.
export interface SiteSettings {
  short_name?: string;
  primary_phone?: string;
  secondary_phone?: string;
  primary_email?: string;
  secondary_email?: string;
  corporate_address?: string;
  registered_address?: string;
  business_hours?: string;
  google_maps_url?: string;
  linkedin_url?: string;
  facebook_url?: string;
  instagram_url?: string;
  youtube_url?: string;
  footer_text?: string;
  copyright_text?: string;
  cin?: string;
}

export interface SeoSettings {
  default_title?: string;
  default_description?: string;
  og_image?: string;
}

interface PageSeo {
  seo_title?: string;
  seo_description?: string;
}

export interface Service extends PageSeo {
  id: string;
  slug: string;
  title: string;
  icon?: string;
  image?: string;
  short_description?: string;
  full_description?: string;
  client_problem?: string;
  methodology?: string;
  faq_html?: string;
  benefits?: string[];
  features?: string[];
  standards?: string[];
  applicable_industries?: string[];
}

export interface CaseStudy extends PageSeo {
  id: string;
  slug: string;
  title: string;
  category?: string;
  location?: string;
  certification?: string;
  capacity?: string;
  completion_date?: string;
  cover_image?: string;
  short_description?: string;
  full_description?: string;
  gallery?: string[];
}

export interface BlogPost extends PageSeo {
  id: string;
  slug: string;
  title: string;
  category?: string;
  author?: string;
  excerpt?: string;
  content?: string;
  cover_image?: string;
}

export interface TeamMember {
  id: string;
  name: string;
  designation?: string;
  credentials?: string;
  biography?: string;
  profile_image?: string;
  linkedin_url?: string;
}

export interface MethodologyStep {
  id: string;
  title: string;
  description?: string;
  icon?: string;
}

export interface AboutContent {
  heading?: string;
  motto?: string;
  intro?: string;
  image?: string;
  mission?: string;
  commitment?: string;
  approach?: string;
  cin?: string;
  values?: string[];
  credentials?: string[];
  collaborations?: string[];
}

export interface CredentialLogo {
  name: string;
  image: string;
}

export interface HomeContent {
  hero_subtitle?: string;
  intro_heading?: string;
  intro_text?: string;
  mission?: string;
  contact_cta_heading?: string;
  contact_cta_text?: string;
  stats?: {value: string; label: string}[];
  values?: string[];
  why_choose?: {title: string; text: string}[];
  sections?: Record<string, boolean | undefined>;
}

export interface HomePage {
  home?: HomeContent;
  services?: Service[];
  projects?: CaseStudy[];
  team?: TeamMember[];
  blogs?: BlogPost[];
  credentials?: string[];
  credential_logos?: CredentialLogo[];
}

export interface Industry extends PageSeo {
  id: string;
  slug: string;
  title: string;
  intro?: string;
  image?: string;
  challenges?: string[];
  solutions?: string[];
}

export interface SiteEvent {
  id?: string;
  title: string;
  description?: string;
  image?: string;
  event_date?: string;
  location?: string;
  register_url?: string;
  link?: string;
}

export interface SiteResource {
  id: string;
  title: string;
  category?: string;
  thumbnail?: string;
  short_description?: string;
}

export interface LegalPage {
  title: string;
  content?: string;
}

export interface CategorizedList<Item> {
  items: Item[];
  categories: string[];
}

export interface AssessmentQuestion {
  id: string;
  category: string;
  text: string;
  options: {label: string}[];
}

export interface AssessmentResult {
  overall_score: number;
  band: string;
  disclaimer: string;
  category_scores: Record<string, number>;
  gaps?: string[];
  recommendations?: string[];
  suggested_services?: string[];
}

export interface FinderResult {
  disclaimer: string;
  suggestions: {framework: string; why: string; reasons?: string[]}[];
  next_steps: string[];
}

export interface EmissionScope {
  id: string;
  name: string;
  description: string;
  activities: {id: string; name: string; unit: string; factor: number}[];
}

export interface EmissionResult {
  total_t: number;
  total_kg: number;
  source: string;
  scopes: {
    id: string;
    name: string;
    total_t: number;
    total_kg: number;
    items: {id: string; name: string; unit: string; quantity: number; emissions_kg: number}[];
  }[];
}
