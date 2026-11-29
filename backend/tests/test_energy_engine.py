from pathlib import Path
import sys, io
import pytest
from openpyxl import load_workbook
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from app.energy.engine import months,normalize,analyze,demand_cost,parse_workbook
from app.energy.tariffs import verify_demand
from app.energy.local_extract import extract_text

@pytest.mark.parametrize('contract,recorded,rate,floor,expected',[(7000,5509,370,.9,2331000),(500,304.5,589,.9,265050),(250,139.75,260,.85,55250),(211,174,549,.75,95526)])
def test_demand_cost(contract,recorded,rate,floor,expected): assert demand_cost(contract,recorded,rate,floor)==expected
@pytest.mark.parametrize('start',['2025-00','2025-13','2025-1','bad','9999-01','0000-01'])
def test_invalid_month(start):
    with pytest.raises(ValueError): months(start)
def test_rolling_year(): assert months('2025-04')[-1]=='2026-03'
def test_history_and_absolute_floors(): assert demand_cost(100,25,10,.75,80,90)==900
@pytest.mark.parametrize('v',[-1,float('nan'),float('inf'),True])
def test_invalid_value(v):
    with pytest.raises(ValueError): normalize({'kwh':v})
def test_unknown_not_zero(): assert normalize({})['kwh'] is None and normalize({'kwh':0})['kwh']==0
def test_pf():
    with pytest.raises(ValueError): normalize({'pf':1.1})
def test_months_only_confirmed_and_in_period():
    b=lambda m,k,c=True:{'confirmed':c,'data':normalize({'month':m,'kwh':k,'payable':100})}
    a=analyze([b('2025-04',100),b('2025-05',200,False),b('2025-03',900)],['2025-04','2025-05'])
    assert a['total_kwh']==100 and a['missing_months']==['2025-05'] and a['epi_screening'] is None
def test_mixed_units_no_false_demand_warning():
    a=analyze([{'confirmed':True,'data':normalize({'month':'2025-01','contract_demand':2250,'recorded_demand':2400,'billed_demand':2500})}],['2025-01'])
    assert a['findings']==[]
def test_multiple_accounts_no_aggregation():
    b=lambda m,a:{'confirmed':True,'data':normalize({'month':m,'account':a,'kwh':100,'payable':200})}
    a=analyze([b('2025-01','A'),b('2025-02','B')],['2025-01','2025-02'],10)
    assert a['total_kwh'] is None and a['total_payable'] is None and not a['complete']
def test_tariff_match():
    b=normalize({'month':'2025-05','provider':'BESCOM','tariff':'HT2B','demand_unit':'kVA','contract_demand':7000,'recorded_demand':5509,'demand_charge':2331000})
    r={'id':'x','provider':'bescom','tariff':'ht2b','unit':'kVA','start':'2025-04','end':'2025-06','rate':370,'floor':.9,'approved':True,'source':'sample verified order'}
    assert verify_demand(b,[r])['status']=='matched'
    assert verify_demand(b,[r,r])['status']=='unverified'
    assert verify_demand(b,[{**r,'start':'2026-04'}])['status']=='unverified'
    assert verify_demand(b,[{**r,'historical_required':True}])['status']=='unverified'
    assert verify_demand({**b,'demand_charge':1},[r])['status']=='review'
def test_local_bescom():
    b=extract_text('BESCOM Contract Demand (KVA) 7000 Recorded Demand (KVA) 5509 Billing Demand (KVA) 6300 Wheeling Energy 1800000 Net Payable Amount 7,086,929.00')
    assert b['wheeling_kwh']==1800000 and b['recorded_demand']==5509 and b['payable']==7086929
    assert b['kwh'] is None
def test_noida_mixed_units():
    b=extract_text('UPPCL Sanction Load : 2250 kW Billed Demand : 2400 Tariff : HV1 PV Commercial')
    assert b['contract_demand']==2250 and b['demand_unit'] is None
def test_excel_import():
    path=Path(__file__).resolve().parents[1]/'app/energy/template.xlsx'
    w=load_workbook(path); w['1_Project_Site']['D6']='Unit test building'; f=io.BytesIO(); w.save(f)
    result=parse_workbook(f.getvalue()); assert len(result)==12
    assert any(c['value']=='Unit test building' and not c['template_value'] for row in result['1_Project_Site'] for c in row)
    assert not any(isinstance(c['value'],str) and c['value'].startswith('=IFERROR') for rows in result.values() for row in rows for c in row)

@pytest.mark.parametrize('principal,query', [({'role':'client','id':'c'},{'id':'a','client_id':'c'}),({'role':'auditor','id':'b','auditor_status':'approved'},{'id':'a','auditor_id':'b'}),({'role':'admin','id':'d'},{'id':'a'})])
def test_object_access(principal,query):
    from app.energy.policy import audit_filter
    assert audit_filter('a',principal)==query
@pytest.mark.parametrize('principal',[{'role':'reviewer','id':'r'},{'role':'auditor','id':'r','auditor_status':'pending'},{'role':'auditor','id':'r','auditor_status':'suspended'},{'role':'client'}])
def test_denied_access(principal):
    from app.energy.policy import audit_filter
    with pytest.raises(PermissionError): audit_filter('a',principal)
def test_corrupted_pdf_amount_is_not_inferred():
    b=extract_text('BESCOM\nDemand Charges: 5,220.00 KVA at Rs 370.00 per kVA 1.931 400 00')
    assert b['demand_charge'] is None

def test_extended_bill_fields_and_signed_tod():
    b=normalize({'month':'2025-05','sanctioned_kw':2250,'contract_kva':2400,'net_grid_kwh':178875,'bill_number':'B001','load_factor':.5,'tod':[{'label':'off peak','start':'22:00','end':'06:00','unit':'kWh','units':'3000','adjustment':'-1.50'}]})
    assert b['sanctioned_kw']==2250 and b['contract_kva']==2400 and b['demand_unit'] is None
    assert b['bill_number']=='B001' and b['tod'][0]['adjustment']==-1.5 and b['tod'][0]['units']==3000

def test_tod_rejects_unknown_fields():
    with pytest.raises(ValueError): normalize({'tod':[{'label':'peak','units':1,'$bad':1}]})
