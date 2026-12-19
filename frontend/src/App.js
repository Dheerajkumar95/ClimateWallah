import {Shared} from "@/portal/pages/Room";
import "@/App.css";
import AISettings from "@/admin/pages/AISettings";
import "@/enterprise.css";
import EnergyWorkspace from "@/energy/EnergyWorkspace";
import { AuditorApply, VerifyEnergyReview } from "@/energy/AuditorOnboarding";
import React from "react";
import SoftwareTheme from "@/theme/SoftwareTheme";
import { BrowserRouter, Routes, Route } from "react-router-dom";
import { Toaster } from "sonner";

import { AuthProvider } from "@/context/AuthContext";
import { SettingsProvider } from "@/context/SettingsContext";

import { PublicLayout } from "@/components/site/PublicLayout";
import Home from "@/pages/Home";
import About from "@/pages/About";
import Services from "@/pages/Services";
import ServiceDetail from "@/pages/ServiceDetail";
import Projects from "@/pages/Projects";
import ProjectDetail from "@/pages/ProjectDetail";
import Team from "@/pages/Team";
import Blog from "@/pages/Blog";
import BlogDetail from "@/pages/BlogDetail";
import Contact from "@/pages/Contact";
import Legal from "@/pages/Legal";
import Capability from "@/pages/Capability";
import Book from "@/pages/Book";
import CertificationFinder from "@/pages/CertificationFinder";
import Assessment from "@/pages/Assessment";
import Industries from "@/pages/Industries";
import IndustryDetail from "@/pages/IndustryDetail";
import Resources from "@/pages/Resources";
import Events from "@/pages/Events";
import GHGCalculator from "@/pages/GHGCalculator";
import NotFound from "@/pages/NotFound";
import { FloatingActions } from "@/components/site/FloatingActions";

import { ProtectedRoute } from "@/admin/components/ProtectedRoute";
import { AdminLayout } from "@/admin/layouts/AdminLayout";
import Login from "@/admin/pages/Login";
import Dashboard from "@/admin/pages/Dashboard";
import Homepage from "@/admin/pages/Homepage";
import AboutAdmin from "@/admin/pages/AboutAdmin";
import ServicesAdmin from "@/admin/pages/ServicesAdmin";
import ProjectsAdmin from "@/admin/pages/ProjectsAdmin";
import TeamAdmin from "@/admin/pages/TeamAdmin";
import BlogAdmin from "@/admin/pages/BlogAdmin";
import Enquiries from "@/admin/pages/Enquiries";
import Media from "@/admin/pages/Media";
import CapabilityAdmin from "@/admin/pages/CapabilityAdmin";
import Settings from "@/admin/pages/Settings";
import Seo from "@/admin/pages/Seo";
import LegalAdmin from "@/admin/pages/LegalAdmin";
import ChangePassword from "@/admin/pages/ChangePassword";
import IndustriesAdmin from "@/admin/pages/IndustriesAdmin";
import MethodologyAdmin from "@/admin/pages/MethodologyAdmin";
import ResourcesAdmin from "@/admin/pages/ResourcesAdmin";
import {
  PartnersAdmin,
  EventsAdmin,
  CertificationRulesAdmin,
  AssessmentQuestionsAdmin,
} from "@/admin/pages/ContentAdmins";
import Leads from "@/admin/pages/Leads";
import Bookings from "@/admin/pages/Bookings";
import { AssessmentResults, CertificationResults } from "@/admin/pages/Results";
import { Navigate } from "react-router-dom";

import { PortalAuthProvider } from "@/portal/PortalAuthContext";
import { PortalProtectedRoute } from "@/portal/PortalProtectedRoute";
import { PortalLayout } from "@/portal/PortalLayout";
import PortalLogin from "@/portal/pages/PortalLogin";
import ForgotPassword from "@/portal/pages/ForgotPassword";
import Register from "@/portal/pages/Register";
import WorkspaceDashboard from "@/workspace/WorkspaceDashboard";
import ProfilePage from "@/workspace/ProfilePage";
import MyProjects from "@/portal/pages/MyProjects";
import CreateProject from "@/portal/pages/CreateProject";
import ProjectOverview from "@/portal/pages/ProjectOverview";
import AssessmentSection from "@/portal/pages/AssessmentSection";
import ReviewerDashboard from "@/portal/pages/ReviewerDashboard";
import ReviewerProject from "@/portal/pages/ReviewerProject";
import ReviewerRegister from "@/portal/pages/ReviewerRegister";
import ReviewerAccount from "@/portal/pages/ReviewerAccount";
import Invoices from "@/portal/pages/Invoices";
import CertificationTypeSelection from "@/portal/pages/CertificationTypeSelection";
import PortalProjects from "@/admin/pages/certification/PortalProjects";
import PortalClients from "@/admin/pages/certification/PortalClients";
import PortalReviewers from "@/admin/pages/certification/PortalReviewers";
import WorkspaceSwitcher from "@/admin/pages/WorkspaceSwitcher";
import CertDashboard from "@/admin/pages/CertDashboard";
import Access from "@/admin/pages/Access";
import ChecklistBuilder from "@/admin/pages/ChecklistBuilder";
import CertificationTypes from "@/admin/pages/CertificationTypes";
import ReviewerApplications from "@/admin/pages/ReviewerApplications";
import BillingPayouts from "@/admin/pages/BillingPayouts";
import AuditLogs from "@/admin/pages/AuditLogs";

function App() {
  return (
    <BrowserRouter>
      <SoftwareTheme />
      <AuthProvider>
        <PortalAuthProvider>
          <SettingsProvider>
            <Toaster position="bottom-right" richColors closeButton duration={3000} />
            <FloatingActions />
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
          </SettingsProvider>
        </PortalAuthProvider>
      </AuthProvider>
    </BrowserRouter>
  );
}

export default App;
