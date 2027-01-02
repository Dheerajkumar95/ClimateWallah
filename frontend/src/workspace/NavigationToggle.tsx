import React, { useEffect, useState } from "react";
import { Menu, PanelLeftClose, PanelLeftOpen } from "lucide-react";

const key = "cw.navigation.collapsed";
export function useNavigationPreference() {
  const [collapsed, setCollapsed] = useState(() => {
    try { return localStorage.getItem(key) === "yes"; }
    catch { return false; }
  });
  useEffect(() => {
    try { localStorage.setItem(key, collapsed ? "yes" : "no"); }
    catch { /* Keep the in-memory preference in private browsing. */ }
  }, [collapsed]);
  return [collapsed, () => setCollapsed(value => !value)] as const;
}

export function NavigationToggle({ collapsed, toggle, open, onOpen }:{collapsed:boolean;toggle():void;open:boolean;onOpen():void}) {
  const Icon = collapsed ? PanelLeftOpen : PanelLeftClose;
  return <>
    <button type="button" className="cw-desktop-menu" aria-controls="workspace-navigation"
      aria-expanded={!collapsed} aria-label={collapsed ? "Show sidebar" : "Hide sidebar"} onClick={toggle}>
      <Icon size={20} />
    </button>
    <button type="button" className="cw-mobile-menu" aria-controls="workspace-navigation"
      aria-label="Open navigation" aria-expanded={open} onClick={onOpen}><Menu size={22} /></button>
  </>;
}
