"""Reproducible recommendations from confirmed bills and approved tariff versions.

Gemini may explain these results, but does not invent prices or calculate savings.
Unconfirmed, mixed-account, incomplete or incompatible data never becomes zero.
"""
import hashlib
import json
import math
from .engine import analyze, demand_cost
from .tariffs import match_rule


def input_fingerprint(audit, bills, rules):
    """Hash semantic inputs; assignments/messages do not invalidate energy results."""
    form = audit.get('form', {})
    sections = {key: {k: val.get(k) for k in ('cells', 'complete', 'not_applicable', 'notes')}
                for key, val in form.get('sections', {}).items()}
    evidence = [{k: bill.get(k) for k in ('id', 'month', 'sha256', 'confirmed', 'data')}
                for bill in sorted(bills, key=lambda b: (b.get('month', ''), b.get('id', '')))]
    matching_rules = []
    for bill in bills:
        rule = match_rule(bill.get('data', {}), rules)
        if rule:
            matching_rules.append({k: rule.get(k) for k in
                                   ('id', 'provider', 'tariff', 'unit', 'start', 'end', 'rate',
                                    'floor', 'absolute_floor', 'historical_required', 'source', 'approved')})
    payload = {k: audit.get(k) for k in ('name', 'city', 'address', 'area', 'start', 'expected')}
    payload.update(sections=sections, legacy_workbook=audit.get('workbook') if not sections else None,
                   bills=evidence, tariffs=sorted(matching_rules, key=lambda r: str(r.get('id'))))
    return hashlib.sha256(json.dumps(payload, sort_keys=True, separators=(',', ':'),
                                     ensure_ascii=False, default=str, allow_nan=False).encode()).hexdigest()


