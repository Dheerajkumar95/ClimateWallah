"""Versioned, human-approved demand rules; only supported formula is evaluated."""
from .engine import demand_cost

def match_rule(bill,rules):
    if not bill.get('provider') or not bill.get('tariff') or not bill.get('month') or not bill.get('demand_unit'): return None
    candidates=[r for r in rules if r.get('approved') and r['provider'].casefold()==bill['provider'].strip().casefold() and r['tariff'].casefold()==bill['tariff'].strip().casefold() and r['unit']==bill['demand_unit'] and r['start']<=bill['month']<=r['end']]
    return candidates[0] if len(candidates)==1 else None

def verify_demand(bill,rules):
    r=match_rule(bill,rules)
    if not r: return {'status':'unverified','reason':'No unique approved matching tariff version'}
    if r.get('historical_required'): return {'status':'unverified','reason':'Historical demand formula requires further evidence','source':r['source']}
    if any(bill.get(k) is None for k in ['contract_demand','recorded_demand','demand_charge']): return {'status':'unverified','reason':'Missing demand data'}
    expected=demand_cost(bill['contract_demand'],bill['recorded_demand'],r['rate'],r['floor'],absolute_floor=r.get('absolute_floor',0))
    delta=round(bill['demand_charge']-expected,2)
    return {'status':'matched' if abs(delta)<=1 else 'review','expected':expected,'difference':delta,'source':r['source'],'rule_id':r['id']}
