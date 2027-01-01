import React, {useLayoutEffect, useRef} from "react";
import "./tables.css";

/**
 * Keeps a data table inside its box. With enough room it is a table whose text wraps
 * and whose actions stay in view. Without it, or with `cards`, each row becomes a card
 * that names every value with its column heading.
 */
export function TableScroll({label, cards=false, className="", children}: React.PropsWithChildren<{label: string; cards?: boolean; className?: string}>) {
  const ref = useRef<HTMLDivElement>(null);
  // Headings and rows belong to the caller, so the labels follow every render.
  useLayoutEffect(() => {
    ref.current!.querySelectorAll("table").forEach(table => {
      const heads = [...(table.tHead?.rows[0]?.cells || [])];
      const names = heads.map(cell => cell.textContent?.trim() || "");
      const last = heads.length - 1;
      const acts = (index: number) => index === last && /^(actions?|view|open)$/i.test(names[index]);
      table.setAttribute("role", "table");
      heads.forEach((cell, index) => cell.toggleAttribute("data-actions", acts(index)));
      [...table.tBodies].forEach(body => [...body.rows].forEach(row => {
        row.setAttribute("role", "row");
        [...row.cells].forEach((cell, index) => {
          if (cell.tagName === "TD") cell.setAttribute("role", "cell");
          if (cell.colSpan > 1) return;
          cell.setAttribute("data-label", names[index] || "");
          cell.toggleAttribute("data-actions", acts(index));
          // Dates, references and amounts read badly when they break in the middle.
          cell.toggleAttribute("data-short", (cell.textContent || "").trim().length <= 14);
        });
      }));
    });
  });
  return <div ref={ref} className={`cw-table${cards ? " cw-table-cards" : ""} ${className}`.trim()}
    tabIndex={0} role="region" aria-label={label}>{children}</div>;
}
