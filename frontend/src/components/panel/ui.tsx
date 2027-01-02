import type { ApiFailure } from "@/lib/api";
import React, { useState, useRef } from "react";
import { X, Upload, Loader2, Plus } from "lucide-react";
import { FIELD_LABEL, Labelled } from "@/components/ui/labelled";
import { api, apiError } from "@/lib/api";
import { toast } from "sonner";
import { Popup } from "@/theme/Popup";
import type {SelectOption} from "@/types/admin";

/** Native control whose change handler receives the value instead of the event. */
type ValueProps<Tag extends "input" | "textarea" | "select"> = Omit<React.ComponentProps<Tag>, "value" | "onChange"> & {
  value?: string | number | null;
  onChange: (value: string) => void;
};

export function Btn({ children, variant = "primary", className = "", ...props }: React.ComponentProps<"button"> & {variant?: "primary" | "outline" | "danger" | "ghost"}) {
  const base = "cw-control";
  const styles = {
    primary: "cw-control-primary",
    outline: "cw-control-secondary",
    danger: "cw-control-danger",
    ghost: "cw-control-ghost",
  };
  return <button className={`${base} ${styles[variant]} ${className}`} {...props}>{children}</button>;
}

export function Field({ label, help, children }: {label?: React.ReactNode; help?: React.ReactNode; children?: React.ReactNode}) {
  return (
    <div>
      <Labelled label={label} labelClassName={FIELD_LABEL}>{children}</Labelled>
      {help && <p className="mt-1 text-xs text-charcoal/60">{help}</p>}
    </div>
  );
}

const inpCls = "cw-input w-full";

export function TextInput({ value, onChange, ...props }: ValueProps<"input">) {
  return <input className={inpCls} value={value ?? ""} onChange={(e) => onChange(e.target.value)} {...props} />;
}

export function TextArea({ value, onChange, rows = 4, ...props }: ValueProps<"textarea">) {
  return <textarea rows={rows} className={inpCls + " resize-y"} value={value ?? ""} onChange={(e) => onChange(e.target.value)} {...props} />;
}

export function Select({ value, onChange, options, ...props }: ValueProps<"select"> & {options: SelectOption[]}) {
  return (
    <select className={inpCls} value={value ?? ""} onChange={(e) => onChange(e.target.value)} {...props}>
      {options.map((o) => (typeof o === "string" ? <option key={o} value={o}>{o}</option> : <option key={o.value} value={o.value}>{o.label}</option>))}
    </select>
  );
}

export function Toggle({ checked, onChange, label, disabled, className = "", ...props }: Omit<React.ComponentProps<"button">, "onChange"> & {checked?: boolean; onChange: (checked: boolean) => void; label?: React.ReactNode}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={!!checked}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={`cw-switch ${className}`}
      {...props}
    >
      <span className="cw-switch-track" aria-hidden="true">
        <span className="cw-switch-thumb" />
      </span>
      {label && <span className="cw-switch-label">{label}</span>}
    </button>
  );
}

export function Modal({ open, onClose, title, children, wide, footer }: {open: boolean; onClose: () => void; title?: string; children?: React.ReactNode; wide?: boolean; footer?: React.ReactNode}) {
  if (!open) return null;
  return <Popup title={title || "Dialog"} close={onClose} size={wide ? "medium" : "small"} footer={footer} closeLabel="Close dialog">{children}</Popup>;
}

export function ConfirmDialog({ open, onClose, onConfirm, title, message }: {open: boolean; onClose: () => void; onConfirm: () => void; title?: string; message: React.ReactNode}) {
  return (
    <Modal open={open} onClose={onClose} title={title || "Confirm"} footer={<>
      <Btn variant="outline" onClick={onClose}>Cancel</Btn>
      <Btn variant="danger" onClick={onConfirm} data-testid="confirm-delete">Delete</Btn>
    </>}>
      <p className="text-charcoal/70">{message}</p>
    </Modal>
  );
}

