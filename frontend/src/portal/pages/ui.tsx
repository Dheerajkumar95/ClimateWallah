import React from "react";

export function PageHeader({ title, subtitle, action }:{title:React.ReactNode;subtitle?:React.ReactNode;action?:React.ReactNode}) {
  return (
    <div className="flex flex-wrap items-start justify-between gap-4 mb-7 cw-page-header">
      <div>
        <h1 className="text-2xl lg:text-3xl font-semibold tracking-tight text-[var(--cw-ink)]" data-testid="page-title">{title}</h1>
        {subtitle && <p className="text-sm text-charcoal/60 mt-1">{subtitle}</p>}
      </div>
      {action}
    </div>
  );
}

export function Card({ children, className = "" }:React.PropsWithChildren<{className?:string}>) {
  return <div className={`cw-raised cw-panel p-5 ${className}`}>{children}</div>;
}

const STATUS_STYLE:Record<string,string> = {
  draft: "bg-charcoal/10 text-charcoal/70",
  submitted: "bg-blue-100 text-blue-700",
  assigned: "bg-amber-100 text-amber-700",
  changes_requested: "bg-orange-100 text-orange-700",
  under_review: "bg-blue-100 text-blue-700",
  completed: "bg-green-100 text-green-700",
  approved: "bg-green-100 text-green-700",
  certified: "bg-green-100 text-green-800",
  rejected: "bg-red-100 text-red-700",
};

export function StatusBadge({ status }:{status?:string}) {
  const label = (status || "draft").replace(/_/g, " ");
  return (
    <span className={`cw-status-pill inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium capitalize ${STATUS_STYLE[status!] || STATUS_STYLE.draft}`} data-testid="status-badge">
      {label}
    </span>
  );
}

const BAND_STYLE:Record<string,string> = {
  Platinum: "bg-slate-200 text-slate-800",
  Gold: "bg-yellow-100 text-yellow-800",
  Silver: "bg-gray-200 text-gray-700",
  Certified: "bg-green-100 text-green-800",
  Uncertified: "bg-charcoal/10 text-charcoal/60",
  Pending: "bg-charcoal/10 text-charcoal/50",
};

export function BandBadge({ band }:{band?:string}) {
  return <span className={`cw-status-pill inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-semibold ${BAND_STYLE[band!] || BAND_STYLE.Pending}`}>{band || "Pending"}</span>;
}

export function ProgressBar({ value, max }:{value:number;max:number}) {
  const pct = max ? Math.min(100, Math.round((value / max) * 100)) : 0;
  return (
    <div className="cw-progress-track h-2 rounded-full overflow-hidden">
      <div className="cw-progress-fill h-full transition-all duration-500" style={{ width: `${pct}%` }} />
    </div>
  );
}

export const inpCls = "cw-input w-full";
