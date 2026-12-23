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
            await login('admin'); r=await c.post(base+'/assign',json={'auditor_id':ids['auditor']}); assert r.status_code==200,r.text
            await login('auditor'); assert (await c.get(base)).status_code==200
            r=await c.post(base+'/requests',json={'months':['2024-12'],'reason':'CI historical evidence'}); assert r.status_code==200,r.text
            r=await c.post(base+'/messages',json={'text':'CI audit message'}); assert r.status_code==200,r.text
            await login('client'); r=await c.get(base); assert r.status_code==200 and r.json()['requests'][0]['months']==['2024-12']
    asyncio.run(check())
