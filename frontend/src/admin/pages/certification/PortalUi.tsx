import React from "react";
import { Loader2, X } from "lucide-react";

export const Table = ({ head, children, testid }: {head: string[]; children: React.ReactNode; testid?: string}) => (
  <div className="cw-raised overflow-hidden rounded-xl border border-[var(--cw-line)]" data-testid={testid}>
    <div className="overflow-x-auto" tabIndex={0} role="region" aria-label="Table">
      <table className="w-full text-sm">
        <thead className="bg-[var(--cw-canvas)] text-[var(--cw-muted)]">
          <tr>
            {head.map((item) => (
              <th key={item} className="whitespace-nowrap px-4 py-3 text-left font-medium">
                {item}
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="divide-y divide-[var(--cw-line)]">{children}</tbody>
      </table>
    </div>
  </div>
);

export const Empty = ({ text }: {text: string}) => (
  <tr>
    <td colSpan={12} className="px-4 py-10 text-center text-[var(--cw-muted)]">
      {text}
    </td>
  </tr>
);

export const Spin = () => (
  <div className="flex justify-center py-16">
    <Loader2 className="h-6 w-6 animate-spin text-[var(--cw-primary)]" />
  </div>
);

export function ModalShell({ title, subtitle, onClose, children, width = "max-w-4xl" }: {title: string; subtitle?: string; onClose: () => void; children: React.ReactNode; width?: string}) {
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/45 p-4" onClick={onClose}>
      <div
        className={`cw-dialog flex max-h-[90vh] w-full ${width} flex-col overflow-hidden`}
        role="dialog" aria-modal="true" aria-label={title}
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex items-start justify-between border-b border-[var(--cw-line)] px-6 py-4">
          <div>
            <h2 className="text-xl font-semibold text-[var(--cw-ink)]">{title}</h2>
            {subtitle && <p className="mt-1 text-sm text-[var(--cw-muted)]">{subtitle}</p>}
          </div>
          <button
            type="button"
            onClick={onClose}
            className="cw-control cw-control-ghost cw-control-icon"
            aria-label="Close"
          >
            <X className="h-5 w-5" />
          </button>
        </div>
        <div className="overflow-y-auto p-6">{children}</div>
      </div>
    </div>
  );
}

export function InfoItem({ label, value }: {label: string; value?: unknown}) {
  const displayValue = value === null || value === undefined || value === "" ? "—" : String(value);
  return (
    <div className="cw-inset rounded-xl border border-[var(--cw-line)] px-4 py-3">
      <div className="text-xs font-medium uppercase tracking-wide text-[var(--cw-muted)]">{label}</div>
      <div className="mt-1 break-words text-sm font-medium text-[var(--cw-copy)]">{displayValue}</div>
    </div>
  );
}