import React from "react";
import {Route} from "react-router-dom";

const PublicLayout = React.lazy(() => import("@/components/site/PublicLayout").then((m) => ({ default: m.PublicLayout })));
const NotFound = React.lazy(() => import("@/pages/NotFound"));

/** An unknown address below /admin or /portal shows the same page as anywhere else. The only page taken from the site. */
export const lostRoute = <Route element={<PublicLayout />}>
  <Route path="*" element={<NotFound />} />
</Route>;
