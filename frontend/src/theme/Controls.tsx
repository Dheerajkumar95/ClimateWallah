import React, {useRef, useState} from "react";
import {Search} from "lucide-react";
import {Popup, type PopupProps} from "./Popup";

export {Notices} from "./Popup";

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

/** Popup whose content uses the shared project controls. */
export function Panel({compact=false, ...props}: Omit<PopupProps, "size" | "className"> & {compact?: boolean}) {
  return <Popup {...props} size={compact ? "small" : "medium"} className="cw-project-panel"/>;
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
