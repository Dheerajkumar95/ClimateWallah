import React, {useLayoutEffect, useRef, useState} from "react";
import {X} from "lucide-react";
import {Toaster} from "sonner";
import "./popup.css";

export function Notices() {
  return <Toaster position="top-center" richColors closeButton duration={5200}/>;
}

export type PopupSize = "small" | "medium" | "large";
export type PopupProps = React.PropsWithChildren<{
  title: string;
  subtitle?: React.ReactNode;
  close: () => void;
  size?: PopupSize;
  /** Blocks the close button while a request is running. */
  busy?: boolean;
  /** Actions that stay visible below the scrolling content. */
  footer?: React.ReactNode;
  className?: string;
  closeLabel?: string;
  testid?: string;
}>;

const calm = () => !!window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches;

/**
 * The single popup of the signed-in product.
 *
 * It closes only through its own buttons. A press on the backdrop or the Escape key
 * must never discard what the person typed, so both are ignored. popup.css stops the
 * page behind it from scrolling for as long as it is open.
 */
export function Popup({title, subtitle, close, size="medium", busy=false, footer, className="", closeLabel="Close", testid, children}: PopupProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const leaving = useRef(false);
  const [opener] = useState(() => document.activeElement as HTMLElement | null);

  useLayoutEffect(() => {
    const node = ref.current!;
    const focused = document.activeElement as HTMLElement | null;
    // The page loses its scrollbar while the popup is open. Keep its width, so nothing shifts.
    const page = document.documentElement;
    const gap = window.innerWidth - page.clientWidth;
    if (gap > 0 && page.clientWidth) page.style.paddingRight = `${gap}px`;
    node.setAttribute("closedby", "none");
    show(node);
    // A field marked autoFocus keeps the focus. Otherwise start at the title.
    (focused && node.contains(focused) ? focused : heading.current!).focus({preventScroll: true});
    function ignoreEscape(event: KeyboardEvent) {
      if (event.key === "Escape") event.preventDefault();
    }
    document.addEventListener("keydown", ignoreEscape, true);
    return () => {
      document.removeEventListener("keydown", ignoreEscape, true);
      if (node.close) node.close(); else node.removeAttribute("open");
      if (gap > 0) page.style.paddingRight = "";
      if (opener?.isConnected) opener.focus({preventScroll: true});
    };
  }, [opener]);

  function dismiss() {
    const node = ref.current!;
    if (busy || leaving.current) return;
    if (!node.animate || calm()) { close(); return; }
    leaving.current = true;
    const fade = node.animate([{opacity: 1}, {opacity: 0, transform: "translateY(8px)"}], {duration: 125, easing: "ease-in"});
    // The owner may refuse to close, for example while it saves. Stay usable then.
    fade.onfinish = () => { leaving.current = false; if (node.isConnected) close(); };
  }

  function nudge(event: React.MouseEvent) {
    const node = ref.current!;
    if (event.target !== node || !node.animate || calm()) return;
    node.animate([{scale: "1"}, {scale: "1.012"}, {scale: "1"}], {duration: 190, easing: "ease-out"});
  }

  return <dialog ref={ref} aria-label={title} className={`cw-popup cw-popup-${size} ${className}`.trim()}
    data-testid={testid} onMouseDown={nudge} onCancel={event => event.preventDefault()}
    onClose={() => { const node = ref.current; if (node?.isConnected && !node.open) show(node); }}>
    <Notices/>
    <header className="cw-popup-head">
      <div><h2 ref={heading} tabIndex={-1}>{title}</h2>{subtitle && <p>{subtitle}</p>}</div>
      <button type="button" className="cw-close" aria-label={closeLabel} disabled={busy} onClick={dismiss}><X size={18}/></button>
    </header>
    <div className="cw-body">{children}</div>
    {footer && <footer className="cw-popup-foot">{footer}</footer>}
  </dialog>;
}

function show(node: HTMLDialogElement) {
  if (node.showModal) node.showModal(); else node.setAttribute("open", "");
}
