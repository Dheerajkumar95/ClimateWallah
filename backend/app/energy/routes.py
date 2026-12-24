import io, uuid, re, os, secrets, asyncio
from datetime import datetime, timezone
from html import escape
from fastapi import APIRouter, Depends, HTTPException, UploadFile, File, Form
from fastapi.responses import StreamingResponse, FileResponse
from pydantic import BaseModel, Field, EmailStr
from pymongo.errors import DuplicateKeyError
from motor.motor_asyncio import AsyncIOMotorGridFSBucket
from database import db
from app.services import draft_assignment as drafts, reassignment
from app.services.plans import paid, reserve, policy, release_failed, requires_plan
from portal_auth import require_role, require_role_write
from auth import hash_password
from email_service import send_email
from demo_guard import demo_tags, block_demo_external, require_same_demo_scope
from .engine import months, normalize, analyze, parse_workbook
from .extract import extract_pdf
from reportlab.platypus import SimpleDocTemplate, Paragraph, Spacer, Table, TableStyle
from reportlab.lib import colors
from reportlab.lib.styles import getSampleStyleSheet
router=APIRouter(prefix='/api/energy',tags=['Energy audit'])
read=require_role('client','auditor','admin'); write=require_role_write('client','auditor','admin')
client_write=require_role_write('client'); admin_write=require_role_write('admin'); auditor_write=require_role_write('auditor')
bucket=AsyncIOMotorGridFSBucket(db,bucket_name='energy_files')
def uid(): return str(uuid.uuid4())
def now(): return datetime.now(timezone.utc).isoformat()
def fail(msg,code=400): raise HTTPException(code,msg)
async def access(id,u,projection=None):
    from .policy import audit_filter
    try: query=audit_filter(id,u)
    except PermissionError: fail('Audit access denied',403)
    a=await db.energy_audits.find_one({**query, "status": {"$ne": "deleted"}},projection or {'_id':0})
    if not a: fail('Audit not found',404)
    return a
async def log(id,u,event,**details):
    audit=await db.energy_audits.find_one({'id':id},{'is_demo':1,'demo_batch_id':1})
    await db.energy_events.insert_one({**demo_tags(audit or u),'id':uid(),'audit_id':id,'actor_id':u['id'],'actor_name':u.get('name') or u.get('role','Project team').title(),'actor_role':u.get('role'),'event':event,'details':details,'created_at':now()})
async def notify(a,u,title):
    target=a.get('auditor_id') if u['role']=='client' else a['client_id']
    if target: await db.notifications.insert_one({**demo_tags(a),'id':uid(),'key':uid(),'user_id':target,'title':title,'message':title,'read':False,'created_at':now()})
    if target and os.getenv('ENERGY_EMAIL_NOTIFICATIONS','true').lower()=='true':
        recipient=await db.users.find_one({'id':target},{'email':1})
        if recipient and recipient.get('email'): await send_email(recipient['email'],'ClimateWallah: '+title,title+' — sign in to view the audit.','<p>'+escape(title)+'</p><p>Sign in to view the audit.</p>')
class Create(BaseModel):
    building_id:str|None=None
    name:str=Field(min_length=2,max_length=150); city:str=Field(min_length=2,max_length=100); address:str=Field(default='',max_length=500); start:str; area:float|None=Field(default=None,gt=0)
class Assignment(reassignment.AssignmentIntent):
    auditor_id:str
    instructions:str = Field(default="", max_length=1000)
class BillEdit(BaseModel):
    data:dict
    sha256:str|None=None
    revision:int|None=Field(default=None,ge=0)
class Message(BaseModel): text:str=Field(min_length=1,max_length=4000)
class RequestDocs(BaseModel): months:list[str]=Field(max_length=24); reason:str=Field(min_length=1,max_length=2000)
class Slots(BaseModel): slots:list[str]=Field(min_length=1,max_length=10); purpose:str=Field(min_length=1,max_length=1000)
class Choice(BaseModel): slot:str
class Auditor(BaseModel): name:str=Field(min_length=2,max_length=150); email:EmailStr; qualification:str=Field(min_length=2,max_length=500); credential:str=Field(default='',max_length=150)
@router.get('/audits')
async def listing(u=Depends(read)):
    q={} if u['role']=='admin' else {'client_id' if u['role']=='client' else 'auditor_id':u['id']}
    if u['role']=='auditor' and u.get('auditor_status')!='approved': return []
    q['status'] = {'$ne': 'deleted'}
    rows = await db.energy_audits.find(q, {'_id':0, 'workbook':0, 'form':0, 'analysis_generation':0,'audit_members':0,'access_history':0,'assignment_history':0}).sort('created_at', -1).to_list(200)
    if u['role'] == 'client':
        candidates = [row['id'] for row in rows if row.get('status') == 'draft' and not row.get('auditor_id')]
        protected = set(await db.payment_orders.distinct('project_id', payment_filter(candidates))) if candidates else set()
        for row in rows:
            row['can_delete'] = (row['id'] not in protected and row.get('status') == 'draft'
                                 and not any(row.get(key) for key in LOCK_FIELDS)
                                 and all((row.get(key) or {}).get('status') in FREE_STATES for key in ('payment', 'review_payment'))
                                 and row.get('payment_status') in FREE_STATES)
    return rows


