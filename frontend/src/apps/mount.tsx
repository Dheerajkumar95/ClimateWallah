import "@/theme/styles";
import React from "react";
import ReactDOM from "react-dom/client";
import {Routes} from "react-router-dom";
import SoftwareTheme from "@/theme/SoftwareTheme";
import {Notices} from "@/theme/Controls";
import {AuthProvider} from "@/context/AuthContext";
import {SettingsProvider} from "@/context/SettingsContext";
import {FloatingActions} from "@/components/site/FloatingActions";
import AppRouter from "./AppRouter";
import type {AppName} from "./areas";

/**
 * Starts an application. Every one has the same styles in the same order, session handling and messages.
 * Import this module before the routes of an application, so that the global styles come first.
 */
export function mount(routes: React.ReactNode, app?: AppName) {
  const container = document.getElementById("root");
  if (!container) throw new Error("Missing application root");
  ReactDOM.createRoot(container).render(<AppRouter app={app}>
    <SoftwareTheme/>
    <AuthProvider>
      <SettingsProvider>
        <Notices/>
        <FloatingActions/>
        <React.Suspense fallback={<div role="status" className="mx-auto max-w-5xl p-8 text-emerald-900">Opening page…</div>}>
          <Routes>{routes}</Routes>
        </React.Suspense>
      </SettingsProvider>
    </AuthProvider>
  </AppRouter>);
}
