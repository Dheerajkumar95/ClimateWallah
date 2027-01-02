import pytest
from app.energy.optimization import tod_scenario, open_access_scenario, equipment_scenario


def test_pune_tod_example():
    r = tod_scenario(11038, 3000, 1.10, -1.50)
    assert r['monthly_saving_inr'] == 7800
    assert r['annualized_saving_inr'] == 93600


def test_tod_rejects_excess_shift():
    with pytest.raises(ValueError):
        tod_scenario(100, 101, 1, -1)


def test_tod_negative_saving():
    assert tod_scenario(100, 100, 0, 1)['monthly_saving_inr'] == -100


def test_open_access_example():
    r = open_access_scenario(1800000, 5.95, 5400000, 720000, 3546000, 0)
    assert r['period_saving_inr'] == 1044000
    assert r['effective_oa_rate'] == 5.37


def test_open_access_requires_complete_costs():
    with pytest.raises(ValueError):
        open_access_scenario(100, 5, None, 1, 0, 0)


def test_equipment_payback():
    r = equipment_scenario(100, 1000, 700, 9, 3500000)
    assert r['annual_kwh_saving'] == 30000
    assert r['annual_saving_inr'] == 270000
    assert r['simple_payback_years'] == 12.96


def test_equipment_no_positive_saving():
    assert equipment_scenario(1, 100, 200, 9, 1000)['simple_payback_years'] is None


@pytest.mark.parametrize('value', [None, True, float('nan'), float('inf'), -1])
def test_invalid_energy_inputs(value):
    with pytest.raises(ValueError):
        equipment_scenario(1, value, 50, 9, 1000)