LOCK_FIELDS = ('auditor_id', 'submitted_at', 'latest_review_id', 'review_completed_at',
               'finalized_at', 'paid_at', 'payment_id')
FREE_STATES = [None, 'unpaid', 'free', 'failed', 'cancelled', 'expired', 'not_required']


def payment_filter(ids):
    return {'project_id': {'$in': ids}, 'status': {'$nin': ['failed', 'cancelled', 'expired']}}


class DeleteDraft(BaseModel):
    confirmation: str


@router.delete('/audits/{id}')
async def delete_draft(id: str, data: DeleteDraft, u=Depends(client_write)):
    if data.confirmation != 'DELETE':
        fail('Type DELETE to confirm.', 422)
    await access(id, u, {'id': 1})
    if await db.payment_orders.find_one(payment_filter([id]), {'_id': 1}):
        fail('This audit has a payment record and cannot be deleted.', 409)
    # Match the current lifecycle in the write, even if the portfolio was opened hours ago.
    query = {'id': id, 'client_id': u['id'], 'status': 'draft',
             **{key: None for key in LOCK_FIELDS},
             **{key: {'$in': FREE_STATES} for key in ('payment_status', 'payment.status', 'review_payment.status')},
             'analysis_generation.state': {'$ne': 'generating'}}
    stamp = now()
    result = await db.energy_audits.update_one(query, {'$set': {
        'status': 'deleted', 'deleted_at': stamp, 'deleted_by': u['id'], 'updated_at': stamp}})
    if not result.modified_count:
        fail('Only unassigned, unpaid drafts without a running analysis can be deleted. Refresh your portfolio.', 409)
    return {'id': id, 'status': 'deleted'}


@router.post('/audits')
async def create(p:Create,u=Depends(client_write)):
    try: expected=months(p.start)
    except ValueError: fail('Choose a valid starting month')
    values=p.model_dump()
    if p.building_id:
        b=await db.energy_buildings.find_one({'id':p.building_id,'client_id':u['id']},{'_id':0})
        if not b: fail('Building not found',404)
        for k in ('name','city','address','area'): values[k]=b.get(k)
    a={**values,**demo_tags(u),'id':uid(),'client_id':u['id'],'auditor_id':None,'expected':expected,'created_at':now(),'status':'draft'}
    await db.energy_audits.insert_one(a.copy()); await log(a['id'],u,'Audit created'); return a
@router.get('/audits/{id}')
async def detail(id:str,u=Depends(read),include_messages:bool=True):
    from .team_access import scoped, shared_detail
    a = await scoped(id,u)
    if 'shared_access' in a:
        return await shared_detail(a)
    a.pop('audit_members',None)
    a.pop('access_history',None)
    if u['role']!='admin':
        a.pop('assignment_history',None)
    collections={"bills":db.energy_bills,"requests":db.energy_requests,"visits":db.energy_visits}
    *rows,rules=await asyncio.gather(
        *(col.find({"audit_id":id},{"_id":0}).sort("created_at",1).to_list(300) for col in collections.values()),
        db.energy_tariffs.find({"approved":True},{"_id":0}).to_list(1000))
    a.update(zip(collections,rows))
    # Older clients expect a text-only discussion in detail. New clients load the feed on demand.
    if include_messages:
        a['messages']=await db.energy_messages.find({'audit_id':id,'kind':{'$in':[None,'Message']}},
            {'_id':0,'file_id':0}).sort('created_at',1).to_list(300)
    a['analysis']=analyze(a['bills'],a['expected'],a.get('area'))
    for b in a['bills']:
        b.setdefault('revision',0)
        if b.get('confirmed'): b['demand_verification']=verify_demand(b['data'],rules)
    from .workflow import enrich_detail
    result=await enrich_detail(a,rules)
    result.pop('analysis_generation',None)
    return result
@router.get('/template')
async def template(u=Depends(read)):
    return FileResponse(__import__('pathlib').Path(__file__).with_name('template.xlsx'),filename='Building_Simulation_Data_Collection_Template.xlsx')
