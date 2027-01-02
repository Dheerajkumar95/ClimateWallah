import React from "react";
import type { Role } from "@/lib/principal";
import { PortalProtectedRoute } from "@/portal/PortalProtectedRoute";
import { PortalLayout } from "@/portal/PortalLayout";

export default function PortalShell({ role }: { role: Exclude<Role, "admin"> }) {
  return <PortalProtectedRoute roles={[role]}><PortalLayout role={role} /></PortalProtectedRoute>;
}
