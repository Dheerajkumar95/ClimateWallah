import type {SignedInSession} from "@/lib/principal";
import type {LucideIcon} from "lucide-react";
import { NavigationToggle, useNavigationPreference } from "@/workspace/NavigationToggle";
import React, { useEffect, useState } from "react";
import { Link, NavLink, Outlet, useLocation, useNavigate } from "react-router-dom";
import {
  LayoutDashboard, Home, Info, Wrench, FolderKanban, Users, FileText, Mail,
  Image, FileDown, Settings, Search, Scale, KeyRound, LogOut, X, Leaf, ChevronRight,
  Building2, Workflow, Compass, Gauge, BookOpen, Handshake, CalendarDays, CalendarCheck, UserSquare,
  Award, UserCog, ListChecks, Layers3, UserCheck, BadgeIndianRupee, ClipboardList, History,
  Globe, PanelsTopLeft, BadgeCheck, UserRound, ArrowUpRight, ShieldCheck,
} from "lucide-react";
import { useAuth } from "@/context/AuthContext";
import WorkspaceActions from "@/workspace/WorkspaceActions";
import { toast } from "sonner";
import {kycOn} from "@/kyc/kyc";
import "@/workspace/workspace.css";

interface NavItem {to: string; label: string; Icon: LucideIcon; end?: boolean}

const WEBSITE_NAV: NavItem[] = [
  { to: "/admin/dashboard", label: "Dashboard", Icon: LayoutDashboard },
  { to: "/admin/leads", label: "Leads", Icon: UserSquare },
  { to: "/admin/bookings", label: "Bookings", Icon: CalendarCheck },
  { to: "/admin/enquiries", label: "Enquiries", Icon: Mail },
  { to: "/admin/homepage", label: "Homepage", Icon: Home },
  { to: "/admin/about", label: "About", Icon: Info },
  { to: "/admin/services", label: "Services", Icon: Wrench },
  { to: "/admin/industries", label: "Industries", Icon: Building2 },
  { to: "/admin/methodology", label: "Methodology", Icon: Workflow },
  { to: "/admin/projects", label: "Projects", Icon: FolderKanban },
  { to: "/admin/team", label: "Team", Icon: Users },
  { to: "/admin/certification-rules", label: "Certification Rules", Icon: Compass },
  { to: "/admin/certification-results", label: "Finder Results", Icon: Compass },
  { to: "/admin/assessment-questions", label: "Assessment Questions", Icon: Gauge },
  { to: "/admin/assessment-results", label: "Assessment Results", Icon: Gauge },
  { to: "/admin/resources", label: "Resources", Icon: BookOpen },
  { to: "/admin/partners", label: "Partners", Icon: Handshake },
  { to: "/admin/events", label: "Events", Icon: CalendarDays },
  { to: "/admin/blog", label: "Blog", Icon: FileText },
  { to: "/admin/media", label: "Media", Icon: Image },
  { to: "/admin/capability", label: "Capability PDF", Icon: FileDown },
  { to: "/admin/settings", label: "Website Settings", Icon: Settings },
  { to: "/admin/seo", label: "SEO Settings", Icon: Search },
  { to: "/admin/legal", label: "Legal Pages", Icon: Scale },
  { to: "/admin/change-password", label: "Change Password", Icon: KeyRound },
];

const SOFTWARE_NAV: NavItem[] = [
  { to: "/admin", label: "Enterprise overview", Icon: LayoutDashboard, end: true },
  { to: "/admin/energy", label: "AI Energy Audit", Icon: Gauge },
  { to: "/admin/ai-settings", label: "AI Settings", Icon: Settings },
  { to: "/admin/certification", label: "Portal Overview", Icon: Gauge, end: true },
  { to: "/admin/certification/projects", label: "All Projects", Icon: Award },
  { to: "/admin/certification/clients", label: "Clients", Icon: UserCog },
  { to: "/admin/certification/reviewers", label: "Reviewers", Icon: ListChecks },
  { to: "/admin/certification/reviewer-applications", label: "Reviewer Applications", Icon: UserCheck },
  ...(kycOn ? [{ to: "/admin/certification/verifications", label: "Verifications", Icon: BadgeCheck }] : []),
  { to: "/admin/certification/types", label: "Certification Types", Icon: Layers3 },
  { to: "/admin/certification/checklists", label: "Checklist Builder", Icon: ClipboardList },
  { to: "/admin/certification/billing", label: "Billing & Payouts", Icon: BadgeIndianRupee },
  { to: "/admin/certification/audit", label: "Audit Trail", Icon: History },
];