@router.post('/audits/{id}/workbook')
async def workbook(id:str,file:UploadFile=File(...),u=Depends(client_write)):
    audit=await access(id,u)
    if audit.get('workflow_version',1)>=2: fail('Use the building-data steps for this audit; Excel import is not available',409)
    raw=await file.read(5_000_001)
    if len(raw)>5_000_000: fail('Workbook exceeds 5 MB',413)
    try: data=await asyncio.to_thread(parse_workbook,raw)
    except Exception: fail('Invalid workbook or template')
    await db.energy_audits.update_one({'id':id},{'$set':{'workbook':data}})
    from .workflow import mark_inputs_changed
    await mark_inputs_changed(id,u)
    await log(id,u,'workbook imported'); return {'sheets':len(data)}
@router.post('/audits/{id}/bills')
async def upload(id:str,month:str=Form(...),consent:bool=Form(False),file:UploadFile=File(...),u=Depends(write)):
    from .team_access import scoped, BILLS
    a=await scoped(id,u,BILLS,True)
    if consent:
        block_demo_external(u, 'External AI extraction')
        block_demo_external(a, 'External AI extraction for demonstration data')
        if u['id'] != a['client_id']:
            fail('Only the audit owner can allow external bill processing.',403)
    try: months(month,1)
    except ValueError: fail('Invalid month')
    if not re.fullmatch(r'\d{4}-\d{2}',month): fail('Invalid month')
    if month not in a['expected'] and not await db.energy_requests.find_one({'audit_id':id,'months':month}): fail('Month is outside audit or requested period')
    raw=await file.read(10_000_001)
    if len(raw)>10_000_000: fail('Bill exceeds 10 MB',413)
    if not raw.startswith(b'%PDF-'): fail('Only PDF files supported')
    import hashlib
    digest=hashlib.sha256(raw).hexdigest(); bid=uid()
    if await db.energy_bills.find_one({'audit_id':id,'$or':[{'sha256':digest},{'month':month}]}): fail('Bill or month already exists',409)
    # Reserve the selected period before potentially slow extraction. A concurrent
    # period edit predicates on this flag; either it wins first or the upload does.
    reserved=await db.energy_audits.update_one({'id':id,'start':a.get('start'),'expected':a.get('expected',[])},
        {'$set':{'bill_period_locked':True}})
    if not reserved.matched_count: fail('The audit period changed while this upload was starting. Reload the monthly bill list.',409)
    data=None; status='manual entry required'
    if consent:
        try: data=await extract_pdf(raw); status='review extraction' if data else 'AI not configured'
        except Exception: status='AI extraction failed; manual entry required'
    if data is None:
        try:
            from .local_extract import extract_local
            data=await asyncio.to_thread(extract_local,raw)
            if data.get('provider'): status='Local extraction — review required'
        except Exception: data=normalize({})
    if not isinstance(data,dict): data=normalize({})
    if data.get('month') and data['month']!=month: status='Billing month mismatch; verify before confirming'
    await scoped(id,u,BILLS,True)
    file_id=await bucket.upload_from_stream(bid,raw,metadata={'audit_id':id,**demo_tags(a)})
    b={**demo_tags(a),'id':bid,'audit_id':id,'month':month,'data':data,'confirmed':False,'revision':0,'sha256':digest,'file_id':str(file_id),'filename':(file.filename or 'electricity-bill.pdf')[:200],'extraction_status':status,'created_at':now()}
    try: await db.energy_bills.insert_one(b.copy())
    except DuplicateKeyError:
        await bucket.delete(file_id); fail('Bill or month already exists',409)
    from .workflow import mark_inputs_changed
    await mark_inputs_changed(id,u)
    await log(id,u,'Electricity bill uploaded',month=month,bill_id=bid,after={'file':b['filename']}); await notify(a,u,'New electricity bill uploaded'); return b
@router.get('/audits/{id}/bills/{bid}/file')
async def original(id:str,bid:str,u=Depends(read)):
    from .team_access import scoped, BILLS
    await scoped(id,u,BILLS); b=await db.energy_bills.find_one({'audit_id':id,'id':bid})
    if not b: fail('Bill not found',404)
    from bson import ObjectId
    f=await bucket.open_download_stream(ObjectId(b['file_id'])); return StreamingResponse(io.BytesIO(await f.read()),media_type='application/pdf',headers={'Content-Disposition':'attachment; filename="electricity-bill.pdf"','X-Content-Type-Options':'nosniff'})
