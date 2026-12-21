import {Shared} from "@/portal/pages/Room";
import "@/App.css";
import "@/enterprise.css";
import "@/theme/studio.css";
import { AuditorApply, VerifyEnergyReview } from "@/energy/AuditorOnboarding";
import React from "react";
import SoftwareTheme from "@/theme/SoftwareTheme";
import { BrowserRouter, Routes, Route } from "react-router-dom";
import { Toaster } from "sonner";

import { AuthProvider } from "@/context/AuthContext";
import { SettingsProvider } from "@/context/SettingsContext";

import { PublicLayout } from "@/components/site/PublicLayout";
import Home from "@/pages/Home";
import { FloatingActions } from "@/components/site/FloatingActions";

import { ProtectedRoute } from "@/admin/components/ProtectedRoute";
import { AdminLayout } from "@/admin/layouts/AdminLayout";
import Login from "@/admin/pages/Login";
import {
  PartnersAdmin,
  EventsAdmin,
  CertificationRulesAdmin,
  AssessmentQuestionsAdmin,
} from "@/admin/pages/ContentAdmins";
import { AssessmentResults, CertificationResults } from "@/admin/pages/Results";
import { Navigate } from "react-router-dom";

import { PortalAuthProvider } from "@/portal/PortalAuthContext";
import { PortalProtectedRoute } from "@/portal/PortalProtectedRoute";
import { PortalLayout } from "@/portal/PortalLayout";
import PortalLogin from "@/portal/pages/PortalLogin";
import WorkspaceDashboard from "@/workspace/WorkspaceDashboard";
import ProfilePage from "@/workspace/ProfilePage";

const AISettings = React.lazy(() => import("@/admin/pages/AISettings"));
const EnergyWorkspace = React.lazy(() => import("@/energy/EnergyWorkspace"));
const About = React.lazy(() => import("@/pages/About"));
const Services = React.lazy(() => import("@/pages/Services"));
const ServiceDetail = React.lazy(() => import("@/pages/ServiceDetail"));
const Projects = React.lazy(() => import("@/pages/Projects"));
const ProjectDetail = React.lazy(() => import("@/pages/ProjectDetail"));
const Team = React.lazy(() => import("@/pages/Team"));
const Blog = React.lazy(() => import("@/pages/Blog"));
const BlogDetail = React.lazy(() => import("@/pages/BlogDetail"));
const Contact = React.lazy(() => import("@/pages/Contact"));
const Legal = React.lazy(() => import("@/pages/Legal"));
const Capability = React.lazy(() => import("@/pages/Capability"));
const Book = React.lazy(() => import("@/pages/Book"));
const CertificationFinder = React.lazy(() => import("@/pages/CertificationFinder"));
const Assessment = React.lazy(() => import("@/pages/Assessment"));
const Industries = React.lazy(() => import("@/pages/Industries"));
const IndustryDetail = React.lazy(() => import("@/pages/IndustryDetail"));
const Resources = React.lazy(() => import("@/pages/Resources"));
const Events = React.lazy(() => import("@/pages/Events"));
const GHGCalculator = React.lazy(() => import("@/pages/GHGCalculator"));
const NotFound = React.lazy(() => import("@/pages/NotFound"));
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
const ForgotPassword = React.lazy(() => import("@/portal/pages/ForgotPassword"));
const Register = React.lazy(() => import("@/portal/pages/Register"));
const ClientDirectory = React.lazy(() => import("@/portal/pages/Team"));
const MyProjects = React.lazy(() => import("@/portal/pages/MyProjects"));
const CreateProject = React.lazy(() => import("@/portal/pages/CreateProject"));
const ProjectOverview = React.lazy(() => import("@/portal/pages/ProjectOverview"));
const AssessmentSection = React.lazy(() => import("@/portal/pages/AssessmentSection"));
const ReviewerDashboard = React.lazy(() => import("@/portal/pages/ReviewerDashboard"));
const ReviewerProject = React.lazy(() => import("@/portal/pages/ReviewerProject"));
const ReviewerRegister = React.lazy(() => import("@/portal/pages/ReviewerRegister"));
const ReviewerAccount = React.lazy(() => import("@/portal/pages/ReviewerAccount"));
const Invoices = React.lazy(() => import("@/portal/pages/Invoices"));
const CertificationTypeSelection = React.lazy(() => import("@/portal/pages/CertificationTypeSelection"));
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
const AuditLogs = React.lazy(() => import("@/admin/pages/AuditLogs"));

