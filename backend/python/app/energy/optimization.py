"""Explicit scenario calculators, never automatic tariff or equipment approval."""
from decimal import Decimal, InvalidOperation


def number(value, nonnegative=True):
    if value is None or isinstance(value, bool):
        raise ValueError('Missing or invalid numeric input')
    try:
        n = Decimal(str(value))
    except (InvalidOperation, ValueError):
        raise ValueError('Invalid numeric input') from None
    if not n.is_finite() or (nonnegative and n < 0):
        raise ValueError('Invalid numeric input')
    return n


def money(value):
    return float(value.quantize(Decimal('0.01')))


def tod_scenario(source_units, shift_units, source_rate, target_rate):
    """Same billing unit on both sides; rates are marginal INR per unit."""
    available, shifted = number(source_units), number(shift_units)
    if shifted > available:
        raise ValueError('Shift exceeds available source-slot consumption')
    difference = number(source_rate, False) - number(target_rate, False)
    return {'shift_units': float(shifted), 'rate_difference': money(difference),
            'monthly_saving_inr': money(shifted * difference),
            'annualized_saving_inr': money(shifted * difference * 12),
            'status': 'scenario_only'}


def open_access_scenario(delivered_kwh, avoided_grid_rate, supplier_cost, network_cost,
                         cross_subsidy_cost, other_cost):
    """Use explicit total period costs including loss settlement, excluding unchanged costs."""
    units = number(delivered_kwh)
    if units == 0:
        raise ValueError('Delivered energy must be positive')
    grid = units * number(avoided_grid_rate)
    oa = sum(number(x) for x in (supplier_cost, network_cost, cross_subsidy_cost, other_cost))
    return {'avoided_grid_cost_inr': money(grid), 'open_access_cost_inr': money(oa),
            'effective_oa_rate': money(oa / units), 'period_saving_inr': money(grid - oa),
            'status': 'scenario_only'}


def equipment_scenario(quantity, old_annual_kwh, new_annual_kwh, marginal_rate, investment):
    q = number(quantity)
    if q < 1 or q != q.to_integral_value():
        raise ValueError('Quantity must be a positive integer')
    units = q * (number(old_annual_kwh) - number(new_annual_kwh))
    savings = units * number(marginal_rate)
    capex = number(investment)
    return {'annual_kwh_saving': float(units), 'annual_saving_inr': money(savings),
            'simple_payback_years': round(float(capex / savings), 2) if savings > 0 else None,
            'status': 'scenario_only'}
