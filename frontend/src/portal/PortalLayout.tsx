import type {SignedInSession} from "@/lib/principal";
import { NavigationToggle, useNavigationPreference } from "@/workspace/NavigationToggle";
import React, { useEffect, useState } from "react";
import { NavLink, Outlet, useLocation, useNavigate, Link } from "react-router-dom";
import {
  LayoutDashboard, FolderKanban, ClipboardList, LogOut, X,
  Leaf, WalletCards, ReceiptIndianRupee, UserRound, ArrowUpRight, ChevronRight,
  Building2, ShieldCheck, Users, BadgeCheck,
} from "lucide-react";
import { usePortalAuth } from "./PortalAuthContext";
import WorkspaceActions from "@/workspace/WorkspaceActions";
import { toast } from "sonner";
import {kycOn} from "@/kyc/kyc";
import "@/workspace/workspace.css";

const CLIENT_NAV = [
  { to: "/portal/dashboard", label: "Overview", Icon: LayoutDashboard, end: true },
  { to: "/portal/energy", label: "AI Energy Audit", Icon: Building2 },
  { to: "/portal/projects", label: "Building Certification", Icon: FolderKanban },
  { to: "/portal/team", label: "My Team", Icon: Users },
  { to: "/portal/invoices", label: "Invoices & receipts", Icon: ReceiptIndianRupee },
];
const REVIEWER_NAV = [
  { to: "/reviewer/dashboard", label: "Overview", Icon: LayoutDashboard, end: true },
  { to: "/reviewer/assignments", label: "Review queue", Icon: ClipboardList },
  ...(kycOn ? [{ to: "/reviewer/kyc", label: "Verification", Icon: BadgeCheck }] : []),
  { to: "/reviewer/account", label: "Plan & earnings", Icon: WalletCards },
  { to: "/reviewer/invoices", label: "Invoices & receipts", Icon: ReceiptIndianRupee },
];
const AUDITOR_NAV = [
  { to: "/auditor", label: "Overview", Icon: LayoutDashboard, end: true },
  { to: "/auditor/energy", label: "AI Energy Audit", Icon: Building2 },
  ...(kycOn ? [{ to: "/auditor/kyc", label: "Verification", Icon: BadgeCheck }] : []),
  { to: "/auditor/account", label: "Plan & earnings", Icon: WalletCards },
  { to: "/auditor/invoices", label: "Invoices & receipts", Icon: ReceiptIndianRupee },
];

type ProfessionalPortal = "client" | "reviewer" | "auditor";

export function PortalLayout({ role }: {role: ProfessionalPortal}) {
  const { user, logout } = usePortalAuth() as SignedInSession;
  const [collapsed, toggle] = useNavigationPreference();
  const [open, setOpen] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();
  const NAV = role === "auditor" ? AUDITOR_NAV : role === "reviewer" ? REVIEWER_NAV : CLIENT_NAV;
  const base = role === "client" ? "/portal" : `/${role}`;
  const home = role === "auditor" ? "/auditor" : `${base}/dashboard`;
  const current = [...NAV].reverse().find((item) => item.end ? location.pathname === item.to : location.pathname.startsWith(item.to));
  const title = location.pathname.endsWith("/profile") ? "My profile" : location.pathname.endsWith("/role-change") ? "Role change" : current?.label || "Project workspace";

  useEffect(() => { setOpen(false); }, [location.pathname]);
  useEffect(() => {
    if (!open) return undefined;
    const onKey = (event: KeyboardEvent) => { if (event.key === "Escape") setOpen(false); };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [open]);

  const doLogout = async () => {
    try { await logout(); toast.success("Logged out"); navigate("/portal/login"); }
    catch (_) { toast.error("Logout failed. Please retry."); }
  };

  return <div className={`cw-enterprise cw-shell ${collapsed ? "cw-collapsed" : ""}`} data-testid="portal-shell">
    <aside id="workspace-navigation" className={`cw-sidebar ${open ? "is-open" : ""}`} aria-label="Workspace navigation">
      <div className="cw-brand-row">
        <Link to={home} className="cw-brand" aria-label="ClimateWallah overview">
          <span className="cw-brand-mark"><Leaf size={23} strokeWidth={1.8} /></span>
          <span><strong>ClimateWallah<span className="cw-brand-dot">.</span></strong><small>BUILDINGS. ENERGY. IMPACT.</small></span>
        </Link>
        <button className="cw-sidebar-close" aria-label="Close navigation" onClick={() => setOpen(false)}><X size={20} /></button>
      </div>
      <div className="cw-workspace-label"><span className="cw-status-dot" /><span className="capitalize">{role} workspace</span></div>
      <nav className="cw-sidebar-nav">
        <span className="cw-nav-heading">WORKSPACE</span>
        {NAV.map(({ to, label, Icon, end }) => <NavLink key={to} to={to} end={end} data-testid={`portal-nav-${label.toLowerCase().replace(/\s+/g, "-")}`} className={({ isActive }) => `cw-nav-link ${isActive ? "is-active" : ""}`}><Icon size={18} strokeWidth={1.7} /><span>{label}</span></NavLink>)}
        <span className="cw-nav-heading cw-nav-heading-spaced">ACCOUNT</span>
        <NavLink to={`${base}/profile`} className={({ isActive }) => `cw-nav-link ${isActive ? "is-active" : ""}`}><UserRound size={18} strokeWidth={1.7} /><span>My profile</span></NavLink>
        <Link to="/" className="cw-nav-link"><ArrowUpRight size={18} strokeWidth={1.7} /><span>Visit website</span></Link>
      </nav>
      <div className="cw-sidebar-bottom">
        <div className="cw-workspace-note"><ShieldCheck size={18} /><p>Your work, in one place.<span>Evidence-led building assessments.</span></p></div>
        <Link to={`${base}/profile`} className="cw-sidebar-person" title={user?.name || undefined}>
          <span className="cw-initial-avatar">{(user?.name || "User").split(" ").filter(Boolean).slice(0, 2).map((s) => s[0]).join("")}</span>
          <span><strong>{user?.name || "Your account"}</strong><small>{user?.public_id || user?.email}</small></span>
          <ChevronRight size={16} />
        </Link>
        <button onClick={doLogout} data-testid="portal-logout-btn" className="cw-nav-link cw-logout"><LogOut size={17} /><span>Log out</span></button>
      </div>
    </aside>
    {open && <button className="cw-sidebar-scrim" aria-label="Close navigation" onClick={() => setOpen(false)} />}
    <div className="cw-shell-body">
      <header className="cw-topbar">
        <NavigationToggle collapsed={collapsed} toggle={toggle} open={open} onOpen={() => setOpen(true)} />
        <div className="cw-breadcrumb"><span className="capitalize">{role} workspace</span><ChevronRight size={14} /><strong>{title}</strong></div>
        <WorkspaceActions role={role} />
      </header>
      <main className="cw-main cw-shell-main"><Outlet /></main>
      <footer className="cw-shell-footer"><span>© {new Date().getFullYear()} ClimateWallah</span><span>Building a more efficient tomorrow.</span></footer>
    </div>
  </div>;
}
