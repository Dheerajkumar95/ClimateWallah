import React from "react";
import {BrowserRouter, UNSAFE_NavigationContext as NavigationContext, type Navigator, type To} from "react-router-dom";
import {appOf, type AppName} from "./areas";

/** Loads another document. Kept apart, because a test page cannot leave itself. */
export const browser = {
  open: (href: string) => window.location.assign(href),
  replace: (href: string) => window.location.replace(href),
};

/**
 * A router that stays inside one application.
 *
 * Link, Navigate and useNavigate all end in push or replace of the router. An address of another application
 * is not part of this build, so the browser loads it as a new page. Pages do not need to know who owns an address.
 */
function Borders({app, children}: React.PropsWithChildren<{app: AppName}>) {
  const context = React.useContext(NavigationContext);
  const value = React.useMemo(() => {
    const inside = context.navigator;
    const elsewhere = (to: To) => {
      const url = new URL(inside.createHref(to), window.location.href);
      return appOf(url.pathname) === app ? null : url.href;
    };
    const navigator: Navigator = Object.assign(Object.create(inside), {
      push: (to, state, options) => {
        const href = elsewhere(to);
        if (href) browser.open(href); else inside.push(to, state, options);
      },
      replace: (to, state, options) => {
        const href = elsewhere(to);
        if (href) browser.replace(href); else inside.replace(to, state, options);
      },
    } satisfies Pick<Navigator, "push" | "replace">);
    return {...context, navigator};
  }, [context, app]);
  return <NavigationContext.Provider value={value}>{children}</NavigationContext.Provider>;
}

/** Without an application name every address stays in this page, as in the single build. */
export default function AppRouter({app, children}: React.PropsWithChildren<{app?: AppName}>) {
  return <BrowserRouter>{app ? <Borders app={app}>{children}</Borders> : children}</BrowserRouter>;
}
