import type {Role} from "@/lib/principal";
import React from "react";
import { Navigate, useLocation } from "react-router-dom";
import { roleHome } from "@/lib/sessionPolicy.mjs";
import { Loader2 } from "lucide-react";
import { usePortalAuth } from "./PortalAuthContext";

export function PortalProtectedRoute({ children, roles }:React.PropsWithChildren<{roles?:Role[]}>) {
  const { user } = usePortalAuth();
  const location = useLocation();

  if (user === null) {
    return (
      <div className="min-h-screen bg-off-white flex items-center justify-center" data-testid="portal-loading">
        <Loader2 className="h-6 w-6 animate-spin text-natural-green" />
      </div>
    );
  }
  if (user === false) {
    return <Navigate to="/portal/login" state={{ from: location }} replace />;
  }
  if (roles && !roles.includes(user.role)) {
    const home = roleHome(user.role);
    return <Navigate to={home} replace />;
  }
  return children;
}
