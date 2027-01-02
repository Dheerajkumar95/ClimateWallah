"""Conservative PDF text fallback. Regex values are drafts, never verified."""
import re
from .engine import normalize

def extract_text(text):
    t='\n'.join(' '.join(line.split()) for line in text.splitlines()); d={}
    def number(pattern):
        m=re.search(pattern,t,re.I|re.M)
        return float(m.group(1).replace(',','')) if m else None
    def string(pattern):
        m=re.search(pattern,t,re.I|re.M); return m.group(1).strip() if m else None
    for pattern,name in [(r'BESCOM|Bangalore\s+Electricity\s+Supply','BESCOM'),(r'TANGEDCO|TamilNadu Generation','TANGEDCO'),(r'BSES\s+Rajdhani|Team BRPL','BSES Rajdhani'),(r'Tata Power','Tata Power'),(r'MAHARASHTRA STATE ELECTRICITY DISTRIBUTION|MSEDCL','MSEDCL'),(r'Torrent Power','Torrent Power'),(r'UPPCL|uppcl\.org|PASCHIMANCHAL','PVVNL'),(r'DLF LTD','DLF')]:
        if re.search(pattern,t,re.I): d['provider']=name; break
    n=r'([\d,]+(?:\.\d+)?)(?![\d,.])'
    if d.get('provider')=='BESCOM':
        d.update(contract_demand=number(r'Contract Demand[ \t]*\(KVA\)[ \t]*' +n),recorded_demand=number(r'Recorded Demand[ \t]*\(KVA\)[ \t]*' +n),billed_demand=number(r'Billing Demand[ \t]*\(KVA\)[ \t]*' +n),demand_unit='kVA',wheeling_kwh=number(r'Wheeling Energy[ \t]+'+n),payable=number(r'Net Payable Amount[ \t]+'+n),tariff=string(r'Tariff\s+(1HT\w+)'),demand_charge=number(r'Demand Charges:[ \t]*[\d,.]+[ \t]*KVA[ \t]+at[ \t]+Rs[ \t]*[\d,.]+[ \t]+per[ \t]+kVA[ \t]*'+n+r'(?= *$)' ),css=number(r'Manual Cross Subsidy Charge\s*'+n))
    elif d.get('provider')=='TANGEDCO':
        d.update(contract_demand=number(r'Permitted MD\s*:\s*'+n),demand_unit='kVA',kwh=None,payable=number(r'Net Amount Payable[ \t]+'+n),tariff=string(r'Tariff App\. / Bld\.\s*(HT\s*[IVX]+)'))
        # Gross vs net grid purchases differ in open access bills; no kWh inference.
    elif d.get('provider')=='PVVNL':
        d.update(tariff=string(r'Tariff\s*:\s*(HV\s*\d+\s*PV\s*Commercial)'),contract_demand=number(r'Sanction Load\s*:\s*'+n),billed_demand=number(r'Billed Demand\s*:\s*'+n))
        # Explicitly unknown due to mixed kW/kVA.
    elif d.get('provider')=='Tata Power':
        d.update(contract_demand=number(r'Contract Demand\(kVA\):\s*'+n),recorded_demand=number(r'RMD\(kVA\):\s*'+n),billed_demand=number(r'BMD\(kVA\):\s*'+n),demand_unit='kVA',pf=number(r'Power Factor:\s*'+n),kwh=number(r'Total kWh\s*:\s*'+n),kvah=number(r'Total kVah\s*:\s*'+n))
    # Month labels are bill issue months on some providers, not consumption months.
    if d.get('provider')=='BESCOM':
        m=re.search(r'Net Consumption[ \t]+([\d,.]+)[ \t]+([\d,.]+)[ \t]+([\d,.]+)[ \t]+(0\.\d+|1\.0+)',t,re.I)
        if m:
            # The net reading is not necessarily gross consumption. Require explicit wheeling credit.
            if d.get('wheeling_kwh') is not None: d['kwh']=float(m.group(1).replace(',',''))+d['wheeling_kwh']
            d['kvah']=float(m.group(2).replace(',','')); d['pf']=float(m.group(4))
        d['account']=string(r'Account Number[ \t]*:[ \t]*(\d+)')
        d['meter']=string(r'Meter Readings for Meter ID[ \t]+(\d+)')
    if d.get('provider')=='TANGEDCO':
        d['account']=string(r'Service No\.[ \t]*(\d+)'); d['pf']=number(r'Power Factor[ \t]+'+n)
        d['kvah']=number(r'KVAH[ \t]+'+n+r'[ \t]+RKVAH')
        m=re.search(r'Demand Charges[ \t]+[\d.]+ per KVA[ \t]+([\d,.]+)[ \t]+([\d,.]+)',t,re.I)
        if m: d['billed_demand'],d['demand_charge']=[float(x.replace(',','')) for x in m.groups()]
        m=re.search(r'^Normal +([\d,.]+) +([\d,.]+) +\d+ +\d+ +([\d,.]+) +[\d,.]+ +[\d,.]+$',t,re.M)
        if m and float(m.group(1).replace(',',''))==d.get('contract_demand'): d['recorded_demand']=float(m.group(2).replace(',',''))
        d['kwh']=number(r'Consumption Summed[ \t]+'+n)
    if d.get('provider')=='Tata Power':
        d['meter']=string(r'Meter No\.[ \t]*:[ \t]*(\w+)'); d['tariff']=string(r'Tari(?:ff)? Category[ \t]*:[ \t]*(LT II\(C\))')
    if d.get('provider')=='MSEDCL':
        d.update(contract_demand=number(r'Contract Demand[ \t]*\(KVA\)[ \t]*:[ \t]*'+n),demand_unit='kVA',pf=number(r'Billed PF[ \t]*:[ \t]*'+n),tariff=string(r'Tariff[ \t]*:[ \t]*(158[ \t]+HT-II)'),account=string(r'Consumer No\.[ \t]*:[ \t]*(\d+)'))
        m=re.search(r'Total Consumption[ \t]+([\d,.]+)[ \t]+([\d,.]+)[ \t]+[\d,.]+[ \t]+[\d,.]+[ \t]+[\d,.]+[ \t]+([\d,.]+)',t,re.I)
        if m: d['kwh'],d['kvah'],d['recorded_demand']=[float(x.replace(',','')) for x in m.groups()]
    if d.get('provider')=='BSES Rajdhani':
        d.update(recorded_demand=number(r'MDI[ \t]*:[ \t]*'+n),pf=number(r'Power Factor[ \t]*:[ \t]*'+n),account=string(r'CA No\.[ \t]*:[ \t]*(\d+)'))
    # Prevent corrupted OCR/text-order values from becoming a confirmed record.
    return normalize(d)

def extract_local(raw):
    import fitz
    with fitz.open(stream=raw,filetype='pdf') as doc:
        if len(doc)>40: raise ValueError('Too many pages')
        return extract_text('\n'.join(p.get_text(sort=True) for p in doc))
