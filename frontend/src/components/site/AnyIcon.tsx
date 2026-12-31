import React from "react";
import * as icons from "lucide-react";
import type { LucideIcon } from "lucide-react";

/** The complete icon set, including former names. Load it on demand only: it is larger than the rest of the public site. */
export default function AnyIcon({ icon, ...props }: React.ComponentProps<LucideIcon> & { icon: string }) {
  const Icon = (icons as unknown as Record<string, LucideIcon | undefined>)[icon] || icons.Leaf;
  return <Icon {...props} />;
}
