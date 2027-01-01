import React from "react";
import { Route } from "react-router-dom";
import {kycOn} from "@/kyc/kyc";

const AdminShell = React.lazy(() => import("@/admin/AdminShell"));
const Login = React.lazy(() => import("@/admin/pages/Login"));
const PartnersAdmin = React.lazy(() => import("@/admin/pages/ContentAdmins").then((m) => ({ default: m.PartnersAdmin })));
const EventsAdmin = React.lazy(() => import("@/admin/pages/ContentAdmins").then((m) => ({ default: m.EventsAdmin })));
const CertificationRulesAdmin = React.lazy(() => import("@/admin/pages/ContentAdmins").then((m) => ({ default: m.CertificationRulesAdmin })));
const AssessmentQuestionsAdmin = React.lazy(() => import("@/admin/pages/ContentAdmins").then((m) => ({ default: m.AssessmentQuestionsAdmin })));
const AssessmentResults = React.lazy(() => import("@/admin/pages/Results").then((m) => ({ default: m.AssessmentResults })));
const CertificationResults = React.lazy(() => import("@/admin/pages/Results").then((m) => ({ default: m.CertificationResults })));
const ProfilePage = React.lazy(() => import("@/workspace/ProfilePage"));
const AISettings = React.lazy(() => import("@/admin/pages/AISettings"));
const EnergyWorkspace = React.lazy(() => import("@/energy/EnergyWorkspace"));
const Dashboard = React.lazy(() => import("@/admin/pages/Dashboard"));
const Homepage = React.lazy(() => import("@/admin/pages/Homepage"));
const AboutAdmin = React.lazy(() => import("@/admin/pages/AboutAdmin"));
const ServicesAdmin = React.lazy(() => import("@/admin/pages/ServicesAdmin"));
const ProjectsAdmin = React.lazy(() => import("@/admin/pages/ProjectsAdmin"));
const TeamAdmin = React.lazy(() => import("@/admin/pages/TeamAdmin"));
const BlogAdmin = React.lazy(() => import("@/admin/pages/BlogAdmin"));
const Enquiries = React.lazy(() => import("@/admin/pages/Enquiries"));
const Media = React.lazy(() => import("@/admin/pages/Media"));
const CapabilityAdmin = React.lazy(() => import("@/admin/pages/CapabilityAdmin"));
const Settings = React.lazy(() => import("@/admin/pages/Settings"));
const Seo = React.lazy(() => import("@/admin/pages/Seo"));
const LegalAdmin = React.lazy(() => import("@/admin/pages/LegalAdmin"));
const ChangePassword = React.lazy(() => import("@/admin/pages/ChangePassword"));
const IndustriesAdmin = React.lazy(() => import("@/admin/pages/IndustriesAdmin"));
const MethodologyAdmin = React.lazy(() => import("@/admin/pages/MethodologyAdmin"));
const ResourcesAdmin = React.lazy(() => import("@/admin/pages/ResourcesAdmin"));
const Leads = React.lazy(() => import("@/admin/pages/Leads"));
const Bookings = React.lazy(() => import("@/admin/pages/Bookings"));
const PortalProjects = React.lazy(() => import("@/admin/pages/certification/PortalProjects"));
const PortalClients = React.lazy(() => import("@/admin/pages/certification/PortalClients"));
const PortalReviewers = React.lazy(() => import("@/admin/pages/certification/PortalReviewers"));
const WorkspaceSwitcher = React.lazy(() => import("@/admin/pages/WorkspaceSwitcher"));
const CertDashboard = React.lazy(() => import("@/admin/pages/CertDashboard"));
const Access = React.lazy(() => import("@/admin/pages/Access"));
const ChecklistBuilder = React.lazy(() => import("@/admin/pages/ChecklistBuilder"));
const CertificationTypes = React.lazy(() => import("@/admin/pages/CertificationTypes"));
const ReviewerApplications = React.lazy(() => import("@/admin/pages/ReviewerApplications"));
const BillingPayouts = React.lazy(() => import("@/admin/pages/BillingPayouts"));
const Verifications = React.lazy(() => import("@/kyc/admin/Verifications"));
const Verification = React.lazy(() => import("@/kyc/admin/Verification"));
const AuditLogs = React.lazy(() => import("@/admin/pages/AuditLogs"));

export const adminRoutes = <>
  <Route path="/admin/login" element={<Login />} />
  <Route
    path="/admin"
    element={<AdminShell />}
  >
    <Route index element={<WorkspaceSwitcher />} />
    <Route path="certification/access" element={<Access />} />
    <Route path="dashboard" element={<Dashboard />} />
    <Route path="homepage" element={<Homepage />} />
    <Route path="about" element={<AboutAdmin />} />
    <Route path="services" element={<ServicesAdmin />} />
    <Route path="projects" element={<ProjectsAdmin />} />
    <Route path="team" element={<TeamAdmin />} />
    <Route path="industries" element={<IndustriesAdmin />} />
    <Route path="methodology" element={<MethodologyAdmin />} />
    <Route
      path="certification-rules"
      element={<CertificationRulesAdmin />}
    />
    <Route
      path="assessment-questions"
      element={<AssessmentQuestionsAdmin />}
    />
    <Route
      path="assessment-results"
      element={<AssessmentResults />}
    />
    <Route
      path="certification-results"
      element={<CertificationResults />}
    />
    <Route path="certification" element={<CertDashboard />} />
    <Route path="energy" element={<EnergyWorkspace role="admin" />} />
    <Route path="ai-settings" element={<AISettings />} />
    <Route
      path="certification/projects"
      element={<PortalProjects />}
    />
    <Route
      path="certification/clients"
      element={<PortalClients />}
    />
    <Route
      path="certification/reviewers"
      element={<PortalReviewers />}
    />
    <Route
      path="certification/checklists"
      element={<ChecklistBuilder />}
    />
    <Route path="certification/types" element={<CertificationTypes />} />
    <Route path="certification/reviewer-applications" element={<ReviewerApplications />} />
    {kycOn && <Route path="certification/verifications" element={<Verifications />} />}
    {kycOn && <Route path="certification/verifications/:id" element={<Verification />} />}
    <Route path="certification/billing" element={<BillingPayouts />} />
    <Route path="certification/audit" element={<AuditLogs />} />
    <Route path="resources" element={<ResourcesAdmin />} />
    <Route path="partners" element={<PartnersAdmin />} />
    <Route path="events" element={<EventsAdmin />} />
    <Route path="bookings" element={<Bookings />} />
    <Route path="leads" element={<Leads />} />
    <Route path="blog" element={<BlogAdmin />} />
    <Route path="enquiries" element={<Enquiries />} />
    <Route path="media" element={<Media />} />
    <Route path="capability" element={<CapabilityAdmin />} />
    <Route path="settings" element={<Settings />} />
    <Route path="seo" element={<Seo />} />
    <Route path="legal" element={<LegalAdmin />} />
    <Route path="change-password" element={<ChangePassword />} />
    <Route path="profile" element={<ProfilePage />} />
  </Route>
</>;
