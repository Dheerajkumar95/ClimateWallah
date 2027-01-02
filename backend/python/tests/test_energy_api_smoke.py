"""Real MongoDB API smoke test. Only run with an explicitly isolated CI database."""
import asyncio, os, uuid, io
from pathlib import Path
import pytest

@pytest.mark.skipif(os.environ.get('RUN_ENERGY_API_SMOKE')!='1',reason='Requires isolated MongoDB')
def test_energy_workflow():
    assert os.environ.get('DB_NAME','').startswith('cw_ci_'), 'Refusing to test a non-CI database'
    import httpx
    async def check():
        from server import app
        from database import db,create_indexes
        from auth import hash_password
        from reportlab.pdfgen import canvas
        await create_indexes()
        suffix=uuid.uuid4().hex[:12]; password='CiTestOnly12!'
        ids={role:uuid.uuid4().hex for role in ('admin','client','auditor','other')}
        await db.admins.insert_one({'id':ids['admin'],'login_id':'admin-'+suffix,'email':f'admin-{suffix}@example.com','name':'CI Admin','active':True,'password_hash':hash_password(password)})
        for role in ('client','auditor','other'):
            await db.users.insert_one({'id':ids[role],'role':'client' if role=='other' else role,'name':'CI '+role,'email':f'{role}-{suffix}@example.com','public_id':role.upper()+'-'+suffix,'password_hash':hash_password(password),'active':True,'email_verified':True,**({'auditor_status':'approved','credential':'CI credential'} if role=='auditor' else {})})
        transport=httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport,base_url='http://test.local') as c:
            assert (await c.get('/api/energy/audits')).status_code==401
            async def login(role):
                c.cookies.clear(); r=await c.post('/api/auth/login',json={'identifier':f'{role}-{suffix}@example.com','password':password}); assert r.status_code==200,r.text
                c.headers['X-CSRF-Token']=c.cookies['csrf_token']
                return r.json()
            assert (await login('admin'))['role']=='admin'
            assert (await c.get('/api/auth/me')).json()['role']=='admin'
            assert (await c.post('/api/auth/refresh?active=true')).status_code==200
            assert (await c.post('/api/admin/auth/logout')).status_code==200
            assert (await c.get('/api/admin/auth/me')).status_code==401
            assert (await login('client'))['role']=='client'
            assert (await c.get('/api/admin/auth/me')).status_code==401
            r=await c.post('/api/energy/audits',json={'name':'CI Building','city':'Test City','start':'2025-01','area':1000}); assert r.status_code==200,r.text
            aid=r.json()['id']; base='/api/energy/audits/'+aid
            assert (await c.get(base)).status_code==200
            delete_body = {'confirmation': 'DELETE'}
            async def remove(url):
                return await c.request('DELETE', url, json=delete_body)
            draft = (await c.post('/api/energy/drafts', json={'start':'2025-01'})).json()['id']
            url = '/api/energy/audits/' + draft
            assert (await c.request('DELETE', url, json={'confirmation':'delete'})).status_code == 422
            await login('other')
            assert (await remove(url)).status_code == 404
            await login('client')
            await db.payment_orders.insert_one({'project_id':draft, 'status':'paid', 'transaction_id':draft, 'request_key':draft})
            assert (await remove(url)).status_code == 409
            assert not next(a for a in (await c.get('/api/energy/audits')).json() if a['id']==draft)['can_delete']
            await db.payment_orders.delete_one({'transaction_id':draft})
            for guard in ({'status':'submitted'}, {'status':'completed'}, {'review_payment':{'status':'paid'}}, {'auditor_id':ids['auditor']}):
                await db.energy_audits.update_one({'id':draft}, {'$set':guard})
                assert (await remove(url)).status_code == 409
                await db.energy_audits.update_one({'id':draft}, {'$set':{'status':'draft','auditor_id':None,'review_payment':None}})
            async def totals():
                return (await c.get('/api/workspace/dashboard?year=2025')).json()['stats']['audits']
            assert await totals() == 2
            assert (await remove(url)).status_code == 200
            assert (await remove(url)).status_code == 404
            assert (await c.get(url)).status_code == 404
            assert await totals() == 1
            assert [a['id'] for a in (await c.get('/api/energy/audits')).json()] == [aid]
            # A team directory entry alone never grants audit access.
            mid = uuid.uuid4().hex
            await db.team_members.insert_one({'id':mid,'owner':ids['client'],'uid':ids['other'],
                'name':'CI Other','email':f'other-{suffix}@example.com','status':'active'})
            acl = base + '/access'
            plan = {'version':0,'action':'assign','ids':[ids['other']],'level':'custom','chat':True,
                    'sections':{'1_Project_Site':'edit'}}
            assert (await c.put(acl,json={**plan,'sections':{'billing':'edit'}})).status_code == 422
            saved = await c.put(acl,json=plan)
            assert saved.status_code == 200, saved.text
            assert (await c.put(acl,json=plan)).status_code == 409
            await login('other')
            assert (await c.get(base)).status_code == 403
            invite = (await c.get('/api/energy/shared')).json()[0]
            assert invite['pending']
            assert (await c.put(acl,json={'action':'accept','version':invite['version']})).status_code == 200
            chat = base + '/room'
            assert (await c.get(chat)).json()['role']=='client'
            assert (await c.post(chat+'/messages',data={'body':'Team update'})).status_code == 200
            detail = (await c.get(base)).json()
            assert 'bills' not in detail and 'documents' not in detail and 'audit_members' not in detail
            assert (await c.get(acl)).status_code == 404
            assert (await c.get(base+'/documents')).status_code == 403
            assert (await c.get(base+'/bills/fake/file')).status_code == 403
            assert (await c.post(base+'/bills',files={'file':('bill.pdf',b'%PDF-1.4')},
                                 data={'month':'2025-01'})).status_code == 403
            assert (await c.post(base+'/submit')).status_code == 404
            assert (await remove(base)).status_code == 404
            form = (await c.get(base+'/form')).json()
            assert set(form['calculated']) == {'1_Project_Site'}
            payload = {'revision':form['revision'],'notes':'Delegated change'}
            assert (await c.put(base+'/form/11_Energy_Bills',json=payload)).status_code == 403
            updated = await c.put(base+'/form/1_Project_Site',json=payload)
            assert updated.status_code == 200,updated.text
            await db.team_members.update_one({'id':mid},{'$set':{'status':'blocked'}})
            assert (await c.get(base)).status_code == 404
            assert (await c.get(chat+'/feed')).status_code == 404
            await db.team_members.update_one({'id':mid},{'$set':{'status':'active'}})
            await login('client')
            assert (await c.put(acl,json={**plan,'version':2,'chat':False,'level':'viewer','sections':{}})).status_code == 200
            await login('other')
            assert (await c.put(base+'/form/1_Project_Site',json=payload)).status_code == 403
            assert (await c.get(chat+'/feed')).status_code==403
            await login('client')
            assert (await c.put(acl,json={'version':3,'action':'remove','ids':[ids['other']]})).status_code == 200
            assert len((await c.get(acl)).json()['history']) == 4
            path=Path(__file__).resolve().parents[1]/'app/energy/template.xlsx'
            r=await c.post(base+'/workbook',files={'file':('template.xlsx',path.read_bytes(),'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')}); assert r.status_code==200,r.text
            r=await c.get(base+'/workbook/export'); assert r.status_code==200 and r.content.startswith(b'PK')
            b=io.BytesIO(); p=canvas.Canvas(b);p.drawString(60,700,'BESCOM');p.save()
            r=await c.post(base+'/bills',files={'file':('bill.pdf',b.getvalue(),'application/pdf')},data={'month':'2025-01','consent':'false'}); assert r.status_code==200,r.text
            bid=r.json()['id']; r=await c.put(base+'/bills/'+bid,json={'data':{'month':'2025-01','provider':'BESCOM','account':'CI','kwh':1000,'payable':5000}}); assert r.status_code==200,r.text
            r=await c.post(base+'/scenarios',json={'kind':'tod','title':'CI TOD','inputs':{'source_units':100,'shift_units':50,'source_rate':1,'target_rate':-1}}); assert r.status_code==200,r.text; assert r.json()['result']['monthly_saving_inr']==100
            r=await c.post(base+'/assets',json={'tag':'AC-01','equipment':'AC','quantity':1,'stars':5}); assert r.status_code==200,r.text
            r=await c.get(base+'/report'); assert r.status_code==200 and r.content.startswith(b'%PDF')
            await login('other'); assert (await c.get(base)).status_code==404; assert (await c.get(base+'/bills/'+bid+'/file')).status_code==404
            await login("client"); assert (await c.post(base+"/submit")).status_code == 200
            await login('admin'); r=await c.post(base+'/assign',json={'auditor_id':ids['auditor']}); assert r.status_code==200,r.text
            await login('auditor'); assert (await c.get(base)).status_code==200
            assert (await c.put(base+'/form/1_Project_Site',json=payload)).status_code == 403
            await login('client')
            version = (await c.get(acl)).json()['version']
            assert (await c.put(acl,json={'action':'auditor','enabled':True,'version':version})).status_code == 200
            await login('auditor')
            payload['revision'] = (await c.get(base+'/form')).json()['revision']
            assert (await c.put(base+'/form/1_Project_Site',json=payload)).status_code == 200
            r=await c.post(base+'/requests',json={'months':['2024-12'],'reason':'CI historical evidence'}); assert r.status_code==200,r.text
            r=await c.post(base+'/messages',json={'text':'CI audit message'}); assert r.status_code==200,r.text
            await login('client'); r=await c.get(base); assert r.status_code==200 and r.json()['requests'][0]['months']==['2024-12']
            async def create_item(kind,start):
                res=await c.post(chat+'/messages',data={'body':'Meeting notes','kind':kind,'due':start})
                assert res.status_code==200,res.text
                return chat+'/tasks/'+res.json()['id']
            future=await create_item('Meeting','2099-05-10T12:00:00+05:30')
            assert (await c.put(future+'?done=true')).status_code==409
            past=await create_item('Meeting','2020-01-01T00:00:00Z')
            assert (await c.put(past+'?done=true')).status_code==200
            assert (await c.put(past+'?done=false')).status_code==409
            for kind in ['Action','Inspection']:
                task=await create_item(kind,'2026-01-01T00:00:00Z')
                assert (await c.put(task+'?done=true')).status_code==200
            uploaded=await c.post(chat+'/messages',files={'file':('audit.pdf',b.getvalue(),'application/pdf')})
            assert uploaded.status_code==200,uploaded.text
            message_id=uploaded.json()['id']
            url=chat+'/messages/'+message_id
            await login('other')
            assert (await c.get(url+'/file')).status_code==404
            assert (await c.get(chat+'/activity')).status_code==404
            await login('auditor')
            assert (await c.get(url+'/preview')).json()['pages']==1
            assert (await c.get(url+'/file')).content==b.getvalue()
            feed=(await c.get(chat+'/feed')).json()
            assert set(feed['unread'])=={'Message','Meeting','Action','Inspection'}
            assert all(m['kind']=='Message' for m in feed['rows'])
            assert (await c.get(chat+'/feed?kind=Meeting')).json()['rows'][-1]['done']
            for seen in [False,True]:
                assert (await c.put(chat+'/receipts',json={'ids':[message_id],'seen':seen})).status_code==200
            await login('client')
            last=(await c.get(chat+'/feed')).json()['rows'][-1]
            assert ids['auditor'] in last['seen'] and ids['auditor'] in last['delivered']
            history=(await c.get(chat+'/activity')).json()
            assert len(history['items'])==10 and history['more']
            assert (await c.get(chat+'/activity?offset=10')).json()['items']
            assert any(m.get('before',{}).get('status')=='Open' for m in history['items'])
            await login('admin')
            assert (await c.post(chat+'/messages',data={'body':'Admin update'})).status_code==200
            assert await db.notifications.find_one({'user_id':ids['client'],'href':f'/portal/energy?audit={aid}&chat=Message'})
    asyncio.run(check())
