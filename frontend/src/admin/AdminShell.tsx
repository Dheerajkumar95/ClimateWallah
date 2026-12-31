import React from "react";
import { ProtectedRoute } from "@/admin/components/ProtectedRoute";
import { AdminLayout } from "@/admin/layouts/AdminLayout";

export default function AdminShell() {
  return <ProtectedRoute><AdminLayout /></ProtectedRoute>;
}
