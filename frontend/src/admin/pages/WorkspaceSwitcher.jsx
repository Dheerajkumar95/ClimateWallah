import React from "react";
import WorkspaceDashboard from "@/workspace/WorkspaceDashboard";

// Kept as the existing route export so old admin entry links remain compatible.
export default function WorkspaceSwitcher() {
  return <WorkspaceDashboard role="admin" />;
}
