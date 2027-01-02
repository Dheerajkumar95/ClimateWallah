"""Audit-specific collaboration. Chat attachments are independent of bill and evidence files."""
from datetime import datetime, timezone
from typing import Literal
from bson import ObjectId
from fastapi import Depends, File, Form, Query, UploadFile, Response
from fastapi.responses import JSONResponse
from starlette.concurrency import run_in_threadpool

from app.api.collaboration import Receipt, schedule
from app.api.files import render_page
from app.services.storage import content_disposition
from demo_guard import demo_tags
from .routes import router, db, read, write, uid, now, fail, bucket, log
from .team_access import active, member

CHANNELS = ('Message','Meeting','Action','Inspection')
BASE = '/audits/{id}/room'


async def room(id, u, writing=False):
    query = {'id':id,'status':{'$ne':'deleted'}}
    if u['role']=='auditor':
        if u.get('auditor_status')!='approved':
            fail('Auditor approval required.',403)
        query['auditor_id']=u['id']
    elif u['role']=='client':
        query['$or']=[{'client_id':u['id']},{'audit_members.uid':u['id']}]
    audit=await db.energy_audits.find_one(query,{'_id':0,'id':1,'client_id':1,'auditor_id':1,
        'name':1,'audit_members':1,'is_demo':1,'demo_batch_id':1})
    if not audit:
        fail('Audit not found',404)
    if u['role']=='client' and u['id']!=audit['client_id']:
        grant=member(audit,u['id'])
        await active(audit,u,grant)
        if not grant.get('accepted') or not grant.get('chat'):
            fail('Project chat access required.',403)
        audit['team']=True
        audit['readonly']=grant['level']=='viewer'
    if u['role']=='admin' and u.get('delegated'):
        audit['readonly']=u.get('permissions',{}).get('energy')!='manage'
    if writing and audit.get('readonly'):
        fail('Read-only project chat.',403)
    return audit


@router.get(BASE)
async def summary(id:str,u=Depends(read)):
    a=await room(id,u)
    return {'me':u['id'],'name':a['name'],'role':u['role'],'locked':a.get('readonly',False),
            'permissions':['read_chat','download','send_chat','meetings','actions','inspections','upload']}


async def alert(a,u,kind):
    targets={a['client_id']:'portal',a.get('auditor_id'):'auditor'}
    grants={m['team_id']:m['uid'] for m in a.get('audit_members',[]) if m['accepted'] and m.get('chat')}
    if grants:
        async for person in db.team_members.find({'owner':a['client_id'],'status':'active',
                'id':{'$in':list(grants)}},{'id':1,'uid':1}):
            if grants[person['id']]==person['uid']:
                targets[person['uid']]='portal'
    if not a.get('is_demo'):
        admins={'active':True,'is_demo':{'$ne':True},'$or':[{'delegated':{'$ne':True}},
                    {'permissions.energy':{'$in':['view','manage']}}]}
        async for admin in db.admins.find(admins,{'id':1}):
            targets[admin['id']]='admin'
    records=[{**demo_tags(a),'id':uid(),'key':uid(),'user_id':recipient,
              'title':'Audit '+kind.lower()+' · '+a['name'],'message':'Open project chat for details.',
              'read':False,'level':'info','created_at':now(),
              'href':f"/{prefix}/energy?audit={a['id']}&chat={kind}"}
             for recipient,prefix in targets.items() if recipient and recipient!=u['id']]
    if records:
        await db.notifications.insert_many(records)


async def post(a,u,body,kind='Message',due='',file=None):
    body=body.strip()
    if (not body and not file) or len(body)>4000:
        fail('Enter a message up to 4,000 characters or attach a file.',422)
    due=schedule(due).isoformat() if kind!='Message' else ''
    stamp=now()
    mid=uid()
    row={**demo_tags(a),'audit_id':a['id'],'id':mid,'author_id':u['id'],'author_name':u.get('name'),
         'role':'team' if a.get('team') else u['role'],'kind':kind,'text':body,'due':due,
         'created_at':stamp,'changed_at':stamp,'seen':[],'delivered':[]}
    if file:
        name=(file.filename or '').replace('\\','/').split('/')[-1]
        ext=name.lower().split('.')[-1]
        if ext not in {'pdf','jpg','jpeg','png','webp','docx','xlsx','csv'} or len(name)>180 or any(ord(c)<32 for c in name):
            fail('Choose a PDF, image, DOCX, XLSX or CSV file.',422)
        content=await file.read(10485761)
        if not content or len(content)>10485760:
            fail('Attachments must be between 1 byte and 10 MB.',422)
        if ext in {'pdf','png','jpg','jpeg','webp'}:
            await run_in_threadpool(render_page,content,name,1)
        await room(a['id'],u,True)
        fid=await bucket.upload_from_stream(mid,content,metadata={'audit_id':a['id'],**demo_tags(a)})
        row.update(filename=name,file_id=str(fid))
    try:
        await db.energy_messages.insert_one(row)
    except Exception:
        if file:
            await bucket.delete(fid)
        raise
    if file or kind!='Message':
        await log(a['id'],u,'File shared' if kind=='Message' else kind+' created',channel=kind,
                  message_id=mid,filename=row.get('filename'),title=body[:96],after={'status':'Shared' if kind=='Message' else 'Open','scheduled':due})
    await alert(a,u,kind)
    return {'ok':True,'id':mid}


@router.post(BASE+'/messages')
async def send(id:str,body:str=Form(''),kind:Literal['Message','Meeting','Action','Inspection']=Form('Message'),
               due:str=Form(''),file:UploadFile|None=File(None),u=Depends(write)):
    return await post(await room(id,u,True),u,body,kind,due,file)


