"""Compare packaged services with selected pure functions from this checkout, using synthetic data."""
import ast
import asyncio
import json
import re
import subprocess
import tempfile
import time
import unittest
from collections import Counter
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone, date
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
from statistics import median
from types import SimpleNamespace
from urllib.request import Request, urlopen
from urllib.error import HTTPError

ROOT = Path(__file__).resolve().parent
IST = timezone(timedelta(hours=5, minutes=30))


def legacy(path, names, **extra):
    # Load only named business functions, without importing FastAPI startup or database connections.
    tree = ast.parse((ROOT.parent / 'backend' / path).read_text())
    tree.body = [n for n in tree.body if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef)) and n.name in names]
    assert {n.name for n in tree.body} == set(names)
    ns = dict(globals(), **extra)
    exec(compile(tree, path, 'exec'), ns)
    return SimpleNamespace(**{name: ns[name] for name in names})


@contextmanager
def service(name):
    jar, = (ROOT / (name + '-service') / 'target').glob('*.jar')
    with tempfile.TemporaryFile() as log:
        proc = subprocess.Popen(['java', '-Xmx192m', '-jar', str(jar), '--server.port=0',
                                 '--spring.profiles.active=rehearsal'], stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(180):
                time.sleep(.25)
                log.seek(0)
                output = log.read().decode(errors='replace')
                match = re.search(r'Tomcat started on port (\d+)', output)
                if match:
                    yield 'http://127.0.0.1:' + match[1] + '/internal/'
                    return
                if proc.poll() is not None:
                    break
            raise RuntimeError(output[-2000:])
        finally:
            proc.terminate()
            proc.wait(timeout=30)


def call(base, path, data=None, expected=200):
    payload = None if data is None else json.dumps(data).encode()
    req = Request(base + path, payload, {'Content-Type': 'application/json'})
    try:
        with urlopen(req, timeout=10) as response:
            result = json.load(response)
    except HTTPError as error:
        error.close()
        if error.code != expected:
            raise AssertionError((path, error.code, expected)) from error
        return None
    assert expected == 200, (path, expected)
    return result


class Parity(unittest.TestCase):
    def test_certification(self):
        old = legacy('rating_template.py', ['_band_from_thresholds', 'score_shaped_template'])
        review = legacy('app/api/reviews.py', ['decide'], now_iso=lambda: 'now')
        template = dict(total_max=5, thresholds=[dict(min=3, max=5, band='Silver')],
                        categories=[dict(id='water', max_points=4, criteria=[
                            dict(id='m', code='MR1', mandatory=True, max_points=0),
                            dict(id='c', code='C1', mandatory=False, max_points=4)])])
        with service('certification') as base:
            import runpy
            from legacy_templates import RESOURCE, templates
            frozen = json.loads(RESOURCE.read_text())
            self.assertEqual(frozen, templates())
            original = runpy.run_path(str(ROOT.parent / 'backend/rating_template.py'))
            for key, snapshot in frozen.items():
                kind, occupancy = key.split('/')
                for claim in (0, 1, 100):
                    answers = {item['id']: {'met': True, 'claimed_points': claim}
                               for group in snapshot['categories'] for item in group['criteria']}
                    actual = call(base, 'assessment/score', dict(template=snapshot, responses=answers, points_key='claimed_points'))
                    expected = original['score_project'](dict(project_type=kind, occupancy_type=occupancy, responses=answers))
                    for field in ('band', 'claimed_total', 'total_max', 'mandatory_ok', 'categories'):
                        self.assertEqual(actual[field], expected[field], (key, field, claim))
            for points in [-1, 0, 2.25, 3, 9, 'invalid']:
                answers = {'m': {'met': points == 3}, 'c': {'claimed_points': points}}
                actual = call(base, 'assessment/score', dict(template=template, responses=answers, points_key='claimed_points'))
                self.assertEqual(actual, old.score_shaped_template(template, answers, 'claimed_points'))
            for action in ['approve','partial','reject','request']:
                data = dict(action=action, points=2, feedback=' reason ')
                expected = review.decide({'mandatory': False}, {'claimed_points': 3}, SimpleNamespace(**data))
                actual = call(base, 'assessment/decision', dict(data, mandatory=False, claimed_points=3))
                actual['at'] = 'now'
                self.assertEqual(actual, expected)
            call(base, 'assessment/decision', dict(action='partial', points=3, feedback='why', claimed_points=3), 422)
            self.assertEqual(call(base, 'assessment/unresolved', dict(template=template, responses={'c':{'claimed_points':3}},
                             decisions={'m':{'status':'Approved'}})), ['C1'])
            filing = dict(events=[], status='Filed', reference='CW', occurred='2024-01-01', expected_revision=0)
            self.assertEqual(call(base, 'assessment/filing', filing)['reference'], 'CW')
            call(base, 'assessment/filing', dict(filing, verified=True), 409)
            call(base, 'assessment/filing', dict(filing, expected_revision=1), 409)

    def test_energy(self):
        old = legacy('app/energy/engine.py', ['months','demand_cost','analyze'])
        with service('energy') as base:
            expected = old.months('2025-12', 2)
            self.assertEqual(call(base, 'energy/months?start=2025-12&count=2'), expected)
            demand = dict(contract=200, recorded=50, floor=.75, historical_floor=160, rate=2.5)
            self.assertEqual(call(base, 'energy/demand', demand), old.demand_cost(**demand))
            call(base, 'energy/demand', dict(demand, floor=1.2), 422)
            row = dict(account='A', month=expected[0], kwh=100, payable=30, pf=.82, wheeling_kwh=10,
                       contract_demand=90, recorded_demand=40, billed_demand=60, demand_unit='kVA')
            for other in [{}, {'account':'B'}, {'kwh':None}, {'payable':None}, {'confirmed':False}]:
                second = dict(row, month=expected[1], **other)
                bills = [dict(confirmed=True, data=row), dict(confirmed=second.pop('confirmed',True), data=second)]
                data = dict(bills=bills, expected=expected, area=10)
                self.assertEqual(call(base, 'energy/analysis', data), old.analyze(**data))

    def test_payments(self):
        async def find_one(*args):
            return {'price_multiplier': 1.25}
        old = legacy('app/services/pricing_service.py', ['_money','area_in_sqft','project_review_quote',
                     'covered','service_quote','plan_terms','professional_quote'], SQM_TO_SQFT=Decimal('10.7639104167'),
                     PLAN_ROLES=('reviewer','auditor'), db=SimpleNamespace(certification_types=SimpleNamespace(find_one=find_one)))
        with service('payments') as base:
            for role in ('reviewer','auditor'):
                settings = dict(reviewer_monthly_plan_paise=10901, gst_rate=18, auditor_plan_days=60)
                self.assertEqual(call(base, 'pricing/professional', dict(settings,role=role)),old.professional_quote(settings,role))
            for energy,expert,paid,area in [(False,False,False,10),(True,True,True,0),(False,False,True,0),
                                           (False,True,True,80),(False,False,True,80),(False,False,True,500)]:
                info = dict(target_area='0', built_up_area=str(area))
                settings = dict(paid_mode=paid, energy_expert_paise=753, area_tiers=[
                    dict(id='A',label='Small',max_sqft=1000,base_paise=111,expert_paise=131)])
                expected = asyncio.run(old.service_quote({'building_info':info},energy=energy,expert=expert,settings=settings))
                actual = call(base,'pricing/service',dict(settings,energy=energy,expert=expert,price_multiplier=1.25,**info))
                self.assertEqual(actual,expected)

    def test_earnings(self):
        old = legacy('app/services/earnings.py',['amounts'])
        with service('earnings') as base:
            data = dict(project_id='a', status='certified', role='reviewer', assigned='r', professional_id='r',
                        paid_mode=True, gst_registered=True, base_paise=29903, assignment_version=1, claim_version=1)
            result = call(base,'earnings/eligibility',data)
            for name, value in old.amounts(29903,18).items():
                self.assertEqual(result[name],value)
            for change in [dict(assigned='new'),dict(claim_version=0),dict(complimentary=True),dict(paid_mode=False),
                           dict(status='draft'),dict(forwarded_by='other'),dict(professional_demo=True)]:
                self.assertFalse(call(base,'earnings/eligibility',dict(data, **change))['eligible'])
            audit = dict(data,energy=True,status='completed',role='auditor',issued_by='r',latest_review_id='1')
            self.assertFalse(call(base,'earnings/eligibility',audit)['eligible'])
            self.assertTrue(call(base,'earnings/eligibility',dict(audit,issued_review_id='1'))['eligible'])

    def test_documents(self):
        with service('documents') as base:
            data = dict(kind='chat',filename='sample.PDF',bytes=10485760)
            route = 'documents/preflight'
            self.assertTrue(call(base,route,data)['requires_content_check'])
            call(base,route,dict(data,bytes=10485761),422)
            call(base,route,dict(data,filename='a.exe'),422)
            call(base,route,dict(data,kind='energy',label='Bill',existing=100),409)
            call(base,route,dict(data,kind='energy',label='Bill'),413)
            call(base,route,dict(data,kind='certification',filename='plan.dwg'))

    def test_collaboration(self):
        with service('collaboration') as base:
            data = dict(status='draft',kind='Meeting',body=' Review ',rights=['meetings'],due='2099-01-01T09:00:00+05:30')
            self.assertEqual(call(base,'room/prepare',data)['body'],'Review')
            call(base,'room/resolve',dict(data,done=True),409)
            call(base,'room/resolve',dict(data,done=True,due='2020-01-01T10:00:00'))
            call(base,'room/prepare',dict(data,attachment=True),403)
            call(base,'room/prepare',dict(data,status='certified'),403)
            self.assertEqual(call(base,'room/prepare',dict(data,kind='Message',rights=['send_chat']))['due'],'')

    def test_insights(self):
        old = legacy('app/services/portfolio.py',['local','metrics'])
        now = datetime.fromisoformat('2026-01-01T02:00:00+00:00')
        with service('insights') as base:
            rows = [dict(status='deleted'),dict(status='changes_requested',assignment=dict(due_date='2025-11-30')),
                    dict(status='certified',forwarded_at='2025-12-31T20:00:00Z',
                         assignment=dict(assigned_at='2025-12-31T17:00:00Z',due_date='2026-01-01'),
                         recommended_score=dict(claimed_total=10),final_score=dict(claimed_total=8))]
            for entries in [[],rows,[dict(status='completed',assigned_at='2025-12-31T04:00:00Z',
                                           review_completed_at='2025-12-31T05:30:00Z')]]:
                for auditor in [True,False]:
                    data = dict(rows=entries,auditor=auditor,now=now.isoformat())
                    self.assertEqual(call(base,'insights/professional',data),old.metrics(entries,auditor,now))


if __name__ == '__main__':
    unittest.main(verbosity=2)
