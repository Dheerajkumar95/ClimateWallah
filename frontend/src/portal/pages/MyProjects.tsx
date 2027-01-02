import {SearchField} from "@/theme/Controls";
import PortfolioInsights from "@/workspace/PortfolioInsights";
import {Invitations} from "@/collaboration/Room";
import React, { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { PlusCircle, Loader2, ArrowRight } from "lucide-react";
import {read, type Project} from "@/lib/workspace";
import { PageHeader, Card, StatusBadge, BandBadge, ProgressBar } from "./ui";

export default function MyProjects() {
  const [projects, setProjects] = useState<Project[]|null>(null);

  const [year, setYear] = useState("");
  const [query, setQuery] = useState("");
  const [failed, setFailed] = useState(false);
  const [attempt, retry] = useState(0);
  useEffect(() => {
    setFailed(false);
    read("/client/projects").then(({ data }) => setProjects(data)).catch(() => setFailed(true));
  }, [attempt]);
  if (failed) return <Card><p role="alert">Could not load your projects.</p><button onClick={() => retry(a => a + 1)}>Try again</button></Card>;

  if (projects === null) return <div className="flex justify-center py-20"><Loader2 className="h-6 w-6 animate-spin text-natural-green" /></div>;

  const period = (p:Project) => String(p.reporting_year || p.created_at || "").slice(0, 4);
  const years = [...new Set(projects.map(period).filter(Boolean))].sort().reverse();
  const visible = projects.filter(p => (!year || period(p) === year) &&
    [p.name, p.city, p.certification_type].join(" ").toLowerCase().includes(query.trim().toLowerCase()));
  return (
    <div data-testid="my-projects">
      <PageHeader
        title="Building Certification"
        subtitle={projects.length+" projects · "+projects.filter(p=>p.status==="changes_requested").length+" requesting changes"}
        action={<Link to="/portal/projects/new" data-testid="projects-create-btn" className="inline-flex items-center gap-2 rounded-lg bg-deep-forest-green text-off-white px-4 py-2.5 text-sm font-medium hover:bg-[#20DB72] transition-colors"><PlusCircle className="h-4 w-4" /> New Project</Link>}
      />
      <Invitations/>
      <details className="studio-tools"><summary>Portfolio insights</summary><PortfolioInsights/></details>
      {!!projects.length && <div className="studio-filter cw-filter-row">
        <select className="rounded-lg border p-3" aria-label="Project year" value={year} onChange={e => setYear(e.target.value)}>
          <option value="">All years</option>{years.map(y => <option key={y}>{y}</option>)}
        </select>
        <SearchField aria-label="Find project" placeholder="Building, city or certification" value={query} onChange={(e:React.ChangeEvent<HTMLInputElement>) => setQuery(e.target.value)} />
        <span role="status" className="text-sm">{visible.length} projects</span>
      </div>}
      {projects.length && !visible.length ? <Card>No matching projects. <button onClick={() => {setYear("");setQuery("");}}>Clear filters</button></Card> : projects.length === 0 ? (
        <Card className="text-center py-12"><p className="text-charcoal/60">No projects yet. Create one to begin the certification wizard.</p></Card>
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-4">
          {visible.map((p) => (
            <Link key={p.id} to={`/portal/projects/${p.id}`} data-testid={`project-card-${p.id}`}
              className="group bg-white border border-border rounded-xl p-4 min-w-0 hover:border-natural-green/50 transition-colors">
              <div className="cw-project-identity">
                <div>
                  <div className="font-semibold break-words text-charcoal">{p.name}</div>
                  <div className="text-xs text-charcoal/60 mt-0.5">{[p.certification_type, p.city, period(p)].filter(Boolean).join(" · ")}</div>
                </div>
                <StatusBadge status={p.status} />
              </div>
              <div className="flex flex-wrap gap-x-4 mb-2 text-xs text-charcoal/70">
                {p.built_up_area && <span>Built up · {p.built_up_area} {p.built_up_unit}</span>}
                {p.site_area && <span>Site · {p.site_area} sq.m</span>}
              </div>
              {p.under_configuration ? (
                <p className="text-xs text-amber-700 mb-2">Checklist under configuration for this project type.</p>
              ) : (
                <>
                  <div className="flex items-center justify-between text-xs text-charcoal/60 mb-1.5">
                    <span>Claimed score</span><span>{p.claimed_total} / {p.total_max}</span>
                  </div>
                  <ProgressBar value={p.claimed_total} max={p.total_max} />
                  <div className="mt-3 flex items-center justify-between">
                    <span className="text-xs">Estimate · <BandBadge band={p.band} /></span>
                    <span className="inline-flex items-center gap-1 text-sm text-deep-forest-green group-hover:gap-2 transition-all">Open <ArrowRight className="h-4 w-4" /></span>
                  </div>
                </>
              )}
            </Link>
          ))}
        </div>
      )}
    </div>
  );
}