function App() {
  return (
    <BrowserRouter>
      <SoftwareTheme />
      <AuthProvider>
        <PortalAuthProvider>
          <SettingsProvider>
            <Toaster position="top-center" richColors closeButton duration={5200} />
            <FloatingActions />
            <React.Suspense fallback={<div role="status" className="mx-auto max-w-5xl p-8 text-emerald-900">Opening page…</div>}>
            <Routes>
              <Route element={<PublicLayout />}>
                <Route path="/" element={<Home />} />
                <Route path="/about" element={<About />} />
                <Route path="/services" element={<Services />} />
                <Route path="/services/:slug" element={<ServiceDetail />} />
                <Route path="/projects" element={<Projects />} />
                <Route path="/projects/:slug" element={<ProjectDetail />} />
                <Route path="/team" element={<Team />} />
                <Route path="/blog" element={<Blog />} />
                <Route path="/blog/:slug" element={<BlogDetail />} />
                <Route path="/contact" element={<Contact />} />
                <Route path="/capability-profile" element={<Capability />} />
                <Route path="/book" element={<Book />} />
                <Route
                  path="/certification-finder"
                  element={<CertificationFinder />}
                />
                <Route path="/assessment" element={<Assessment />} />
                <Route path="/industries" element={<Industries />} />
                <Route path="/industries/:slug" element={<IndustryDetail />} />
                <Route path="/resources" element={<Resources />} />
                <Route path="/events" element={<Events />} />
                <Route
                  path="/tools/ghg-calculator"
                  element={<GHGCalculator />}
                />
                <Route path="/legal/:slug" element={<Legal />} />
                <Route path="*" element={<NotFound />} />
              </Route>

              <Route path="/admin/login" element={<Login />} />
              <Route
                path="/admin"
                element={
                  <ProtectedRoute>
                    <AdminLayout />
                  </ProtectedRoute>
                }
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

              {/* ---------- Certification Portal (Client / Reviewer) ---------- */}
              <Route path="/portal/login" element={<PortalLogin />} />
              <Route path="/portal/forgot-password" element={<ForgotPassword />} />
              <Route path="/portal/register" element={<Register />} />
              <Route path="/portal/join" element={<ClientDirectory join />} />
              <Route path="/portal/reviewer-register" element={<ReviewerRegister />} />
              <Route path="/portal/auditor-register" element={<AuditorApply />} />
              <Route path="/energy/verify/:rid" element={<VerifyEnergyReview />} />
              <Route
                path="/portal"
                element={
                  <PortalProtectedRoute roles={["client"]}>
                    <PortalLayout role="client" />
                  </PortalProtectedRoute>
                }
              >
                <Route
                  index
                  element={<Navigate to="/portal/dashboard" replace />}
                />
                <Route path="dashboard" element={<WorkspaceDashboard role="client" />} />
                <Route path="profile" element={<ProfilePage />} />
                <Route path="energy" element={<EnergyWorkspace role="client" />} />
                <Route path="projects" element={<MyProjects />} />
                <Route path="team" element={<ClientDirectory />} />
                <Route path="shared/:id" element={<Shared />} />
                <Route path="projects/new" element={<CertificationTypeSelection />} />
                <Route path="projects/new/:certificationCode" element={<CreateProject />} />
                <Route path="projects/:id" element={<ProjectOverview />} />
                <Route path="invoices" element={<Invoices />} />
                <Route
                  path="projects/:id/assessment/:slug"
                  element={<AssessmentSection />}
                />
              </Route>
              <Route path="/auditor" element={<PortalProtectedRoute roles={["auditor"]}><PortalLayout role="auditor" /></PortalProtectedRoute>}>
                <Route index element={<WorkspaceDashboard role="auditor" />} />
                <Route path="account" element={<ReviewerAccount />} />
                <Route path="energy" element={<EnergyWorkspace role="auditor" />} />
                <Route path="invoices" element={<Invoices />} />
                <Route path="profile" element={<ProfilePage />} />
              </Route>
              <Route
                path="/reviewer"
                element={
                  <PortalProtectedRoute roles={["reviewer"]}>
                    <PortalLayout role="reviewer" />
                  </PortalProtectedRoute>
                }
              >
                <Route
                  index
                  element={<Navigate to="/reviewer/dashboard" replace />}
                />
                <Route path="dashboard" element={<WorkspaceDashboard role="reviewer" />} />
                <Route path="profile" element={<ProfilePage />} />
                <Route path="assignments" element={<ReviewerDashboard />} />
                <Route path="account" element={<ReviewerAccount />} />
                <Route path="invoices" element={<Invoices />} />
                <Route path="projects/:id" element={<ReviewerProject />} />
              </Route>
            </Routes>
            </React.Suspense>
          </SettingsProvider>
        </PortalAuthProvider>
      </AuthProvider>
    </BrowserRouter>
  );
}

export default App;