@router.put('/audits/{id}/bills/{bid}')
async def confirm(id:str,bid:str,p:BillEdit,u=Depends(write)):
    from .team_access import scoped, BILLS
    audit=await scoped(id,u,BILLS,True)
    b=await db.energy_bills.find_one({'id':bid,'audit_id':id})
    if not b: fail('Bill not found',404)
    if (audit.get('workflow_version',1)>=2 and not p.sha256) or (p.sha256 and p.sha256!=b.get('sha256')):
        fail('The uploaded bill changed. Reload its current extracted values before confirming.',409)
    if (audit.get('workflow_version',1)>=2 and p.revision is None) or (p.revision is not None and p.revision!=b.get('revision',0)):
        fail('This bill was edited in another window. Reload and review the latest saved values before confirming.',409)
    try: data=normalize(p.data)
    except (TypeError,ValueError): fail('Invalid bill data')
    if data['month']!=b['month'] or not data['provider'] or not data['provider'].strip(): fail('Confirm provider and matching consumption month')
    if audit.get('workflow_version',1)>=2 and (not data.get('account') or not data['account'].strip() or data.get('kwh') is None or data.get('payable') is None):
        fail('Confirm the consumer account, energy (kWh) and bill amount; use zero only when the bill explicitly shows zero')
    query={'id':bid,'audit_id':id,'sha256':b['sha256']}
    if 'revision' in b: query['revision']=b['revision']
    else: query['revision']={'$exists':False}
    changed=await db.energy_bills.update_one(query,{'$set':{'data':data,'confirmed':True,'confirmed_by':u['id'],'confirmed_at':now()},'$inc':{'revision':1}})
    if not changed.matched_count: fail('The uploaded bill changed. Reload before confirming.',409)
    from .workflow import mark_inputs_changed
    if not b.get('confirmed') or b.get('data')!=data:
        await mark_inputs_changed(id,u)
    await log(id,u,'Electricity bill confirmed',month=b['month'],bill_id=bid,before=b.get('data',{}),after=data); return {'ok':True}
@router.put('/audits/{id}/draft-work')
async def draft_work(id:str, data:drafts.DraftAction, u=Depends(write)):
    audit = await access(id,u)
    patch = await drafts.update_draft(audit,u,data,energy=True)
    await log(id,u,{"request_expert":"Expert assistance requested","reply":"Client supplied information"}.get(
        data.action,"Draft " + data.action.replace("_"," ")))
    return patch


@router.post('/audits/{id}/submit')
async def submit(id:str,u=Depends(require_role_write('client','auditor'))):
    a=await access(id,u)
    if a['status']!='draft': fail('Audit already submitted',409)
    drafts.check_handoff(a,'auditor_id')
    if u['role']=='auditor':
        drafts.require_submission(a,u,'auditor_id','auditor_edit')
    if a.get('workflow_version',1)>=2:
        from .workflow import assert_ready
        bills=await db.energy_bills.find({'audit_id':id},{'_id':0}).to_list(300)
        await assert_ready(a,bills)
    from app.services.pricing_service import require_client_fee
    await require_client_fee(a, u, energy=True, expert=False)
    guard = {k:a.get(k) for k in ('id','status','auditor_id','access_version','updated_at','draft_submit')}
    changed=await db.energy_audits.update_one(guard,{'$set':{
        'status':'assigned' if a.get('auditor_id') else 'submitted',
        'auditor_edit':False,'draft_authorized':False,
        'submitted_at':now(),'submitted_by':u['id'],'updated_at':now(),'draft_stage':'','draft_submit':False}})
    if not changed.modified_count: fail('Audit already submitted',409)
    if a.get('auditor_id'):
        await drafts.alert(a,a['client_id'] if u['role']=='auditor' else a['auditor_id'],'Audit submitted for review')
    await log(id,u,'Audit submitted'); return {'ok':True}
@router.get('/auditors')
async def auditors(u=Depends(require_role('admin'))):
    rows = await db.users.find({'role':'auditor'},{'_id':0,'password_hash':0,'payout_profile':0}).to_list(200)
    groups = db.energy_audits.aggregate([
        {'$match':{'status':{'$in':ACTIVE_AUDITS},'auditor_id':{'$in':[r['id'] for r in rows]}}},
        {'$group':{'_id':'$auditor_id','count':{'$sum':1}}}])
    counts = {g['_id']:g['count'] async for g in groups}
    for row in rows:
        row['active_assignments'] = counts.get(row['id'],0)
    return rows