def build_recommendations(audit, bills, rules, headroom_fraction=0.25, tod_shift_fraction=0.2):
    if not 0.1 <= headroom_fraction <= 1 or not 0 < tod_shift_fraction <= 1:
        raise ValueError('Choose demand headroom from 10–100% and a shift fraction above 0 and at most 100%')
    expected = audit.get('expected', [])
    summary = analyze(bills, expected, audit.get('area'))
    rows = sorted([b['data'] for b in bills if b.get('confirmed') and b.get('month') in expected],
                  key=lambda b: b.get('month', ''))
    missing = []
    recommendations = []
    demand = {'kind': 'demand', 'title': 'Review contract demand', 'status': 'needs_data',
              'detail': 'Confirm twelve comparable maximum-demand readings for one electricity account.',
              'evidence': [], 'estimated_saving_inr': None}
    comparable = (len(rows) == 12 and len(expected) == 12 and len({b.get('month') for b in rows}) == 12
                  and all(b.get('account') and b.get('demand_unit') in ('kW', 'kVA')
                          and b.get('recorded_demand') is not None and b.get('contract_demand') is not None
                          for b in rows)
                  and len({b['account'].strip().casefold() for b in rows}) == 1
                  and len({b['meter'].strip().casefold() for b in rows if b.get('meter')}) <= 1
                  and len({b['demand_unit'] for b in rows}) == 1)
    if comparable:
        peak = max(b['recorded_demand'] for b in rows)
        contract = rows[-1]['contract_demand']
        demand['evidence'] = [f"Observed annual peak: {peak:g} {rows[-1]['demand_unit']}",
                              f"Latest contract demand: {contract:g} {rows[-1]['demand_unit']}"]
        demand.update(observed_peak=peak, current_contract=contract, unit=rows[-1]['demand_unit'])
        matched = [match_rule(b, rules) for b in rows]
        if not all(r and not r.get('historical_required') for r in matched):
            demand.update(status='needs_tariff', detail='The demand history is available. Ask the administrator to verify each applicable tariff period before estimating a reduced contract or savings.')
            missing.append('Unique approved demand tariff rules for all twelve months; historical-demand rules need professional review.')
        elif peak <= 0 or contract <= 0:
            demand['detail'] = 'Positive recorded peak and contract demand are required before proposing a reduction.'
            missing.append('Positive maximum-demand and contract-demand readings.')
        else:
            # A transparent planning assumption, not a utility-approved contract change.
            proposed = math.ceil(peak * (1 + headroom_fraction) / 10) * 10
            demand['headroom_fraction'] = headroom_fraction
            if proposed >= contract:
                demand.update(status='no_reduction', detail='The observed peak plus the selected headroom does not support reducing the latest contract demand.')
            else:
                costs = []
                for bill, rule in zip(rows, matched):
                    before = demand_cost(bill['contract_demand'], bill['recorded_demand'], rule['rate'],
                                         rule['floor'], absolute_floor=rule.get('absolute_floor', 0))
                    after = demand_cost(proposed, bill['recorded_demand'], rule['rate'],
                                        rule['floor'], absolute_floor=rule.get('absolute_floor', 0))
                    costs.append({'month': bill['month'], 'existing_cost_inr': round(before, 2),
                                  'scenario_cost_inr': round(after, 2), 'saving_inr': round(before-after, 2),
                                  'tariff_source': rule['source'], 'rule_id': rule.get('id')})
                saving = round(sum(x['saving_inr'] for x in costs), 2)
                demand.update(status='scenario', proposed_contract=proposed, estimated_saving_inr=saving,
                              period='historical_12_month_scenario', monthly_breakdown=costs,
                              detail=f"Evaluate {proposed:g} {rows[-1]['demand_unit']} with {headroom_fraction:.0%} headroom above the recorded annual peak. Confirm future equipment load, demand spikes and utility approval before requesting a change. Savings replay the historical verified tariff rules and exclude unverified penalties, taxes and future rate changes.")
    else:
        missing.append('Twelve confirmed demand readings with contract demand, matching kW/kVA units and one account.')
    recommendations.append(demand)

    shifts = []
    ambiguous_tod_months=[]
    for bill in rows:
        slots = bill.get('tod') or []
        eligible = [s for s in slots if s.get('unit') in ('kWh', 'kVAh')
                    and s.get('adjustment') is not None and s.get('units') is not None
                    and (s.get('label') or s.get('start') and s.get('end'))]
        if len({s['unit'] for s in eligible})>1:
            ambiguous_tod_months.append(bill['month'])
            continue
        for unit in ('kWh', 'kVAh'):
            same_unit = [s for s in eligible if s['unit'] == unit]
            if len(same_unit) < 2:
                continue
            source = max(same_unit, key=lambda s: s['adjustment'])
            target = min(same_unit, key=lambda s: s['adjustment'])
            difference = source['adjustment'] - target['adjustment']
            if difference <= 0 or source['units'] <= 0:
                continue
            quantity = source['units'] * tod_shift_fraction
            shifts.append({'month': bill['month'], 'unit': unit,
                           'source_slot': source.get('label') or f"{source.get('start')}–{source.get('end')}",
                           'target_slot': target.get('label') or f"{target.get('start')}–{target.get('end')}",
                           'source_units': source['units'], 'shift_units': round(quantity, 3),
                           'rate_difference_inr': round(difference, 4),
                           'saving_inr': round(quantity * difference, 2)})
    if shifts:
        recommendations.append({'kind': 'tod', 'title': 'Move flexible usage to a lower-cost time slot',
                                'status': 'scenario', 'estimated_saving_inr': round(sum(x['saving_inr'] for x in shifts), 2),
                                'period': 'covered_months_only', 'covered_months': sorted({x['month'] for x in shifts}),
                                'shift_fraction': tod_shift_fraction, 'monthly_breakdown': shifts,
                                'detail': f"Scenario: shift {tod_shift_fraction:.0%} of the highest-adjustment slot's consumption to the lowest-adjustment slot, where operationally possible. These estimates use confirmed bill slot adjustments in the same billing unit. They do not assume essential loads can move or include demand/penalty effects. Confirm the current utility time bands before changing schedules.",
                                'evidence': [f"{x['month']}: {x['source_slot']} to {x['target_slot']} ({x['unit']})" for x in shifts]})
    else:
        missing.append('Comparable peak/off-peak bill slots with usage, time labels, units and signed tariff adjustments.')
        recommendations.append({'kind': 'tod', 'title': 'Check peak and off-peak usage', 'status': 'needs_data',
                                'detail': 'Confirm at least two time slots with comparable units and different signed tariff adjustments to calculate a load-shifting scenario.',
                                'evidence': [], 'estimated_saving_inr': None})
    if ambiguous_tod_months:
        missing.append('Resolve mixed kWh/kVAh TOD billing bases for '+', '.join(ambiguous_tod_months)+'. These months are excluded to prevent double counting.')
    low_pf = [{'month': b['month'], 'pf': b['pf']} for b in rows if b.get('pf') is not None and b['pf'] < .9]
    if low_pf:
        recommendations.append({'kind': 'power_factor', 'title': 'Review low power-factor months',
                                'status': 'review', 'detail': 'Ask the auditor to investigate these readings and confirm whether the applicable tariff includes a surcharge. No savings are estimated without verified terms.',
                                'evidence': [f"{x['month']}: PF {x['pf']:g}" for x in low_pf],
                                'estimated_saving_inr': None})
    project_cells=audit.get('form',{}).get('sections',{}).get('1_Project_Site',{}).get('cells',{})
    summary['applicable_area_m2']=audit.get('area')
    summary['area_basis']='conditioned_area' if project_cells.get('D42') and project_cells['D42']>0 else 'gross_built_up_area' if project_cells.get('D39') else 'legacy_applicable_area'
    return {'summary': summary, 'recommendations': recommendations, 'missing_information': missing,
            'assumptions': {'demand_headroom_fraction': headroom_fraction, 'tod_shift_fraction': tod_shift_fraction,
                            'tariff_basis': 'Administrator-approved matching tariff versions; confirmed bill TOD adjustments.',
                            'scope': 'Energy decision support. Scenarios require operational and utility verification; not an approved contract change.'},
            'monthly': [{k: b.get(k) for k in ('month', 'kwh', 'payable', 'contract_demand',
                                             'recorded_demand', 'demand_unit', 'pf')} for b in rows]}
