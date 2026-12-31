import { useLayoutEffect } from 'react';
import { useLocation } from 'react-router-dom';

// Body scope also reaches menus, dialogs and notifications rendered in portals.
// Returning to the public website restores its existing visual identity.
export default function SoftwareTheme() {
  const { pathname } = useLocation();
  const enabled = /^\/(admin|portal|reviewer|auditor)(\/|$)/.test(pathname);

  useLayoutEffect(() => {
    document.body.classList.toggle('cw-software-theme', enabled);
    if (enabled) document.body.dataset.cwTheme = 'forest-green-semiflat';
    else delete document.body.dataset.cwTheme;
    return () => {
      document.body.classList.remove('cw-software-theme');
      delete document.body.dataset.cwTheme;
    };
  }, [enabled]);

  return null;
}