@router.post('/auditors')
async def add_auditor(p:Auditor,u=Depends(admin_write)):
    email=str(p.email).lower()
    if await db.admins.find_one({'email':email}) or await db.users.find_one({'email':email}): fail('Email already registered',409)
    a={**p.model_dump(),'email':email,'id':uid(),'public_id':'AUD-'+secrets.token_hex(5).upper(),'role':'auditor','active':True,'auditor_status':'pending','email_verified':False,'password_hash':hash_password(secrets.token_urlsafe(32)),'created_at':now()}
    try: await db.users.insert_one(a)
    except DuplicateKeyError: fail('Email already registered',409)
    return {'id':a['id'],'public_id':a['public_id'],'note':'Verify credentials before approval. Use existing password recovery to set password.'}
@router.post('/auditors/{id}/approve')
async def approve(id:str,u=Depends(admin_write)):
    a=await db.users.find_one({'id':id,'role':'auditor'})
    if not a: fail('Auditor not found',404)
    if not a.get('credential'): fail('Professional credential required before approval')
    if a.get('registration_source')=='self' and (not a.get('email_verified') or not await db.energy_credentials.find_one({'auditor_id':id,'kind':{'$in':['qualification','accreditation']}})): fail('Verified email and qualification/accreditation document required')
    await db.users.update_one({'id':id},{'$set':{'auditor_status':'approved','requires_subscription':True,'approved_by':u['id'],'approved_at':now()}})
    sent=await send_email(a['email'],'ClimateWallah auditor account approved','Use the portal Forgot password option to set your password. Auditor ID: '+a['public_id'],'<p>Use the portal Forgot password option to set your password.</p>'); return {'email_sent':sent}
ACTIVE_AUDITS = ['draft','assigned','under_review','changes_requested']

@router.post('/audits/{id}/assign')
async def assign(id:str,p:Assignment,u=Depends(admin_write)):
    a=await access(id,u)
    replacing = reassignment.validate_intent(a,'auditor_id',p)
    draft = a['status']=='draft'
    if draft and not replacing:
        drafts.require_assignment(a,'auditor_id')

    auditor=await db.users.find_one({'id':p.auditor_id,'role':'auditor','auditor_status':'approved','active':True})
    if not auditor: fail('Approved auditor required')
    require_same_demo_scope(a, auditor)
    if a.get('auditor_id')==p.auditor_id: fail('This auditor is already assigned',409)
    settings=await policy()
    if requires_plan(auditor, settings):
        from marketplace import _subscription_state
        if not _subscription_state({**auditor, "requires_subscription": True})["active"]:
            fail("Auditor subscription inactive",409)
    active = await db.energy_audits.count_documents({'auditor_id':p.auditor_id,'status':{'$in':ACTIVE_AUDITS}})
    if active >= int(auditor.get('max_workload') or 5) or auditor.get('available') is False:
        fail('Auditor is unavailable or at capacity.',409)
    if replacing:
        return await reassignment.transfer(a,auditor,p,u,settings,energy=True)
    reservation = await reserve(auditor,id,settings)
    guard = {k:a.get(k) for k in ('id','status','auditor_id','draft_authorized','expert_request','updated_at','assignment_version')}
    fields = {'auditor_id':p.auditor_id,'auditor_edit':draft,'status':'draft' if draft else 'assigned',
              'draft_stage':'In progress' if draft else '', 'draft_submit':False,
              'assignment':{'instructions':p.instructions.strip()},'assigned_at':now(),'updated_at':now()}
    assigned = await db.energy_audits.update_one(guard,{'$set':fields,'$inc':{'access_version':1,'assignment_version':1}})
    if not assigned.matched_count:
        await release_failed(reservation, id, auditor, db.energy_audits)
        fail('Audit changed. Refresh before assigning.',409)
    await log(id,u,'Auditor assigned',auditor_id=p.auditor_id,auditor_name=auditor.get('name'),previous_auditor_id=a.get('auditor_id'))
    if draft:
        await drafts.alert(a,p.auditor_id,'New audit draft assigned')
        await drafts.alert(a,a['client_id'],'Auditor assigned to draft')
        return {'ok':True}
    await notify({**a,'auditor_id':p.auditor_id},{'role':'client'},'New audit assigned'); await notify(a,u,'Energy auditor assigned'); return {'ok':True}
@router.post('/audits/{id}/messages')
async def message(id:str,p:Message,u=Depends(write)):
    from .room import post, room
    return await post(await room(id,u,True),u,p.text)
@router.post('/audits/{id}/requests')
async def request_docs(id:str,p:RequestDocs,u=Depends(auditor_write)):
    a=await access(id,u)
    if any(not re.fullmatch(r'\d{4}-(0[1-9]|1[0-2])',m) for m in p.months): fail('Choose valid months')
    if not p.reason.strip(): fail('Describe the information you need')
    record={**demo_tags(a),'id':uid(),'audit_id':id,'months':sorted(set(p.months)),'reason':p.reason.strip(),'created_at':now(),'status':'open','responses':[],'requested_by':u['id'],'requested_by_name':u.get('name')}
    await db.energy_requests.insert_one(record.copy())
    await log(id,u,'Additional information requested',request_id=record['id'],months=record['months'],message=record['reason'])
    await notify(a,u,'Additional audit information requested'); return {'ok':True,'id':record['id']}
