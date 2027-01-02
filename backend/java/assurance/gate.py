"""Decide from recorded results whether the Java services may be released. A missing result is never a pass. See README.md.

gate.py RESULTS [--jobs '{"verify": "success"}'] [--release]
Without --release only a failed or missing automatic check stops the build. With it every open manual point stops it too.
"""
import argparse
import json
from pathlib import Path


def judge(rule, folder, jobs):
    if 'job' in rule:
        state = jobs.get(rule['job'])
        return ('PASSED' if state == 'success' else 'FAILED' if state in ('failure', 'cancelled', 'timed_out') else 'NO RESULT'), f"job {rule['job']}: {state}"
    path = folder / (rule['results'] + '.json')
    if not path.exists():
        return 'NO RESULT', path.name
    data = json.loads(path.read_text())
    if isinstance(data, dict):  # The load report names every broken limit, and is empty only after a run with limits.
        runs = [r for r in data.get('runs', []) if r['side'] == 'java' and r['requests']]
        if not runs or 'limits' not in data:
            return 'NO RESULT', 'no measured run with limits'
        return ('FAILED' if data['broken'] else 'PASSED'), '; '.join(data['broken']) or ', '.join(f"{r['people']} people: {r['per_second']}/s" for r in runs)
    failed = [row['check'] for row in data if row['passed'] is not True]
    if failed:
        return 'FAILED', '; '.join(failed)
    return ('PASSED', f'{len(data)} checks') if len(data) >= rule['checks'] else ('NO RESULT', f"{len(data)} of {rule['checks']} checks ran")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('results', type=Path)
    parser.add_argument('--jobs', type=json.loads, default={}, help='results of the other jobs of the workflow')
    parser.add_argument('--release', action='store_true')
    parser.add_argument('--summary', type=Path, help='write a Markdown table, for example to $GITHUB_STEP_SUMMARY')
    args = parser.parse_args()
    rules = json.loads(Path(__file__).with_name('gate.json').read_text())
    rows = [(rule['gate'], *judge(rule, args.results, args.jobs)) for rule in rules['automatic']]
    rows += [(rule['gate'], 'NOT DONE', 'needs: ' + rule['needs']) for rule in rules['manual']]
    for gate, state, detail in rows:
        print(f'{state:9} {gate} ({detail[:300]})')
    if args.summary:
        with args.summary.open('a') as out:
            out.write('| Release gate | State | Detail |\n|---|---|---|\n' + ''.join(f'| {g} | {s} | {d[:300].replace("|", "/")} |\n' for g, s, d in rows))
    stop = [g for g, s, _ in rows if s in ('FAILED', 'NO RESULT')]
    waiting = [g for g, s, _ in rows if s == 'NOT DONE']
    print(f"\n{'Release refused' if stop or waiting else 'Release possible'}: {len(stop)} automatic and {len(waiting)} manual points are open.")
    raise SystemExit(1 if stop else 2 if waiting and args.release else 0)


if __name__ == '__main__':
    main()
