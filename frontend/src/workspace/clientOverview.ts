import type {Dashboard,Visit} from "./dashboard";
// The workspace endpoint has already applied account, year and building scope.
export function clientOverview({audits, projects, stats, actions = [], visits = []}:Pick<Dashboard,"audits"|"projects"|"stats"|"actions"|"visits">) {
  const energy = audits.length > 0;
  const certification = projects.length > 0;
  const bills = energy && stats.expected_bills > 0;
  const confirmed = bills && stats.confirmed_bills > 0;
  const verified = confirmed && Number.isFinite(stats.total_kwh);
  const corrections = projects.filter(p =>
    ["changes_requested", "revision_requested", "needs_revision"].includes(p.status)
  );
  const pending = energy && (stats.missing_bills > 0 || stats.review_pending_bills > 0 ||
    actions.some(a => !["completed","certified","approved","issued","closed","reviewed","rejected"].includes(a.status)));
  const upcoming = energy && visits.some(isUpcoming);
  return {energy, certification, bills, confirmed, verified, corrections, upcoming,
    attention: Boolean(pending || corrections.length), empty: !energy && !certification,
    single: energy && certification ? null : energy ? "audits" : "projects"};
}

export function isUpcoming(visit:Visit) {
  return ["proposed","confirmed"].includes(visit.status) &&
    (visit.selected ? [visit.selected] : visit.slots || []).some(slot => Date.parse(slot) > Date.now());
}
