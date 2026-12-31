import React, {useEffect, useRef, useState} from "react";
import {Search, X} from "lucide-react";
import {Toaster} from "sonner";

export function Notices() {
  return <Toaster position="top-center" richColors closeButton duration={5200}/>;
}

export function SearchField(props: React.ComponentProps<"input">) {
  return <span className="cw-search-control">
    <Search size={17} aria-hidden="true"/>
    <input {...props} type="search"/>
  </span>;
}

export function Checkbox({mixed=false, ...props}: React.ComponentProps<"input"> & {mixed?: boolean}) {
  const ref = useRef<HTMLInputElement>(null);
  React.useLayoutEffect(() => {
    ref.current!.indeterminate = mixed;
  });
  return <input {...props} ref={ref} type="checkbox"/>;
}

export function Skeleton({label}: {label: React.ReactNode}) {
  return <div className="cw-skeleton" role="status">
    <span>{label}</span><i/><i/><i/>
  </div>;
}

export function EmptyState({children}: React.PropsWithChildren) {
  return <div className="cw-empty-state" role="status">{children}</div>;
}

type PanelProps = React.PropsWithChildren<{title: string; close: () => void; side?: boolean; compact?: boolean}>;
export function Panel({title, close, children, side=false, compact=false}: PanelProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const leaving = useRef(false);
  useEffect(() => {
    const node = ref.current!;
    node.showModal();
    return () => node.close();
  }, []);
  function dismiss() {
    const node = ref.current!;
    if (leaving.current) return;
    leaving.current = true;
    if (!node.animate || window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) {
      close();
      return;
    }
    const fade = node.animate([{opacity:1}, {opacity:0}], {duration:125, easing:"ease-in"});
    fade.onfinish = () => { if (node.open) close(); };
  }
  return <dialog ref={ref} aria-label={title}
    className={"cw-project-panel" + (side ? "" : " cw-center") + (compact ? " cw-compact" : "")}
    onCancel={event => {event.preventDefault(); dismiss();}}
    onClick={event => {
      if (event.target !== event.currentTarget) return;
      const r = event.currentTarget.getBoundingClientRect();
      if (event.clientX < r.left || event.clientX > r.right ||
          event.clientY < r.top || event.clientY > r.bottom) dismiss();
    }}>
    <Notices/>
    <header><h2>{title}</h2>
      <button type="button" className="cw-close" aria-label="Close" onClick={dismiss}><X size={18}/></button>
    </header>
    <div className="cw-body">{children}</div>
  </dialog>;
}

type ConfirmActionProps = Omit<React.ComponentProps<"button">, "children" | "onClick"> & {children: string; message: React.ReactNode; onConfirm: () => void};
export function ConfirmAction({children, message, onConfirm, ...props}: ConfirmActionProps) {
  const [open, setOpen] = useState(false);
  return <>
    <button type="button" {...props} onClick={() => setOpen(true)}>{children}</button>
    {open && <Panel title={children} compact close={() => setOpen(false)}>
      <p>{message}</p>
      <div className="cw-confirm-buttons">
        <button type="button" onClick={() => setOpen(false)}>Cancel</button>
        <button type="button" className="cw-destructive" disabled={props.disabled}
          onClick={() => {setOpen(false); onConfirm();}}>{children}</button>
      </div>
    </Panel>}
  </>;
}