export function AdminLayout() {
  const { user, logout } = useAuth() as SignedInSession;
  const [collapsed, toggle] = useNavigationPreference();
  const [open, setOpen] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();
  const softwarePage = location.pathname === "/admin" || (location.pathname === "/admin/certification" || location.pathname.startsWith("/admin/certification/")) || location.pathname.startsWith("/admin/energy") || location.pathname.startsWith("/admin/ai-settings");
  const neutralPage = location.pathname === "/admin/profile" || location.pathname === "/admin/change-password";
  const [lastWorkspace, setLastWorkspace] = useState(() => {
    try { return sessionStorage.getItem("cw-admin-workspace") || "software"; } catch (_) { return "software"; }
  });
  const workspace = neutralPage ? lastWorkspace : softwarePage ? "software" : "website";
  const modules: Record<string, string> = {energy:"energy",projects:"certification",clients:"people",reviewers:"people",
    "reviewer-applications":"people",verifications:"people",types:"checklists",checklists:"checklists",billing:"billing",audit:"audit"};
  const NAV = user?.delegated ? SOFTWARE_NAV.filter(n=>n.to==="/admin" || user.permissions?.[modules[n.to.split("/").pop()!]]) :
    workspace === "software" ? [...SOFTWARE_NAV,...(user?.super_admin?[{to:"/admin/certification/access",label:"Administrator access",Icon:UserCog}]:[])] : WEBSITE_NAV;
  const current = [...NAV].reverse().find((n) => n.end ? location.pathname === n.to : location.pathname.startsWith(n.to));
  const title = location.pathname === "/admin/profile" ? "My profile" : current?.label || "Administration";
  useEffect(() => {
    setOpen(false);
    if (!neutralPage) {
      const selected = softwarePage ? "software" : "website";
      setLastWorkspace(selected);
      try { sessionStorage.setItem("cw-admin-workspace", selected); } catch (_) { /* storage is optional */ }
    }
  }, [location.pathname, neutralPage, softwarePage]);
  useEffect(() => {
    if (!open) return undefined;
    const onKey = (event: KeyboardEvent) => { if (event.key === "Escape") setOpen(false); };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [open]);
  const doLogout = async () => {
    try { await logout(); toast.success("Logged out"); navigate("/admin/login"); }
    catch (_) { toast.error("Logout failed. Please retry."); }
  };
  return <div className={`cw-enterprise cw-shell ${collapsed ? "cw-collapsed" : ""}`} data-testid="admin-shell">
    <aside id="workspace-navigation" className={`cw-sidebar ${open ? "is-open" : ""}`} aria-label="Administration navigation">
      <div className="cw-brand-row">
        <Link to="/admin" className="cw-brand" aria-label="ClimateWallah enterprise overview">
          <span className="cw-brand-mark"><Leaf size={23} strokeWidth={1.8} /></span>
          <span><strong>ClimateWallah<span className="cw-brand-dot">.</span></strong><small>BUILDINGS. ENERGY. IMPACT.</small></span>
        </Link>
        <button className="cw-sidebar-close" aria-label="Close navigation" onClick={() => setOpen(false)}><X size={20} /></button>
      </div>
      <div className="cw-workspace-toggle" role="group" aria-label="Administration workspace">
        {!user?.delegated && <Link to="/admin/dashboard" className={workspace === "website" ? "is-active" : ""} aria-current={workspace === "website" ? "true" : undefined} data-testid="workspace-website"><Globe size={16} />Website</Link>}
        <Link to="/admin" className={workspace === "software" ? "is-active" : ""} aria-current={workspace === "software" ? "true" : undefined} data-testid="workspace-software"><PanelsTopLeft size={16} />Software</Link>
      </div>
      <nav className="cw-sidebar-nav">
        <span className="cw-nav-heading">{workspace === "software" ? "ENTERPRISE SOFTWARE" : "WEBSITE MANAGEMENT"}</span>
        {NAV.map(({ to, label, Icon, end }) => <NavLink key={to} to={to} end={end} data-testid={`admin-nav-${label.toLowerCase().replace(/ /g, "-")}`} className={({ isActive }) => `cw-nav-link ${isActive ? "is-active" : ""}`}><Icon size={18} strokeWidth={1.7} /><span>{label}</span></NavLink>)}
        <span className="cw-nav-heading cw-nav-heading-spaced">ACCOUNT</span>
        <NavLink to="/admin/profile" className={({ isActive }) => `cw-nav-link ${isActive ? "is-active" : ""}`}><UserRound size={18} /><span>My profile</span></NavLink>
        <Link to="/" className="cw-nav-link"><ArrowUpRight size={18} /><span>Visit website</span></Link>
      </nav>
      <div className="cw-sidebar-bottom">
        <div className="cw-workspace-note"><ShieldCheck size={18} /><p>Administrator workspace<span>One account. Connected operations.</span></p></div>
        <Link to="/admin/profile" className="cw-sidebar-person" title={user?.name || undefined}><span className="cw-initial-avatar">{(user?.name || "Admin").split(" ").filter(Boolean).slice(0, 2).map((s) => s[0]).join("")}</span><span><strong>{user?.name || "Administrator"}</strong><small>{user?.email}</small></span><ChevronRight size={16} /></Link>
        <button onClick={doLogout} data-testid="admin-logout" className="cw-nav-link cw-logout"><LogOut size={17} /><span>Log out</span></button>
      </div>
    </aside>
    {open && <button className="cw-sidebar-scrim" aria-label="Close navigation" onClick={() => setOpen(false)} />}
    <div className="cw-shell-body">
      <header className="cw-topbar">
        <NavigationToggle collapsed={collapsed} toggle={toggle} open={open} onOpen={() => setOpen(true)} />
        <div className="cw-breadcrumb"><span>{workspace === "software" ? "Enterprise software" : "Website management"}</span><ChevronRight size={14} /><strong>{title}</strong></div>
        <WorkspaceActions role="admin" />
      </header>
      <main className="cw-main cw-shell-main">{user?.delegated && !neutralPage && !current ? <div className="p-6"><h1 className="text-2xl font-semibold">Assigned workspaces</h1>
        {NAV.length ? NAV.map(n=><Link key={n.to} to={n.to} className="mt-3 block rounded-xl border bg-white p-4">{n.label} →</Link>) : <p>Ask the Super Admin for module access.</p>}</div> : <Outlet />}</main>
      <footer className="cw-shell-footer"><span>© {new Date().getFullYear()} ClimateWallah</span><span>Building a more efficient tomorrow.</span></footer>
    </div>
  </div>;
}
