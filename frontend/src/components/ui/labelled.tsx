import React, { useId } from "react";

/**
 * Ties a visible label to the field below it, so that a click on the label and a screen reader find the field.
 * A group of several controls has no single field. There the label names the group.
 */
export function Labelled({ label, labelClassName, className, error, children }: React.PropsWithChildren<{ label?: React.ReactNode; labelClassName?: string; className?: string; error?: string }>) {
  const made = useId();
  const child = React.isValidElement<React.AriaAttributes & { id?: string }>(children) ? children : null;
  const group = !child || child.type === "div";
  const id = child?.props.id || made;
  const field = group ? children : React.cloneElement(child, { id, ...(error ? { "aria-invalid": true, "aria-describedby": `${id}-error` } : {}) });
  return (
    <div className={className} {...(group && label ? { role: "group", "aria-labelledby": `${id}-label` } : {})}>
      {label && (group ? <div id={`${id}-label`} className={labelClassName}>{label}</div> : <label htmlFor={id} className={labelClassName}>{label}</label>)}
      {field}
      {error && <p id={`${id}-error`} className="mt-1 text-xs text-destructive">{error}</p>}
    </div>
  );
}

export const FIELD_LABEL = "block text-sm font-medium text-charcoal/80 mb-1.5";