/** Read-only facts of one record. Long values wrap inside their own box. */
export function Details({ items }: {items: [label: string, value: React.ReactNode][]}) {
  return <dl className="cw-details">{items.map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value || "—"}</dd></div>)}</dl>;
}

/** The heading every management page opens with. */
export function PageHead({ title, subtitle, eyebrow = "ClimateWallah · Admin", children }: {title: string; subtitle?: React.ReactNode; eyebrow?: string; children?: React.ReactNode}) {
  return <header className="studio-hero"><div><small>{eyebrow}</small><h1>{title}</h1>{subtitle && <p>{subtitle}</p>}</div>
    {children && <div className="cw-head-actions">{children}</div>}</header>;
}

export function ImagePicker({ value, onChange, label = "Image" }: {value?: string; onChange: (url: string) => void; label?: string}) {
  const [uploading, setUploading] = useState(false);
  const ref = useRef<HTMLInputElement>(null);
  const upload = async (file?: File) => {
    if (!file) return;
    setUploading(true);
    try {
      const fd = new FormData();
      fd.append("file", file);
      const { data } = await api.post("/admin/uploads", fd, { headers: { "Content-Type": "multipart/form-data" } });
      onChange(data.url);
      toast.success("Image uploaded");
    } catch (e) {
      toast.error(apiError((e as ApiFailure).response?.data?.detail));
    } finally {
      setUploading(false);
    }
  };
  return (
    <Field label={label}>
      <div className="flex items-center gap-4">
        {value ? <img src={value} alt="" className="h-16 w-16 rounded-lg object-cover border border-border" /> : <div className="h-16 w-16 rounded-lg bg-warm-beige border border-border" />}
        <div className="flex-1 flex gap-2">
          <TextInput aria-label={label} value={value} onChange={onChange} placeholder="Image URL or upload" />
          <Btn variant="outline" type="button" aria-label={`Upload ${label}`} onClick={() => ref.current?.click()} disabled={uploading}>
            {uploading ? <Loader2 className="h-4 w-4 animate-spin" /> : <Upload className="h-4 w-4" />}
          </Btn>
          <input ref={ref} type="file" accept="image/*" className="hidden" onChange={(e) => upload(e.target.files![0])} />
        </div>
      </div>
    </Field>
  );
}

export function TagsEditor({ value = [], onChange, label, placeholder = "Add item and press Enter" }: {value?: string[]; onChange: (tags: string[]) => void; label?: string; placeholder?: string}) {
  const [text, setText] = useState("");
  const add = () => { if (text.trim()) { onChange([...(value || []), text.trim()]); setText(""); } };
  return (
    <Field label={label}>
      <div className="flex gap-2">
        <TextInput aria-label={label} value={text} onChange={setText} placeholder={placeholder} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); add(); } }} />
        <Btn variant="outline" type="button" aria-label="Add item" onClick={add}><Plus className="h-4 w-4" /></Btn>
      </div>
      <div className="mt-2 flex flex-wrap gap-2">
        {(value || []).map((v, i) => (
          <span key={i} className="inline-flex items-center gap-1.5 bg-[var(--cw-primary-soft)] text-[var(--cw-primary-ink)] text-sm px-3 py-1 rounded-full">
            {v}
            <button type="button" aria-label={`Remove ${v}`} onClick={() => onChange(value.filter((_, idx) => idx !== i))}><X className="h-3.5 w-3.5" /></button>
          </span>
        ))}
      </div>
    </Field>
  );
}

export function Loader() {
  return <div className="flex justify-center py-20"><Loader2 className="h-8 w-8 animate-spin text-[var(--cw-primary)]" /></div>;
}

export function Empty({ message, action }: {message: React.ReactNode; action?: React.ReactNode}) {
  return (
    <div className="text-center py-20 text-charcoal/60">
      <p>{message}</p>
      {action && <div className="mt-4">{action}</div>}
    </div>
  );
}