@router.post('/audits/{id}/visits')
async def visit(id:str,p:Slots,u=Depends(auditor_write)):
    a=await access(id,u)
    try:
        for s in p.slots:
            d=datetime.fromisoformat(s)
            if not d.tzinfo or d<=datetime.now(timezone.utc): raise ValueError('Invalid slot')
    except (ValueError,AssertionError,TypeError): fail('Future timezone-aware dates required')
    if not a.get('auditor_id'): fail('Assigned auditor required')
    normalized=sorted({datetime.fromisoformat(s).astimezone(timezone.utc).isoformat() for s in p.slots})
    visit_id=uid()
    await db.energy_visits.insert_one({**demo_tags(a),'id':visit_id,'audit_id':id,'slots':normalized,'purpose':p.purpose,'status':'proposed','created_at':now()})
    await log(id,u,'Site visit proposed',visit_id=visit_id,purpose=p.purpose)
    await notify(a,u,'Site visit requested'); return {'ok':True}
@router.post('/audits/{id}/visits/{vid}/accept')
async def accept(id:str,vid:str,p:Choice,u=Depends(client_write)):
    a=await access(id,u)
    try:
        d=datetime.fromisoformat(p.slot)
        if not d.tzinfo or d<=datetime.now(timezone.utc): fail('Slot has expired',409)
    except ValueError: fail('Invalid slot')
    r=await db.energy_visits.update_one({'audit_id':id,'id':vid,'slots':p.slot,'status':'proposed'},{'$set':{'status':'confirmed','selected':p.slot}})
    if not r.modified_count: fail('Slot unavailable',409)
    await log(id,u,'Site visit confirmed',visit_id=vid,selected=p.slot)
    await notify(a,u,'Site visit confirmed'); return {'ok':True}
@router.get('/audits/{id}/report')
async def report(id:str,u=Depends(read)):
    a=await access(id,u)
    if a.get('workflow_version',1)>=2 or a.get('analysis_report_id'):
        from .workflow import generated_pdf
        return await generated_pdf(id,u)
    bills=await db.energy_bills.find({'audit_id':id},{'_id':0}).to_list(300); result=analyze(bills,a['expected'],a.get('area'))
    output=io.BytesIO(); styles=getSampleStyleSheet(); story=[Paragraph('ClimateWallah | Preliminary Energy Assessment',styles['Title']),Paragraph(escape(a['name']),styles['Heading2']),Paragraph('Not a statutory audit or official BEE certification. Confirmed input only. No payment required.',styles['Normal']),Spacer(1,12)]
    for key,val in result.items():
        if key!='findings': story.append(Paragraph(escape(f'{key}: {val if val is not None else "Not available"}'),styles['Normal']))
    rows=[['Month','kWh','Demand','Payable (INR)']]
    for b in sorted(bills,key=lambda x:x['month']):
        if b.get('confirmed') and b['month'] in a['expected']:
            d=b['data']; rows.append([b['month'],str(d.get('kwh') if d.get('kwh') is not None else '—'),str(d.get('recorded_demand') if d.get('recorded_demand') is not None else '—')+' '+str(d.get('demand_unit') or ''),str(d.get('payable') if d.get('payable') is not None else '—')])
    table=Table(rows,repeatRows=1); table.setStyle(TableStyle([('BACKGROUND',(0,0),(-1,0),colors.HexColor('#142033')),('TEXTCOLOR',(0,0),(-1,0),colors.white),('ROWBACKGROUNDS',(0,1),(-1,-1),[colors.white,colors.HexColor('#eff5f3')]),('BOTTOMPADDING',(0,0),(-1,-1),7),('TOPPADDING',(0,0),(-1,-1),7)])); story.extend([Spacer(1,12),table,Spacer(1,12)])
    for item in result['findings']: story.append(Paragraph(escape(f"{item['month']} | {item['type']}: {item['detail']}"),styles['Normal']))
    SimpleDocTemplate(output).build(story); output.seek(0); return StreamingResponse(output,media_type='application/pdf',headers={'Content-Disposition':'attachment; filename="energy-assessment.pdf"'})
@router.get('/auditor/notifications')
async def notices(u=Depends(require_role('auditor'))):
    return await db.notifications.find({'user_id':u['id']},{'_id':0}).sort('created_at',-1).to_list(100)
