import type {CertificationCounts, CertificationAnalytics} from "@/types/admin";
import type {LucideIcon} from "lucide-react";
import React, { useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { Loader2, Users, UserCog, Award, Inbox, Eye, MessageSquareWarning, Gavel, CheckCircle2, ArrowRight, UserCheck, CreditCard, IndianRupee } from "lucide-react";
import { money } from "@/lib/razorpay";
import { api } from "@/lib/api";

const StatCard = ({ Icon, label, value, tone = "green", onClick, testid }: {Icon: LucideIcon; label: string; value?: React.ReactNode; tone?: string; onClick?: () => void; testid?: string}) => (
  <button onClick={onClick} data-testid={testid}
    className={`text-left rounded-xl border p-4 transition-colors ${onClick ? "hover:border-turquoise cursor-pointer" : "cursor-default"} ${tone === "accent" ? "bg-turquoise/10 border-turquoise/30" : "bg-white border-border"}`}>
    <div className="flex items-center gap-3">
      <span className={`h-10 w-10 rounded-lg flex items-center justify-center ${tone === "accent" ? "bg-turquoise/20 text-deep-forest-green" : "bg-deep-forest-green/10 text-deep-forest-green"}`}><Icon className="h-5 w-5" /></span>
      <div>
        <div className="text-2xl font-semibold text-deep-forest-green" data-testid={`${testid}-value`}>{value ?? 0}</div>
        <div className="text-xs text-charcoal/60">{label}</div>
      </div>
    </div>
  </button>
);

function monthName(month?: string) {
  const date = new Date(`${month}-01T12:00:00Z`);
  return Number.isNaN(date.getTime()) ? month || "—" : date.toLocaleDateString("en-IN", {month: "short", year: "2-digit", timeZone: "UTC"});
}

export default function CertDashboard() {
  const [d, setD] = useState<CertificationCounts | null>(null);
  const [analytics, setAnalytics] = useState<CertificationAnalytics | null>(null);
  const navigate = useNavigate();

  useEffect(() => {
    api.get("/admin/portal/dashboard").then(({ data }) => setD(data)).catch(() => setD({}));
    api.get("/admin/portal/analytics").then(({ data }) => setAnalytics(data)).catch(() => setAnalytics({}));
  }, []);

  if (d === null) return <div className="flex justify-center py-20"><Loader2 className="h-6 w-6 animate-spin text-natural-green" /></div>;

  const revenue = analytics?.monthly_revenue || [];
  const peak = Math.max(1, ...revenue.map(row => row.revenue_paise || 0));
  const goProjects = () => navigate("/admin/certification/projects");

  return (
    <div data-testid="cert-dashboard">
<header className="studio-hero"><div><small>CLIMATEWALLAH · ADMIN</small><h1>Certification overview</h1><p>Projects, reviews and final decisions</p></div></header>
      <div className="grid grid-cols-2 md:grid-cols-4 gap-3 mb-4">
        <StatCard Icon={Users} label="Clients" value={d.clients} testid="stat-clients" onClick={() => navigate("/admin/certification/clients")} />
        <StatCard Icon={UserCog} label="Reviewers" value={d.reviewers} testid="stat-reviewers" onClick={() => navigate("/admin/certification/reviewers")} />
        <StatCard Icon={Award} label="Total Projects" value={d.projects} testid="stat-projects" onClick={goProjects} />
        <StatCard Icon={Inbox} label="New / Unassigned" value={d.unassigned} tone="accent" testid="stat-unassigned" onClick={goProjects} />
      </div>
      <div className="grid grid-cols-2 md:grid-cols-4 gap-3">
        <StatCard Icon={Eye} label="Under Review" value={d.under_review} testid="stat-under-review" onClick={goProjects} />
        <StatCard Icon={MessageSquareWarning} label="Changes Requested" value={d.changes_requested} testid="stat-changes" onClick={goProjects} />
        <StatCard Icon={Gavel} label="Awaiting Admin" value={d.awaiting_admin} tone="accent" testid="stat-awaiting" onClick={goProjects} />
        <StatCard Icon={CheckCircle2} label="Certified" value={d.certified} testid="stat-certified" onClick={goProjects} />
      </div>

      <div className="mt-4 grid grid-cols-1 gap-3 md:grid-cols-3">
        <StatCard Icon={UserCheck} label="Pending Reviewer Applications" value={d.pending_reviewer_applications} tone="accent" testid="stat-reviewer-applications" onClick={() => navigate("/admin/certification/reviewer-applications")} />
        <StatCard Icon={CreditCard} label="Inactive / Expired Plans" value={d.expired_reviewer_plans} testid="stat-expired-plans" onClick={() => navigate("/admin/certification/reviewers")} />
        <StatCard Icon={IndianRupee} label="Approved Reviewer Earnings" value={money(d.approved_earnings_paise)} testid="stat-earnings" onClick={() => navigate("/admin/certification/billing")} />
      </div>

      {analytics && (
        <div className="mt-6 rounded-xl border border-border bg-white p-4 sm:p-5" data-testid="analytics-dashboard">
          <div className="mb-4 flex flex-col gap-1 sm:flex-row sm:items-end sm:justify-between"><div><h2 className="text-lg font-semibold text-deep-forest-green">Revenue & performance</h2><p className="text-xs text-charcoal/60">Verified payments and certification turnaround.</p></div><div className="text-xs text-charcoal/60">Completion {analytics.completion_rate || 0}% · Avg. turnaround {analytics.average_turnaround_days || 0} days</div></div>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
            <div className="rounded-lg bg-[#F6F8FA] p-3"><div className="text-xs text-charcoal/60">Verified revenue</div><div className="mt-1 text-xl font-semibold text-deep-forest-green">{money(analytics.total_revenue_paise || 0)}</div></div>
            <div className="rounded-lg bg-[#F6F8FA] p-3"><div className="text-xs text-charcoal/60">Paid transactions</div><div className="mt-1 text-xl font-semibold text-deep-forest-green">{analytics.paid_transactions || 0}</div></div>
            <div className="rounded-lg bg-[#F6F8FA] p-3"><div className="text-xs text-charcoal/60">Completion rate</div><div className="mt-1 text-xl font-semibold text-deep-forest-green">{analytics.completion_rate || 0}%</div></div>
            <div className="rounded-lg bg-[#F6F8FA] p-3"><div className="text-xs text-charcoal/60">Avg. turnaround</div><div className="mt-1 text-xl font-semibold text-deep-forest-green">{analytics.average_turnaround_days || 0}d</div></div>
          </div>
          {revenue.length > 0 && <div className="mt-6"><h3 className="mb-3 text-sm font-semibold">Revenue by month</h3>
            <ol className="cw-bars">{revenue.map(row => <li key={row.month}>
              <b>{money(row.revenue_paise)}</b><i style={{height: `${Math.round((row.revenue_paise || 0) * 72 / peak)}%`}} />
              {monthName(row.month)}
            </li>)}</ol></div>}
        </div>
      )}

      <div className="mt-8">
        <button onClick={goProjects} className="inline-flex items-center gap-2 rounded-lg bg-deep-forest-green text-off-white px-5 py-2.5 text-sm font-medium transition-colors" data-testid="dash-view-projects">
          View all projects <ArrowRight className="h-4 w-4" />
        </button>
      </div>
    </div>
  );
}

