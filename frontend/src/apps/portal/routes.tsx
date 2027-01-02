import React from "react";
import { Navigate, Route } from "react-router-dom";
import {kycOn} from "@/kyc/kyc";

const PortalShell = React.lazy(() => import("@/portal/PortalShell"));
const PortalLogin = React.lazy(() => import("@/portal/pages/PortalLogin"));
const Shared = React.lazy(() => import("@/collaboration/Room").then((m) => ({ default: m.Shared })));
const AuditorApply = React.lazy(() => import("@/portal/pages/AuditorApply"));
const WorkspaceDashboard = React.lazy(() => import("@/workspace/WorkspaceDashboard"));
const ProfilePage = React.lazy(() => import("@/workspace/ProfilePage"));
const EnergyWorkspace = React.lazy(() => import("@/energy/EnergyWorkspace"));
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
const KycPage = React.lazy(() => import("@/kyc/KycPage"));
const RoleChangePage = React.lazy(() => import("@/kyc/RoleChangePage"));

export const portalRoutes = <>
  <Route path="/portal/login" element={<PortalLogin />} />
  <Route path="/portal/forgot-password" element={<ForgotPassword />} />
  <Route path="/portal/register" element={<Register />} />
  <Route path="/portal/join" element={<ClientDirectory join />} />
  <Route path="/portal/reviewer-register" element={<ReviewerRegister />} />
  <Route path="/portal/auditor-register" element={<AuditorApply />} />
  <Route
    path="/portal"
    element={<PortalShell role="client" />}
  >
    <Route
      index
      element={<Navigate to="/portal/dashboard" replace />}
    />
    <Route path="dashboard" element={<WorkspaceDashboard role="client" />} />
    <Route path="profile" element={<ProfilePage />} />
    <Route path="energy" element={<EnergyWorkspace role="client" />} />
    <Route path="projects" element={<MyProjects />} />
    <Route path="team" element={<ClientDirectory join={false} />} />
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
  <Route path="/auditor" element={<PortalShell role="auditor" />}>
    <Route index element={<WorkspaceDashboard role="auditor" />} />
    <Route path="account" element={<ReviewerAccount />} />
    {kycOn && <Route path="kyc" element={<KycPage />} />}
    {kycOn && <Route path="role-change" element={<RoleChangePage />} />}
    <Route path="energy" element={<EnergyWorkspace role="auditor" />} />
    <Route path="invoices" element={<Invoices />} />
    <Route path="profile" element={<ProfilePage />} />
  </Route>
  <Route
    path="/reviewer"
    element={<PortalShell role="reviewer" />}
  >
    <Route
      index
      element={<Navigate to="/reviewer/dashboard" replace />}
    />
    <Route path="dashboard" element={<WorkspaceDashboard role="reviewer" />} />
    <Route path="profile" element={<ProfilePage />} />
    <Route path="assignments" element={<ReviewerDashboard />} />
    <Route path="account" element={<ReviewerAccount />} />
    {kycOn && <Route path="kyc" element={<KycPage />} />}
    {kycOn && <Route path="role-change" element={<RoleChangePage />} />}
    <Route path="invoices" element={<Invoices />} />
    <Route path="projects/:id" element={<ReviewerProject />} />
  </Route>
</>;