@router.post('/auditor/notifications/{id}/read')
async def mark_notice(id:str,u=Depends(auditor_write)):
    await db.notifications.update_one({'id':id,'user_id':u['id']},{'$set':{'read':True}}); return {'ok':True}

# Tariff versions are explicitly approved by administrator; no sample rates are pre-approved.
from typing import Literal
from .tariffs import verify_demand
class TariffRule(BaseModel):
    provider:str=Field(min_length=2,max_length=120); tariff:str=Field(min_length=1,max_length=120)
    unit:Literal['kW','kVA']; start:str; end:str; rate:float=Field(ge=0); floor:float=Field(ge=0,le=1)
    absolute_floor:float=Field(default=0,ge=0); historical_required:bool=False; source:str=Field(min_length=5,max_length=1000)
@router.get('/tariffs')
async def tariff_list(u=Depends(require_role('admin','auditor'))):
    return await db.energy_tariffs.find({}, {'_id':0}).sort('created_at',-1).to_list(300)
@router.post('/tariffs')
async def tariff_create(p:TariffRule,u=Depends(admin_write)):
    try: months(p.start,1); months(p.end,1)
    except ValueError: fail('Invalid effective period')
    if p.end<p.start: fail('Invalid effective period')
    r={**p.model_dump(),'id':uid(),'approved':True,'approved_by':u['id'],'created_at':now()}
    r['provider']=r['provider'].strip(); r['tariff']=r['tariff'].strip()
    if not r['provider'] or not r['tariff']: fail('Provider and tariff required')
    # Overlaps fail closed during matching, including concurrent inserts.
    for old in await db.energy_tariffs.find({'unit':p.unit,'approved':True}).to_list(1000):
        if old['provider'].casefold()==r['provider'].casefold() and old['tariff'].casefold()==r['tariff'].casefold() and old['start']<=r['end'] and r['start']<=old['end']: fail('Overlapping approved tariff period',409)
    await db.energy_tariffs.insert_one(r.copy()); return r

class WorkbookCell(BaseModel):
    sheet:str; cell:str; value:str|float|None
@router.patch('/audits/{id}/workbook')
async def edit_workbook(id:str,p:WorkbookCell,u=Depends(client_write)):
    a=await access(id,u); sheets=a.get('workbook',{})
    if a.get('workflow_version',1)>=2: fail('Use the building-data steps for this audit',409)
    if p.sheet not in sheets: fail('Worksheet not found',404)
    if isinstance(p.value,str) and len(p.value)>2000: fail('Value too long')
    target=next((c for row in sheets[p.sheet] for c in row if c['cell']==p.cell and c.get('input')),None)
    if not target: fail('Not an editable input cell',400)
    target['value']=p.value; target['template_value']=False
    await db.energy_audits.update_one({'id':id},{'$set':{'workbook':sheets}})
    from .workflow import mark_inputs_changed
    await mark_inputs_changed(id,u)
    await log(id,u,'workbook field edited'); return {'ok':True}

class ProfessionalReview(BaseModel):
    observations:str=Field(min_length=20,max_length=12000); scope:str=Field(min_length=10,max_length=2000); limitations:str=Field(min_length=5,max_length=2000); attested:bool=False
@router.post('/audits/{id}/professional-review')
async def professional_review(id:str,p:ProfessionalReview,u=Depends(auditor_write)):
    a=await access(id,u)
    if not p.attested or not u.get('credential'): fail('Explicit attestation and verified credential required')
    if a.get('status') not in {'assigned','under_review','changes_requested'}: fail('Start or resume the assigned audit review before issuing a professional review',409)
    bills=await db.energy_bills.find({'audit_id':id},{'_id':0}).to_list(300)
    result=analyze(bills,a['expected'],a.get('area'))
    if not result['complete']: fail('Confirm all 12 months and reconcile accounts first')
    from .workflow import assert_ready
    await assert_ready(a,bills)
    if await db.energy_requests.count_documents({'audit_id':id,'status':{'$ne':'resolved'}}): fail('Resolve the outstanding information requests before completing the review',409)
    snapshot={**demo_tags(a),'id':uid(),'audit_id':id,'building':a['name'],'auditor_id':u['id'],'auditor_name':u.get('name'),'credential':u['credential'],'created_at':now(),'scope':p.scope,'limitations':p.limitations,'observations':p.observations,'analysis':result,'status':'pending','building_form':a.get('form'),'bills':[{'month':b['month'],'sha256':b['sha256'],'data':b['data']} for b in bills if b.get('confirmed')]}
    await db.energy_reviews.insert_one(snapshot.copy())
    # Attestation is bound to the assignment and exact input revision inspected.
    # A simultaneous edit/reassignment must not label a different state completed.
    query={'id':id,'auditor_id':u['id'],'status':a['status']}
    query['input_revision']=a['input_revision'] if 'input_revision' in a else {'$exists':False}
    committed=await db.energy_audits.update_one(query,{'$set':{'status':'completed','review_completed_at':now(),'latest_review_id':snapshot['id'],'updated_at':now()}})
    if not committed.modified_count:
        await db.energy_reviews.delete_one({'id':snapshot['id'],'status':'pending'})
        fail('The audit inputs or assignment changed while the review was being issued. Reload and review the current evidence.',409)
    await db.energy_reviews.update_one({'id':snapshot['id'],'status':'pending'},{'$set':{'status':'issued'}})
    settings=await policy()
    amount=settings.get("auditor_project_earning_paise",0)
    if paid(settings) and amount and not (a.get("is_demo") or u.get("is_demo")):
        await db.reviewer_earnings.update_one({"_id":"energy-"+id},{"$setOnInsert":{
            "id":uid(),"project_id":id,"project_name":a["name"],"reviewer_id":u["id"],"kind":"energy_audit",
            "gross_paise":amount,"base_paise":amount,"currency":"INR","status":"approved","created_at":now(),"approved_at":now()}},upsert=True)
    await log(id,u,'Professional review completed' ,review_id=snapshot['id']); await notify(a,u,'Professional review report available'); return {'id':snapshot['id']}
