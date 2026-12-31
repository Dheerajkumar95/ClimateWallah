import React from "react";
import { Award, BadgeCheck, BarChart3, ClipboardList, Gauge, Hammer, Leaf, LineChart, MessagesSquare, Route, SearchCheck, type LucideIcon } from "lucide-react";

type IconProps = Pick<React.ComponentProps<LucideIcon>, "className" | "strokeWidth">;

// Icons of the delivered content. They come with the page.
const COMMON: Record<string, LucideIcon | undefined> = {
  Award, BadgeCheck, BarChart3, ClipboardList, Gauge, Hammer, Leaf, LineChart, MessagesSquare, Route, SearchCheck,
};

// An administrator may enter any other icon name. Only then the complete set is loaded.
const AnyIcon = React.lazy(() => import("@/components/site/AnyIcon"));

class KeepPage extends React.Component<React.PropsWithChildren<{ fallback: React.ReactNode }>, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  render() { return this.state.failed ? this.props.fallback : this.props.children; }
}

export function ServiceIcon({ name, className = "h-7 w-7" }: { name?: string; className?: string }) {
  const key = (name || "leaf")
    .split("-")
    .map((s) => s.charAt(0).toUpperCase() + s.slice(1))
    .join("");
  const props: IconProps = { className, strokeWidth: 1.5 };
  const Common = COMMON[key];
  if (Common) return <Common {...props} />;
  // The empty space keeps the layout still while the set loads.
  return (
    <KeepPage key={key} fallback={<Leaf {...props} />}>
      <React.Suspense fallback={<span aria-hidden="true" className={`inline-block ${className}`} />}>
        <AnyIcon icon={key} {...props} />
      </React.Suspense>
    </KeepPage>
  );
}