@router.get(BASE+'/feed')
async def feed(id:str,kind:str='Message',before:str='',cursor:str='',revision:str='',u=Depends(read)):
    await room(id,u)
    if kind not in CHANNELS:
        fail('Unknown channel.',422)
    unseen={'audit_id':id,'seen':{'$ne':u['id']},'$or':[
        {'updated_by':{'$exists':False},'author_id':{'$ne':u['id']}},
        {'updated_by':{'$exists':True,'$ne':u['id']}}]}
    # Legacy text messages have no channel or receipt fields.
    unread=[r['_id'] async for r in db.energy_messages.aggregate([{'$match':unseen},
        {'$group':{'_id':{'$ifNull':['$kind','Message']}}}])]
    query={'audit_id':id,'kind':{'$in':[None,'Message']} if kind=='Message' else kind}
    latest=await db.energy_messages.find_one(query,{'id':1,'changed_at':1},
        sort=[('changed_at',-1),('id',-1)])
    token=latest.get('changed_at','')+latest['id'] if latest else 'empty'
    if not before and token==revision:
        return {'unchanged':True,'unread':unread}
    if before:
        query['$or']=[{'created_at':{'$lt':before}},{'created_at':before,'id':{'$lt':cursor}}]
    rows=await db.energy_messages.find(query,{'_id':0,'file_id':0}).sort([('created_at',-1),('id',-1)]).to_list(41)
    items=[{**row,'kind':kind,'sender':row['author_id'],'name':row.get('author_name') or row['role'],
            'body':row.get('text',''),'seen':row.get('seen',[]),'delivered':row.get('delivered',[])}
           for row in reversed(rows[:40])]
    return {'rows':items,'more':len(rows)>40,'revision':token,'unread':unread}


@router.put(BASE+'/receipts')
async def receipts(id:str,data:Receipt,u=Depends(write)):
    await room(id,u)
    patch={'delivered':u['id']}
    if data.seen:
        patch['seen']=u['id']
    await db.energy_messages.update_many({'audit_id':id,'id':{'$in':data.ids},
        'seen' if data.seen else 'delivered':{'$ne':u['id']},
        '$or':[{'updated_by':{'$exists':False},'author_id':{'$ne':u['id']}},
               {'updated_by':{'$exists':True,'$ne':u['id']}}]},
        {'$addToSet':patch,'$set':{'changed_at':now()}})
    return {'ok':True}


@router.put(BASE+'/tasks/{mid}')
async def complete(id:str,mid:str,done:bool,u=Depends(write)):
    a=await room(id,u,True)
    query={'audit_id':id,'id':mid,'kind':{'$in':['Meeting','Action','Inspection']}}
    row=await db.energy_messages.find_one(query)
    if not row:
        fail('Item unavailable.',404)
    if row['kind']=='Meeting':
        if not done:
            fail('A completed meeting stays completed.',409)
        if schedule(row['due'])>datetime.now(timezone.utc):
            fail('Wait until the scheduled meeting time.',409)
    query['done']={'$ne':True} if done else True
    stamp=now()
    result=await db.energy_messages.update_one(query,{'$set':{'done':done,'changed_at':stamp,
        'last_update':{'actor':u.get('name'),'at':stamp},'updated_by':u['id'],'seen':[u['id']],'delivered':[]}})
    if not result.modified_count:
        fail('Status already changed. Refresh this item.',409)
    await log(id,u,row['kind']+(' completed' if done else ' reopened'),channel=row['kind'],
              title=row['text'][:96],message_id=mid,filename=row.get('filename'),
              before={'status':'Open' if done else 'Completed'},after={'status':'Completed' if done else 'Open'})
    await alert(a,u,row['kind'])
    return {'done':done}


async def attachment(id,mid,u):
    await room(id,u)
    row=await db.energy_messages.find_one({'audit_id':id,'id':mid,'file_id':{'$exists':True}})
    if not row:
        fail('File unavailable.',404)
    stream=await bucket.open_download_stream(ObjectId(row['file_id']))
    return row['filename'],await stream.read()


@router.get(BASE+'/messages/{mid}/file')
async def original(id:str,mid:str,u=Depends(read)):
    name,data=await attachment(id,mid,u)
    return Response(data,media_type='application/octet-stream',headers={'Cache-Control':'private,no-store',
        'X-Content-Type-Options':'nosniff','Content-Disposition':content_disposition('attachment',name)})


@router.get(BASE+'/messages/{mid}/preview')
async def preview(id:str,mid:str,page:int=1,u=Depends(read)):
    name,data=await attachment(id,mid,u)
    image=await run_in_threadpool(render_page,data,name,page)
    return JSONResponse(image,headers={'Cache-Control':'private,no-store'})


@router.get(BASE+'/activity')
async def activity(id:str,offset:int=Query(0,ge=0),u=Depends(read)):
    a=await room(id,u)
    query={'audit_id':id}
    if a.get('team'):
        query['details.channel']={'$in':list(CHANNELS)}
    rows=await db.energy_events.find(query,{'_id':0}).sort([('created_at',-1),('id',-1)]).skip(offset).to_list(11)
    items=[]
    for row in rows[:10]:
        d=row.get('details',{})
        items.append({'at':row['created_at'],'actor':row.get('actor_name'),'role':row.get('actor_role'),
            'kind':row['event'],'title':d.get('title') or d.get('section_title') or d.get('month'),
            **{key:d[key] for key in ('message_id','filename','before','after') if key in d}})
    return {'items':items,'more':len(rows)>10}
