"""Deterministic energy audit primitives. Unknown values never become zero."""
from decimal import Decimal
from datetime import date
import math, re, io, json, zipfile
from openpyxl import load_workbook

FIELDS = ('provider','tariff','account','meter','month','contract_demand','recorded_demand','billed_demand','demand_unit','kwh','kvah','wheeling_kwh','pf','energy_charge','demand_charge','css','payable','tod','bill_number','bill_date','due_date','period_start','period_end','customer_name','issuer','supply_voltage','supply_type','sanctioned_kw','contract_kva','net_grid_kwh','electricity_duty','fuel_adjustment','wheeling_charge','excess_demand_penalty','low_pf_surcharge','late_fee','rebate','arrears','load_factor','meter_multiplier')
NUMERIC = set(FIELDS[5:8]) | set(FIELDS[9:17]) | set(FIELDS[27:])
TEXT_FIELDS = set(FIELDS)-NUMERIC-{'demand_unit','tod'}

def months(start, count=12):
    if not isinstance(start,str) or not re.fullmatch(r'\d{4}-(0[1-9]|1[0-2])',start): raise ValueError('Invalid month')
    y,m=map(int,start.split('-')); date(y,m,1)
    if y<1900 or y>9998 or not 1<=count<=120 or y+(m-1+count-1)//12>9999: raise ValueError('Invalid period')
    return [f'{y+(m-1+i)//12:04d}-{(m-1+i)%12+1:02d}' for i in range(count)]

def amount(v):
    if v is None or v=='': return None
    if isinstance(v,bool): raise ValueError('Invalid number')
    n=float(v)
    if not math.isfinite(n) or n<0: raise ValueError('Expected finite nonnegative number')
    return n

def demand_cost(contract, recorded, rate, floor, historical_floor=0, absolute_floor=0):
    c,r,p,f,h,a=map(lambda x:Decimal(str(x)),(contract,recorded,rate,floor,historical_floor,absolute_floor))
    if not all(x.is_finite() for x in (c,r,p,f,h,a)) or min(c,r,p,f,h,a)<0 or f>1: raise ValueError('Invalid demand rule')
    return float(max(c*f,r,h,a)*p)

def normalize(data):
    if not isinstance(data,dict): raise ValueError('Expected bill data object')
    out={k:data.get(k) for k in FIELDS}
    for k in NUMERIC: out[k]=amount(out[k])
    if out['pf'] is not None and out['pf']>1: raise ValueError('Power factor must be 0–1')
    if out['month']: months(out['month'],1)
    if out['demand_unit']=='': out['demand_unit']=None
    if out['demand_unit'] not in (None,'kW','kVA'): raise ValueError('Invalid demand unit')
    for k in TEXT_FIELDS:
        if out[k] is not None and (not isinstance(out[k],str) or len(out[k])>250): raise ValueError('Invalid text field')
    if out['tod'] is not None and not isinstance(out['tod'],list): raise ValueError('Invalid TOD data')
    if out['load_factor'] is not None and out['load_factor']>1: raise ValueError('Load factor must be 0–1')
    if out['tod'] is not None:
        if len(out['tod'])>24: raise ValueError('Too many TOD slots')
        for slot in out['tod']:
            if not isinstance(slot,dict): raise ValueError('Invalid TOD slot')
            if set(slot)-{'label','units','adjustment','start','end','unit'}: raise ValueError('Unsupported TOD field')
            for key in ('label','start','end','unit'):
                if slot.get(key) is not None and (not isinstance(slot[key],str) or len(slot[key])>80): raise ValueError('Invalid TOD label')
            slot['units']=amount(slot.get('units'))
            if slot.get('adjustment') in (None,''): slot['adjustment']=None
            else:
                if isinstance(slot['adjustment'],bool) or not math.isfinite(float(slot['adjustment'])): raise ValueError('Invalid TOD rate')
                slot['adjustment']=float(slot['adjustment'])
    return out

def analyze(bills, expected, area=None):
    confirmed=[b['data'] for b in bills if b.get('confirmed') and b['data'].get('month') in expected]
    covered={b['month'] for b in confirmed}
    findings=[]
    for b in confirmed:
        c,r,bd=b['contract_demand'],b['recorded_demand'],b['billed_demand']
        if c and r is not None and b.get('demand_unit') and r/c<.75:
            findings.append({'month':b['month'],'type':'Demand review','detail':'Recorded demand below 75% of comparable contract demand; investigate annual peak and tariff floor before reducing contract.'})
        if b.get('demand_unit') and bd is not None and r is not None and bd>r:
            findings.append({'month':b['month'],'type':'Billing floor','detail':'Billed demand exceeds recorded demand; verify applicable minimum demand rule.'})
        if b['pf'] is not None and b['pf']<.9: findings.append({'month':b['month'],'type':'Power factor','detail':'Low PF screening flag; verify tariff and investigate electrical system.'})
        if b['wheeling_kwh']: findings.append({'month':b['month'],'type':'Open access','detail':'Request supplier invoice and settlement statement before calculating total procurement savings.'})
    def total(k):
        vals=[b[k] for b in confirmed]; return sum(vals) if vals and all(v is not None for v in vals) else None
    kwh=total('kwh'); complete=set(expected).issubset(covered)
    accounts={b['account'] for b in confirmed if b.get('account')}
    if len(accounts)>1:
        findings.append({'month':'Multiple','type':'Account mismatch','detail':'More than one account in a single-connection audit. Separate and reconcile before aggregating.'})
        kwh=None; complete=False
    return {'confirmed_bills':len(confirmed),'missing_months':sorted(set(expected)-covered),'total_kwh':kwh,'total_payable':total('payable') if len(accounts)<=1 else None,'complete':complete,'epi_screening': kwh/area if complete and kwh is not None and area and len(confirmed)==len(expected) else None,'findings':findings}

def parse_workbook(raw):
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        if sum(i.file_size for i in z.infolist())>25_000_000 or len(z.infolist())>500: raise ValueError('Workbook too large')
    w=load_workbook(io.BytesIO(raw),read_only=False,data_only=False,keep_links=False)
    template=load_workbook(__import__('pathlib').Path(__file__).with_name('template.xlsx'),read_only=False,data_only=False)
    if w.sheetnames!=template.sheetnames: raise ValueError('Use the supplied workbook template')
    result={}
    for s in w:
        if s.title.startswith('0_'): continue
        if s.max_row>500 or s.max_column>50: raise ValueError('Sheet exceeds supported dimensions')
        t=template[s.title]; rows=[]
        for row in s:
            cells=[]
            for c in row:
                is_input=t[c.coordinate].fill.fgColor.type=='rgb' and t[c.coordinate].fill.fgColor.rgb in ('FFFFF2CC','FFF2F2F2')
                if (c.value is None and not is_input) or c.data_type=='f': continue
                v=c.value if c.value is None or isinstance(c.value,(str,int,float,bool)) else str(c.value)
                sample=t[c.coordinate].value==c.value and c.row>4
                cells.append({'cell':c.coordinate,'value':v,'template_value':sample,'input':t[c.coordinate].fill.fgColor.type=='rgb' and t[c.coordinate].fill.fgColor.rgb in ('FFFFF2CC','FFF2F2F2')})
            if cells: rows.append(cells)
        result[s.title]=rows
    w.close(); template.close(); return result
