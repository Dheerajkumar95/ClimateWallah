import copy
import pytest
from app.energy.engine import normalize, months
from app.energy.recommendations import build_recommendations, input_fingerprint


def evidence():
    audit = {'id': 'test-audit', 'name': 'Aster', 'expected': months('2025-01'), 'area': 1000}
    bills = [{'id': f'b-{month}', 'month': month, 'confirmed': True, 'sha256': month,
              'data': normalize({'month': month, 'provider': 'Utility', 'tariff': 'HT', 'account': 'A-1',
                                 'meter': 'M-1', 'contract_demand': 2000, 'recorded_demand': 800,
                                 'demand_unit': 'kVA', 'kwh': 1000, 'payable': 5000,
                                 'tod': [{'label': 'Peak', 'unit': 'kWh', 'units': 120, 'adjustment': 1},
                                         {'label': 'Off peak', 'unit': 'kWh', 'units': 400, 'adjustment': -1}]})}
             for month in audit['expected']]
    rules = [{'id': 'r-1', 'provider': 'Utility', 'tariff': 'HT', 'unit': 'kVA', 'start': '2025-01',
              'end': '2025-12', 'rate': 200, 'floor': .75, 'absolute_floor': 0,
              'approved': True, 'historical_required': False, 'source': 'Verified CI fixture tariff'}]
    return audit, bills, rules


def test_demand_uses_observed_peak_headroom_and_each_verified_tariff():
    audit, bills, rules = evidence()
    result = build_recommendations(audit, bills, rules)
    demand = result['recommendations'][0]
    assert demand['proposed_contract'] == 1000
    assert demand['estimated_saving_inr'] == 12 * (300000-160000)
    assert demand['period'] == 'historical_12_month_scenario'
    assert len(demand['monthly_breakdown']) == 12
    # A high seasonal peak prevents the otherwise attractive reduction.
    bills[6]['data']['recorded_demand'] = 1800
    demand = build_recommendations(audit, bills, rules)['recommendations'][0]
    assert demand['status'] == 'no_reduction'
    assert 'proposed_contract' not in demand


@pytest.mark.parametrize('field,value', [('account', 'OTHER'), ('meter', 'OTHER'),
                                         ('demand_unit', 'kW'), ('recorded_demand', None)])
def test_demand_rejects_noncomparable_history(field, value):
    audit, bills, rules = evidence()
    bills[0]['data'][field] = value
    demand = build_recommendations(audit, bills, rules)['recommendations'][0]
    assert demand['status'] == 'needs_data'
    assert demand['estimated_saving_inr'] is None


def test_demand_never_invents_a_missing_or_historical_tariff():
    audit, bills, rules = evidence()
    assert build_recommendations(audit, bills, [])['recommendations'][0]['status'] == 'needs_tariff'
    rules[0]['historical_required'] = True
    demand = build_recommendations(audit, bills, rules)['recommendations'][0]
    assert demand['status'] == 'needs_tariff'
    assert 'proposed_contract' not in demand


def test_tod_uses_confirmed_signed_adjustments_and_actual_coverage():
    audit, bills, rules = evidence()
    for bill in bills[1:]:
        bill['data']['tod'] = []
    tod = build_recommendations(audit, bills, rules)['recommendations'][1]
    assert tod['estimated_saving_inr'] == 48
    assert tod['covered_months'] == ['2025-01']
    assert tod['period'] == 'covered_months_only'
    assert tod['monthly_breakdown'][0]['target_slot'] == 'Off peak'


def test_mixed_tod_kwh_kvah_is_not_double_counted():
    audit, bills, rules = evidence()
    for bill in bills:
        bill['data']['tod'] += [{**s, 'unit': 'kVAh'} for s in bill['data']['tod']]
    result = build_recommendations(audit, bills, rules)
    tod = result['recommendations'][1]
    assert tod['status'] == 'needs_data'
    assert tod['estimated_saving_inr'] is None
    assert any('mixed kWh/kVAh' in item for item in result['missing_information'])


def test_missing_values_remain_unknown_and_zero_is_preserved():
    audit, bills, rules = evidence()
    bills[0]['data']['kwh'] = None
    assert build_recommendations(audit, bills, rules)['summary']['total_kwh'] is None
    bills[0]['data']['kwh'] = 0
    assert build_recommendations(audit, bills, rules)['summary']['total_kwh'] == 11000


def test_input_fingerprint_tracks_semantic_inputs_and_tariffs_not_messages():
    audit, bills, rules = evidence()
    first = input_fingerprint(audit, bills, rules)
    audit.update(status='assigned', auditor_id='different-person', messages=[{'text': 'Hello'}])
    assert input_fingerprint(audit, list(reversed(bills)), rules) == first
    changed = copy.deepcopy(rules)
    changed[0]['rate'] = 250
    assert input_fingerprint(audit, bills, changed) != first
    audit['form'] = {'revision': 4, 'sections': {'1_Project_Site': {'cells': {'D6': 'New name'}, 'complete': True}}}
    second = input_fingerprint(audit, bills, rules)
    audit['form']['revision'] += 1
    assert input_fingerprint(audit, bills, rules) == second
    audit['form']['sections']['1_Project_Site']['cells']['D6'] = 'Another name'
    assert input_fingerprint(audit, bills, rules) != second


@pytest.mark.parametrize('headroom,shift', [(0, .2), (2, .2), (.25, 0), (.25, 1.1), (float('nan'), .2)])
def test_invalid_scenario_assumptions_rejected(headroom, shift):
    with pytest.raises(ValueError):
        build_recommendations(*evidence(), headroom_fraction=headroom, tod_shift_fraction=shift)