@router.get('/audits/{id}/professional-reviews')
async def reviews(id:str,u=Depends(read)):
    await access(id,u); return await db.energy_reviews.find({'audit_id':id,'status':{'$ne':'pending'}},{'_id':0,'bills':0,'analysis':0,'signature_images':0,'building_form':0}).sort('created_at',-1).to_list(100)
@router.get('/audits/{id}/professional-reviews/{rid}/pdf')
async def review_pdf(id:str,rid:str,u=Depends(read)):
    await access(id,u); r=await db.energy_reviews.find_one({'id':rid,'audit_id':id},{'_id':0})
    if not r: fail('Review not found',404)
    if r.get('status')=='pending': fail('This review has not been issued',409)
    if r.get('revoked_at'): fail('Review has been revoked',410)
    out=io.BytesIO(); styles=getSampleStyleSheet(); story=[Paragraph('ClimateWallah | Professional Review Record',styles['Title']),Paragraph(escape(r['building']),styles['Heading2']),Paragraph('Private professional assessment; not a statutory audit, official BEE rating or cryptographically signed certificate.',styles['Normal']),Spacer(1,12)]
    for k in ('id','created_at','auditor_name','credential','scope','observations','limitations'):
        story.append(Paragraph(escape(k.replace('_',' ').title()+': '+str(r.get(k,''))),styles['Normal'])); story.append(Spacer(1,7))
    for k,v in r['analysis'].items():
        if k!='findings': story.append(Paragraph(escape(f'{k}: {v}'),styles['Normal']))
    from reportlab.platypus import Image as PDFImage
    from reportlab.graphics.barcode.qr import QrCodeWidget
    from reportlab.graphics.shapes import Drawing
    import base64
    if r.get('signature_images'):
        story.append(Paragraph('Auditor-authorized signature and seal images (not a cryptographic digital signature).',styles['Normal']))
        imgs=[]
        for label in ('signature','seal'):
            im=PDFImage(io.BytesIO(base64.b64decode(r['signature_images'][label])),width=100,height=65,kind='proportional'); imgs.append(im)
        story.append(Table([imgs])); story.append(Paragraph(escape('Signed at: '+str(r.get('signed_at',''))),styles['Normal']))
    origin=os.getenv('FRONTEND_URL','').rstrip('/')
    if origin.startswith(('https://','http://')):
        url=origin+'/energy/verify/'+r['id']; qr=QrCodeWidget(url); bounds=qr.getBounds(); width=bounds[2]-bounds[0]; height=bounds[3]-bounds[1]
        d=Drawing(85,85,transform=[85/width,0,0,85/height,0,0]); d.add(qr); story.extend([Spacer(1,12),Paragraph('Verify record (status only)',styles['Heading3']),d,Paragraph(escape(url),styles['Normal'])])
    SimpleDocTemplate(out).build(story); out.seek(0); return StreamingResponse(out,media_type='application/pdf',headers={'Content-Disposition':'attachment; filename="professional-review.pdf"','Cache-Control':'no-store'})


@router.get('/audits/{id}/draft-work')
async def draft_version(id:str, u=Depends(read)):
    a = await access(id,u,{"updated_at":1,"status":1})
    return {"version":a.get("updated_at"), "status":a["status"]}
