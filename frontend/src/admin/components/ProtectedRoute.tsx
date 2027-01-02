import React from "react";
import { Navigate, useLocation } from "react-router-dom";
import { useAuth } from "@/context/AuthContext";
import { roleHome } from "@/lib/sessionPolicy";
import { Loader } from "@/components/panel/ui";

export function ProtectedRoute({ children }:React.PropsWithChildren) {
  const { user } = useAuth();
  const location = useLocation();
  if (user === null) return <div className="min-h-screen bg-off-white"><Loader /></div>;
  if (user === false) return <Navigate to="/admin/login" state={{ from: location }} replace />;
  if (user.role !== "admin") return <Navigate to={roleHome(user.role)} replace />;
  return children;
}
