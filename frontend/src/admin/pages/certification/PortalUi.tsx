import React from "react";
import { TableScroll } from "@/theme/TableScroll";
import { Loader2 } from "lucide-react";
import { Popup, type PopupSize } from "@/theme/Popup";

export const Table = ({ head, children, testid }: {head: string[]; children: React.ReactNode; testid?: string}) => (
  <div className="cw-raised overflow-hidden rounded-xl border border-[var(--cw-line)]" data-testid={testid}>
    <TableScroll label="Table">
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
    </TableScroll>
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

export function ModalShell({ title, subtitle, onClose, children, size = "large", busy, testid }: {title: string; subtitle?: string; onClose: () => void; children: React.ReactNode; size?: PopupSize; busy?: boolean; testid?: string}) {
  return <Popup title={title} subtitle={subtitle} close={onClose} size={size} busy={busy} testid={testid}>{children}</Popup>;
}

export function InfoItem({ label, value }: {label: string; value?: unknown}) {
  const displayValue = value === null || value === undefined || value === "" ? "—" : String(value);
  return (
    <div className="cw-fact">
      <div className="cw-fact-label">{label}</div>
      <div className="cw-fact-value">{displayValue}</div>
    </div>
  );
}
