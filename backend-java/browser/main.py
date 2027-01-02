"""Run the browser comparison. See README.md. Everything is synthetic, on loopback, and removed at the end."""
import argparse
import json
import sys
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE.parent / 'contracts')]

import control  # noqa: E402
import energy  # noqa: E402
import finance  # noqa: E402
import people  # noqa: E402
import projects  # noqa: E402
import tour  # noqa: E402
from pair import Pair, Report  # noqa: E402
from site_pair import PEOPLE, Mailbox, Site, certificate, homes  # noqa: E402
from stack import Stack  # noqa: E402

GROUPS = dict(pages=tour.PLAN, people=people.PLAN, projects=projects.PLAN, energy=energy.PLAN, finance=finance.PLAN)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('part', nargs='?', default='all', help='all, groups or journey names separated by commas, or control to prove that differences are found')
    parser.add_argument('--build', default=str(HERE.parent.parent / 'frontend/build'))
    parser.add_argument('--second-build', help='serve this other frontend build in front of Java, to compare two frontends')
    parser.add_argument('--out', default='/tmp/browser-results.json')
    parser.add_argument('--shots', help='keep the screenshots in this folder')
    parser.add_argument('--logs')
    args = parser.parse_args()
    builds = [args.build, args.second_build or args.build]
    if not all((home / 'index.html').is_file() for build in builds for home in homes(build).values()):
        parser.error('Build the frontend first (npm run build in frontend).')
    plan = {name: journey for group in GROUPS.values() for name, journey in group.items()}
    chosen = list(plan) if args.part == 'all' else [name for part in args.part.split(',') for name in GROUPS.get(part, [part])]
    if args.part == 'control':
        plan = {'control': (control.journey, {})}
    unknown = set(chosen) - set(plan)
    if unknown:
        parser.error(f'unknown journeys {sorted(unknown)}; choose from {list(plan)}')
    shots = Path(args.shots) if args.shots else None
    shots and shots.mkdir(parents=True, exist_ok=True)
    report, started, done = Report(), time.time(), []
    with tempfile.TemporaryDirectory() as folder:
        public, tls = certificate(folder)
        sites, mail = [Site(build, tls) for build in builds], Mailbox(folder, public, tls, PEOPLE)
        try:
            with Stack(args.logs, origins=[site.origin for site in sites], mail=mail) as stack:
                for site, side in zip(sites, (stack.legacy, stack.spring)):
                    site.locate = side.locate
                print(f'ready in {time.time() - started:.0f}s', flush=True)
                for name in chosen:
                    journey, options = plan[name]
                    if Pair(stack, report, name, sites, mail, shots, **options).run(journey):
                        done.append(name)
        finally:
            for item in (*sites, mail):
                item.close()
    if args.part == 'control':
        missed = control.verdict(report.steps)
        print('The comparison missed: ' + '; '.join(missed) if missed or not done else 'Every planted difference was reported.')
        sys.exit(bool(missed) or not done)
    open_ = [s for s in report.steps if s['differences']]
    both = sorted({note for s in report.steps for note in s['both']})
    Path(args.out).write_text(json.dumps(dict(journeys=chosen, finished=done, steps=report.steps), indent=1, default=str))
    print(f"{len(done)} of {len(chosen)} journeys finished. {len(report.steps)} steps compared, {len(open_)} with open differences, "
          f"{sum(len(s['reviewed']) for s in report.steps)} reviewed differences, {len(both)} notes that hold for both sides. {time.time() - started:.0f}s")
    sys.exit(bool(open_) or done != chosen)


if __name__ == '__main__':
    main()
