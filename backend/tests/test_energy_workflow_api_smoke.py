"""End-to-end API coverage against a disposable real MongoDB database.

One asyncio.run owns the Motor client for this module; no external service calls.
"""
import asyncio
import io
import os
import uuid
import pytest


@pytest.mark.skipif(os.environ.get('RUN_ENERGY_API_SMOKE') != '1', reason='Requires isolated MongoDB')
def test_guided_energy_workflow(monkeypatch):
    assert os.environ.get('DB_NAME', '').startswith('cw_ci_'), 'Refusing a non-CI database'
    assert os.environ.get('EMAIL_ENABLED') == 'false'
    assert os.environ.get('ENERGY_EMAIL_NOTIFICATIONS') == 'false'

    async def exercise():
        import httpx
        from server import app
        from database import db, create_indexes
        from auth import hash_password
        from app.energy.engine import normalize
        from app.energy.form_schema import get_schema
        from app.energy import ai_config
        from reportlab.pdfgen import canvas
        await create_indexes()
        suffix = uuid.uuid4().hex[:10]
        password = 'CI-Only-Energy-42!'
        principals = {}
        for role in ('client', 'other', 'auditor', 'unassigned', 'reviewer', 'replacement', 'admin'):
            uid = uuid.uuid4().hex
            actual = 'client' if role == 'other' else 'auditor' if role == 'unassigned' else 'reviewer' if role=='replacement' else role
            actor = {'id': uid, 'name': 'CI '+role, 'email': f'{role}-{suffix}@example.test', 'role': actual,
                     'public_id': role+'-'+suffix, 'password_hash': hash_password(password), 'active': True,
                     'email_verified': True}
            if actual == 'auditor':
                actor.update(auditor_status='approved', credential='CI verified credential')
            if role == 'admin':
                actor['login_id'] = 'admin-'+suffix
                await db.admins.insert_one(actor.copy())
            else:
                await db.users.insert_one(actor.copy())
            principals[role] = actor
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url='http://test.local') as c:
            async def login(role):
                c.cookies.clear()
                c.headers.pop('X-CSRF-Token', None)
                response = await c.post('/api/auth/login', json={'identifier': principals[role]['email'], 'password': password})
                assert response.status_code == 200, response.text
                c.headers['X-CSRF-Token'] = c.cookies['csrf_token']
            assert (await c.get('/api/energy/form-schema')).status_code == 401
            await login('reviewer')
            assert (await c.get('/api/energy/form-schema')).status_code == 403
            await login('client')
            csrf = c.headers.pop('X-CSRF-Token')
            assert (await c.post('/api/energy/drafts', json={})).status_code == 403
            c.headers['X-CSRF-Token'] = csrf
            # A zero-progress certification stays editable until authorized submission.
            pid = uuid.uuid4().hex
            from rating_template import view_template
            template = view_template('Commercial')
            await db.certification_projects.insert_one({
                'id':pid, 'name':'CI draft assignment', 'client_id':principals['client']['id'],
                'project_type':'Commercial','template_snapshot':template,'status':'draft',
                'responses':{}, 'review_payment':{'status':'paid'},'version':0})
            work = '/api/collaboration/'+pid
            desk = '/api/reviewer/projects/'+pid
            assign = '/api/admin/portal/assign'
            payload = {'project_id':pid, 'reviewer_id':principals['reviewer']['id']}
            await login('admin')
            assert (await c.post(assign,json=payload)).status_code == 409
            await login('other')
            assert (await c.put(work+'/draft-work',json={'action':'authorize'})).status_code == 404
            await login('client')
            assert (await c.put(work+'/draft-work',json={'action':'authorize'})).status_code == 200
            expert={'action':'request_expert','confirmed':True,'note':'Prepare all sections'}
            endpoint=work+'/draft-work'
            assert (await c.put(endpoint,json={'action':'request_expert'})).status_code==422
            results=await asyncio.gather(c.put(endpoint,json=expert),c.put(endpoint,json=expert))
            assert sorted(r.status_code for r in results)==[200,409]
            assert (await c.put(endpoint,json={'action':'cancel'})).status_code==409
            assert (await c.post('/api/client/projects/'+pid+'/submit')).status_code==409
            assert await db.notifications.count_documents({'key':'expert-'+pid,'user_id':principals['admin']['id']})==1
            await login('admin')
            queue=(await c.get('/api/admin/portal/certification-projects')).json()
            assert next(row for row in queue if row['id']==pid)['expert_requested']
            assigned = await c.post(assign,json=payload)
            assert assigned.status_code == 200, assigned.text
            await login('reviewer')
            draft = (await c.get(desk)).json()
            assert draft['status']=='draft' and draft['assisted']
            assert draft['expert_request']['note']==expert['note']
            assert (await c.put(endpoint,json=expert)).status_code==403
            assert (await c.get(endpoint)).json()['version']==draft['updated_at']
            assert (await c.post(desk+'/forward',json={})).status_code == 409
            assert (await c.post(desk+'/submit-draft')).status_code == 403
            assert (await c.post(work+'/complete-section/ssp')).status_code == 400
            claim = await c.post(work+'/reviewer-claim',data={
                'key':'ssp-p1','response':'{"met":true}', 'version':draft['updated_at'],
                'reason':'Checked with owner', 'confirmed':'true'})
            assert claim.status_code==200, claim.text
            assert (await c.post(work+'/complete-section/ssp')).status_code == 200
            await login('client')
            section_url='/api/client/projects/'+pid+'/assessment/site-selection'
            latest=await c.get(section_url)
            assert latest.status_code==200,latest.text
            version=latest.json()['section_revision']
            assert version
            stale={'section_revision':'','responses':{'ssp-p1':{'met':False}}}
            assert (await c.put(section_url,json=stale)).status_code==409
            saved=await c.put(section_url,json={'section_revision':version,'responses':{'ssp-p1':{'met':True}}})
            assert saved.status_code==200,saved.text
            assert saved.json()['section_revision']!=version
            assert (await c.put(work+'/assistance?enabled=false')).status_code==409
            assert (await c.get(work+'/access')).json()['expert']
            assert (await c.put(work+'/draft-work',json={'action':'allow_submit','assignment_version':1})).status_code == 200
            await login('reviewer')
            assert (await c.post(desk+'/submit-draft')).status_code == 400
            responses = {r['id']:{'met':True} for cat in template['categories'] for r in cat['criteria'] if r['mandatory']}
            await db.certification_projects.update_one({'id':pid},{'$set':{'responses':responses}})
            submitted = await c.post(desk+'/submit-draft')
            assert submitted.status_code == 200, submitted.text
            assert submitted.json()['status']=='under_review'
            locked = (await c.get(desk)).json()
            assert not locked['assisted'] and not locked['draft_submit']
            assert locked['submitted_by']==principals['reviewer']['id']
            assert (await c.post(desk+'/submit-draft')).status_code == 403
            # An active review keeps its progress. No professional can replace themselves.
            move = dict(payload,previous_id=payload['reviewer_id'],reviewer_id=principals['replacement']['id'],
                        assignment_version=1,reason='Schedule conflict',instructions='Check pending credits',confirmed=True)
            assert (await c.post(assign,json=move)).status_code==403
            await login('admin')
            assert (await c.post(assign,json=dict(move,reason='   '))).status_code==422
            assert (await c.post(assign,json=dict(move,confirmed=False))).status_code==422
            await db.users.update_one({'id':move['reviewer_id']},{'$set':{'available':False}})
            assert (await c.post(assign,json=move)).status_code==409
            await db.users.update_one({'id':move['reviewer_id']},{'$set':{'available':True}})
            team=[{'id':principals['other']['id'],'level':'viewer','accepted':True}]
            await db.certification_projects.update_one({'id':pid},{'$set':{'members':team}})
            attempts=await asyncio.gather(c.post(assign,json=move),c.post(assign,json=move))
            assert sorted(r.status_code for r in attempts)==[200,409], [r.text for r in attempts]
            transferred=await db.certification_projects.find_one({'id':pid})
            assert transferred['members']==team
            assert transferred['status']=='under_review' and transferred['responses']==responses
            assert transferred['review_payment']['status']=='paid' and len(transferred['snapshots'])==1
            entry=transferred['assignment_history'][-1]
            assert entry['reason']==move['reason'] and entry['previous_reviewer_id']==move['previous_id']
            assert entry['reviewer_id']==move['reviewer_id']
            assert await db.notifications.count_documents({'key':{'$regex':'^'+entry['id']+'-'}})==3
            assert not await db.reviewer_earnings.find_one({'project_id':pid})
            stale_remove='/api/admin/portal/projects/'+pid+'/unassign?assignment_version=1'
            assert (await c.post(stale_remove)).status_code==409
            await login('reviewer')
            assert (await c.get(desk)).status_code==404
            assert (await c.get(work+'/feed')).status_code==404
            assert (await c.post(desk+'/forward',json={})).status_code==404
            await login('replacement')
            new_desk=(await c.get(desk)).json()
            assert new_desk['assignment']['instructions']==move['instructions']
            assert 'assignment_history' not in new_desk and not new_desk['assisted']
            await login('client')
            assert (await c.put(work+'/assistance?enabled=true&assignment_version=1')).status_code==409
            assert (await c.put(work+'/assistance?enabled=true&assignment_version=2')).status_code==200
            response = await c.post('/api/energy/drafts', json={})
            assert response.status_code == 200, response.text
            audit = response.json()
            assert audit['expected'] == [] and audit['form']['revision'] == 0
            base = '/api/energy/audits/'+audit['id']
            assert (await c.get(base+'/analysis/pdf')).status_code == 409
            assert (await c.get(base+'/report')).status_code == 409
            assert (await c.post(base+'/submit')).status_code == 400
            schema = (await c.get('/api/energy/form-schema')).json()
            assert len(schema['sections']) == 12
            assert schema['sections'][-1]['id'] == '11_Energy_Bills'
            form = (await c.get(base+'/form')).json()
            assert not form['sections']
            project = {'D6': 'CI Energy Tower', 'D7': 'CI Owner', 'D8': 'Test address', 'D9': 'Office',
                       'D15': 'Bengaluru', 'D39': 1200, 'D42': 1000}
            bad = await c.put(base+'/form/1_Project_Site', json={'revision': 0, 'cells': {'D6': 'Draft', 'D39': -1}})
            assert bad.status_code == 400
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': 0, 'cells': project,
                       'start': '2025-01', 'complete': True, 'current_section': '2_Operations'})).status_code == 200
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': 0, 'cells': project})).status_code == 409
            resumed = (await c.get(base+'/form')).json()
            assert resumed['revision'] == 1 and resumed['current_section'] == '2_Operations'
            assert resumed['sections']['1_Project_Site']['cells']['D6'] == 'CI Energy Tower'
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': 1, 'cells': project, 'start': None, 'complete': True})).status_code == 400
            assert (await c.post(base+'/analysis/generate', json={})).status_code == 409
            await login('other')
            assert (await c.get(base)).status_code == 404
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': 1, 'cells': project})).status_code == 404
            await login('admin')
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': 1, 'cells': project})).status_code == 403
            assert (await c.post(base+'/assign', json={'auditor_id': principals['auditor']['id']})).status_code == 409
            await login('client')
            work = base+'/draft-work'
            # No provider is contacted. A paid request must stop before assignment.
            original = await db.marketplace_settings.find_one({'id':'billing'})
            try:
                await db.marketplace_settings.update_one({'id':'billing'}, {'$set':{
                    'paid_mode':True, 'energy_expert_paise':10000, 'gst_rate':18}}, upsert=True)
                pending = await c.put(work,json=expert)
                assert pending.status_code == 402, pending.text
                assert pending.json()['detail']['total_paise'] == 11800
                assert not (await db.energy_audits.find_one({'id':audit['id']})).get('expert_request')
                order_url = '/api/client/audits/'+audit['id']+'/payment-order'
                attempt = await c.post(order_url,json={'service':'expert','expected_paise':100})
                assert attempt.status_code == 409, attempt.text
                await login('other')
                assert (await c.post(order_url,json={'service':'expert','expected_paise':11800})).status_code == 404
                await login('client')
                import marketplace
                from unittest.mock import AsyncMock
                with monkeypatch.context() as mock:
                    keys = {'key_id':'rzp_live_fixture','key_secret':'synthetic'}
                    mock.setattr(marketplace,'payment_settings',AsyncMock(return_value={
                        'credentials':keys,'razorpay_enabled':True,'revision':1}))
                    gateway=AsyncMock(return_value={'id':'order_'+suffix})
                    mock.setattr(marketplace,'create_order',gateway)
                    mock.setattr(marketplace,'verify_checkout_signature',lambda *args: True)
                    mock.setattr(marketplace,'confirm_capture',AsyncMock())
                    body={'service':'expert','expected_paise':11800}
                    for _ in range(2):
                        order=await c.post(order_url,json=body)
                        assert order.status_code==200, order.text
                        assert order.json()['amount']==11800
                    gateway.assert_awaited_once()
                    verification={'razorpay_order_id':'order_'+suffix, 'razorpay_payment_id':'pay_'+suffix,
                                  'razorpay_signature':'fixture'}
                    for _ in range(2):
                        result=await c.post('/api/payments/verify',json=verification)
                        assert result.status_code==200, result.text
                    assert (await c.post(order_url,json=body)).status_code==409
                    receipts=(await c.get('/api/client/invoices')).json()
                    receipt=[r for r in receipts if r['project_id']==audit['id']]
                    assert len(receipt)==1 and receipt[0]['service_label']=='Energy audit - Expert assistance'
                    pdf=await c.get('/api/client/invoices/'+receipt[0]['id']+'/pdf')
                    assert pdf.content.startswith(b'%PDF')
            finally:
                if original:
                    await db.marketplace_settings.replace_one({'id':'billing'},original)
                else:
                    await db.marketplace_settings.delete_one({'id':'billing'})
            assert (await c.put(work,json=expert)).status_code == 200
            assert (await c.put(work,json=expert)).status_code == 409
            assert (await c.post(base+'/submit')).status_code == 409
            await login('admin')
            assert (await c.post(base+'/assign', json={'auditor_id': principals['auditor']['id']})).status_code == 200
            await login('auditor')
            assert (await c.get(base)).json()['status'] == 'draft'
            assert (await c.post(base+'/review/start')).status_code == 409
            assert (await c.post(base+'/submit')).status_code == 403
            assert (await c.put(work,json={'action':'allow_submit','assignment_version':1})).status_code == 403
            assert (await c.put(work,json={'action':'awaiting_information','note':'Please confirm the address'})).status_code == 200
            await login('client')
            assert (await c.get(base)).json()['draft_note']=='Please confirm the address'
            acl=(await c.get(base+'/access')).json()
            assert (await c.put(base+'/access',json={'action':'auditor','enabled':False,'version':acl['version']})).status_code==409
            assert (await c.put(work,json={'action':'reply','note':'  '})).status_code==422
            reply={'action':'reply','note':'Address confirmed'}
            assert (await c.put(work,json=reply)).status_code==200
            assert (await c.put(work,json=reply)).status_code==422
            assert (await c.get(work)).json()['status']=='draft'
            assert (await c.put(work,json={'action':'allow_submit','assignment_version':1})).status_code == 200
            await login('auditor')
            assert (await c.get(base)).json()['draft_reply']=='Address confirmed'
            assert (await c.post(base+'/submit')).status_code == 409
            assert (await c.put(work,json={'action':'in_progress'})).status_code == 200
            competing = await asyncio.gather(*[
                c.put(base+'/form/1_Project_Site', json={'revision': 1, 'cells': project, 'complete': True, 'notes': note})
                for note in ('Saved from first window', 'Saved from second window')])
            assert sorted(r.status_code for r in competing) == [200, 409]
            await login('client')
            revision = 2
            for section in schema['sections'][1:-1]:
                body = {'revision': revision, 'cells': {}, 'complete': True}
                if section['id'] == '2_Operations':
                    body['cells'] = {'D6': 5, 'D7': '09:00–18:00', 'D16': 100, 'D17': 80}
                elif section['id'] == '12_Document_Checklist':
                    body['cells'] = {coord: 'Pending' for coord, field in section['cells'].items() if field.get('required')}
                else:
                    body.update(not_applicable=True, notes='CI test building does not have this equipment or system.')
                saved = await c.put(base+'/form/'+section['id'], json=body)
                assert saved.status_code == 200, saved.text
                revision += 1
            # The final sheet cannot claim completion without twelve real confirmed bill records.
            assert (await c.put(base+'/form/11_Energy_Bills', json={'revision': revision, 'cells': {}, 'complete': True})).status_code == 409
            def pdf(text):
                out = io.BytesIO()
                page = canvas.Canvas(out)
                page.drawString(40, 700, text)
                page.save()
                return out.getvalue()
            bills = []
            for index in range(1, 13):
                month = f'2025-{index:02d}'
                uploaded = await c.post(base+'/bills', files={'file': ('bill.pdf', pdf('Utility '+month), 'application/pdf')},
                                        data={'month': month, 'consent': 'false'})
                assert uploaded.status_code == 200, uploaded.text
                bill = uploaded.json()
                data = {'month': month, 'provider': 'CI Utility', 'account': 'CI-ACCOUNT', 'meter': 'CI-METER',
                        'tariff': 'HT', 'contract_demand': 2000, 'recorded_demand': 800, 'demand_unit': 'kVA',
                        'kwh': 1000, 'payable': 5000}
                if index == 1:
                    # No hash = potentially stale browser; empty core evidence also rejected.
                    assert (await c.put(base+'/bills/'+bill['id'], json={'data': data})).status_code == 409
                    assert (await c.put(base+'/bills/'+bill['id'], json={'data': {'month': month, 'provider': 'CI'}, 'sha256': bill['sha256'], 'revision': 0})).status_code == 400
                confirmed = await c.put(base+'/bills/'+bill['id'], json={'data': data, 'sha256': bill['sha256'], 'revision': 0})
                assert confirmed.status_code == 200, confirmed.text
                bill_revision=1
                if index==1:
                    confirmations=await asyncio.gather(*[
                        c.put(base+'/bills/'+bill['id'],json={'data':{**data,'kwh':value},'sha256':bill['sha256'],'revision':1})
                        for value in (1001,1002)])
                    assert sorted(r.status_code for r in confirmations)==[200,409]
                    assert (await c.put(base+'/bills/'+bill['id'],json={'data':data,'sha256':bill['sha256'],'revision':2})).status_code==200
                    bill_revision=3
                bills.append({**bill, 'data': data, 'revision':bill_revision})
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': revision, 'cells': project, 'start': '2024-01'})).status_code == 409
            final = await c.put(base+'/form/11_Energy_Bills', json={'revision': revision, 'cells': {}, 'complete': True})
            assert final.status_code == 200, final.text
            revision += 1
            attachment = await c.post(base+'/documents', files={'file': ('drawing.pdf', pdf('Drawing'), 'application/pdf')}, data={'label': 'Floor plan'})
            assert attachment.status_code == 200, attachment.text
            did = attachment.json()['id']
            assert (await c.get(base+'/documents/'+did+'/file')).content.startswith(b'%PDF')
            await login('other')
            assert (await c.get(base+'/documents/'+did+'/file')).status_code == 404
            await login('client')
            async def no_key(*args, **kwargs):
                return None
            monkeypatch.setattr(ai_config, 'generate_json', no_key)
            generated = await c.post(base+'/analysis/generate', json={'consent': True})
            assert generated.status_code == 200, generated.text
            report = generated.json()
            assert report['status'] == 'ready'
            assert report['method'] == 'verified_calculations' and report['ai']['status'] == 'not_configured'
            assert report['summary']['total_kwh'] == 12000
            assert report['recommendations'][0]['status'] == 'needs_tariff'
            downloaded = await c.get(base+'/analysis/pdf')
            assert downloaded.status_code == 200 and downloaded.content.startswith(b'%PDF')
            # Changing a form input invalidates the generated snapshot immediately.
            project['D39'] = 1300
            assert (await c.put(base+'/form/1_Project_Site', json={'revision': revision, 'cells': project, 'complete': True})).status_code == 200
            revision += 1
            assert (await c.get(base+'/analysis')).json()['status'] == 'stale'
            assert (await c.get(base+'/analysis/pdf')).status_code == 409
            async def invalid_ai(*args, **kwargs):
                return {'summary': 42, 'next_steps': []}
            monkeypatch.setattr(ai_config, 'generate_json', invalid_ai)
            generated = await c.post(base+'/analysis/generate', json={'consent': True})
            assert generated.json()['ai']['status'] == 'failed'
            async def edit_during_generation(*args, **kwargs):
                from app.energy.workflow import mark_inputs_changed
                await db.energy_bills.update_one({'id': bills[0]['id']}, {'$set': {'data.kwh': 1001}})
                await mark_inputs_changed(audit['id'])
                return {'summary': 'Review the calculated demand findings.', 'next_steps': ['Confirm tariff versions.']}
            monkeypatch.setattr(ai_config, 'generate_json', edit_during_generation)
            raced = await c.post(base+'/analysis/generate', json={'consent': True})
            assert raced.status_code == 200, raced.text
            assert raced.json()['status'] == 'stale'
            assert (await c.get(base+'/analysis/pdf')).status_code == 409
            async def provider_unavailable(*args, **kwargs):
                raise RuntimeError('Simulated external timeout')
            monkeypatch.setattr(ai_config, 'generate_json', provider_unavailable)
            fallback = await c.post(base+'/analysis/generate', json={'consent': True})
            assert fallback.status_code == 200, fallback.text
            assert fallback.json()['status'] == 'ready'
            assert fallback.json()['ai']['status'] == 'failed'
            assert fallback.json()['method'] == 'verified_calculations'
            assert fallback.json()['summary']['total_kwh'] == 12001
            # A second active generation cannot overwrite the first one.
            await db.energy_audits.update_one({'id': audit['id']}, {'$set': {'analysis_generation': {'state': 'generating', 'started_at': __import__('datetime').datetime.now(__import__('datetime').timezone.utc).isoformat(), 'token': 'other'}}})
            assert (await c.post(base+'/analysis/generate', json={})).status_code == 409
            assert (await c.get(base+'/analysis')).json()['status'] == 'generating'
            await db.energy_audits.update_one({'id': audit['id']}, {'$unset': {'analysis_generation': ''}})
            await login('auditor')
            assert (await c.post(base+'/submit')).status_code == 200
            assert (await c.put(work,json={'action':'in_progress'})).status_code == 409
            locked = (await c.get(base)).json()
            assert not locked['auditor_edit'] and not locked['draft_submit']
            assert locked['submitted_by']==principals['auditor']['id']
            await login('unassigned')
            assert (await c.get(base)).status_code == 404
            await login('auditor')
            assert (await c.post(base+'/review/start')).status_code == 200
            request = await c.post(base+'/requests', json={'months': [], 'reason': 'Please confirm the roof drawing source.'})
            assert request.status_code == 200, request.text
            rid = request.json()['id']
            await login('client')
            assert (await c.post(base+'/requests/'+rid+'/resolve', json={'message': 'Invalid role'})).status_code == 403
            assert (await c.post(base+'/requests/'+rid+'/respond', json={'message': 'Updated the document checklist and uploaded a plan.'})).status_code == 200
            await login('auditor')
            assert (await c.post(base+'/requests/'+rid+'/resolve', json={'message': 'The drawing source is verified.'})).status_code == 200
            again = await c.post(base+'/requests', json={'months': ['2024-12'], 'reason': 'Please add the previous month as supporting evidence.'})
            assert again.status_code == 200
            await login('client')
            detail = (await c.get(base)).json()
            assert len(detail['requests']) == 2
            assert detail['requests'][0]['status'] == 'resolved'
            assert detail['requests'][1]['status'] == 'open'
            assert detail['status'] == 'under_review'
            assert detail['assignee']['id'] == principals['auditor']['id']
            events = [e['event'] for e in detail['timeline']]
            for event in ('Audit submitted', 'Auditor assigned', 'Auditor review started', 'Additional information requested', 'Client supplied requested information', 'Information request resolved'):
                assert event in events
            assert events.count('Additional information requested') == 2
            await login('auditor')
            assert (await c.post(base+'/requests/'+again.json()['id']+'/resolve',json={'message':'Historical bill not required after reviewing the current period.'})).status_code==200
            professional_body={'observations':'CI auditor reviewed the confirmed evidence and documented the findings.',
                'scope':'Review the twelve-month energy record.', 'limitations':'CI verification only.', 'attested':True}
            from app.energy import routes
            original_db=routes.db
            class ReviewsDuringEdit:
                def __getattr__(self,name):
                    return getattr(original_db.energy_reviews,name)
                async def insert_one(self,record):
                    from app.energy.workflow import mark_inputs_changed
                    await original_db.energy_bills.update_one({'id':bills[0]['id']},{'$set':{'data.payable':5001}})
                    await mark_inputs_changed(audit['id'])
                    return await original_db.energy_reviews.insert_one(record)
            class DatabaseDuringEdit:
                energy_reviews=ReviewsDuringEdit()
                def __getattr__(self,name):
                    return getattr(original_db,name)
            monkeypatch.setattr(routes,'db',DatabaseDuringEdit())
            try:
                conflicted_review=await c.post(base+'/professional-review',json=professional_body)
                assert conflicted_review.status_code==409,conflicted_review.text
                assert await db.energy_reviews.count_documents({'audit_id':audit['id']})==0
                assert (await c.get(base)).json()['status']=='under_review'
            finally:
                monkeypatch.setattr(routes,'db',original_db)
            # Inverse race: the form reads under_review, an attestation commits,
            # then that delayed form save must fail instead of leaving new data
            # marked completed. A retry sees completed and reopens the review.
            await login('client')
            from app.energy import workflow
            before_form=(await c.get(base+'/form')).json()
            original_cells=before_form['sections']['1_Project_Site']['cells']
            changed_cells={**original_cells,'D39':1400}
            save_body={'revision':before_form['revision'],'cells':changed_cells,'complete':True}
            interleaved_review=[]
            class AuditsDuringAttestation:
                def __getattr__(self,name):
                    return getattr(original_db.energy_audits,name)
                async def update_one(self,query,update,*args,**kwargs):
                    if query.get('id')==audit['id'] and 'form' in update.get('$set',{}) and not interleaved_review:
                        issued=await routes.professional_review(audit['id'],routes.ProfessionalReview(**professional_body),principals['auditor'])
                        interleaved_review.append(issued['id'])
                    return await original_db.energy_audits.update_one(query,update,*args,**kwargs)
            class DatabaseDuringAttestation:
                energy_audits=AuditsDuringAttestation()
                def __getattr__(self,name):
                    return getattr(original_db,name)
            monkeypatch.setattr(workflow,'db',DatabaseDuringAttestation())
            try:
                late_save=await c.put(base+'/form/1_Project_Site',json=save_body)
                assert late_save.status_code==409,late_save.text
            finally:
                monkeypatch.setattr(workflow,'db',original_db)
            assert len(interleaved_review)==1
            assert (await c.get(base)).json()['status']=='completed'
            after_race=(await c.get(base+'/form')).json()
            assert after_race['revision']==before_form['revision']
            assert after_race['sections']['1_Project_Site']['cells']==original_cells
            retried=await c.put(base+'/form/1_Project_Site',json=save_body)
            assert retried.status_code==200,retried.text
            assert (await c.get(base)).json()['status']=='under_review'
            assert await db.energy_reviews.count_documents({'id':interleaved_review[0],'status':'issued'})==1
            await login('auditor')
            professional=await c.post(base+'/professional-review',json=professional_body)
            assert professional.status_code==200,professional.text
            assert (await c.get(base)).json()['status']=='completed'
            await login('client')
            replacement = await c.put(base+'/bills/'+bills[0]['id']+'/file', files={'file': ('updated.pdf', pdf('Replacement bill with correction'), 'application/pdf')}, data={'consent': 'false'})
            assert replacement.status_code == 200, replacement.text
            assert replacement.json()['confirmed'] is False
            assert (await c.get(base+'/analysis')).json()['status'] == 'stale'
            assert (await c.put(base+'/bills/'+bills[0]['id'], json={'data': bills[0]['data'], 'sha256': bills[0]['sha256'], 'revision':bills[0]['revision']})).status_code == 409
            assert (await c.post(base+'/analysis/generate', json={})).status_code == 409
            # No guessed legacy event is added: current entries all have actors and timestamps.
            detail = (await c.get(base)).json()
            assert all(e.get('actor_name') and e.get('created_at') for e in detail['timeline'])
            assert detail['status']=='under_review'
            assert any(e['event']=='Audit reopened after evidence changed' for e in detail['timeline'])
            assert await db.energy_reviews.count_documents({'id':professional.json()['id']})==1
            # A slow upload reserves its period before external extraction. A concurrent
            # draft edit cannot strand that upload outside the audit's expected months.
            separate=(await c.post('/api/energy/drafts',json={'start':'2025-01'})).json()
            separate_base='/api/energy/audits/'+separate['id']
            entered,release=asyncio.Event(),asyncio.Event()
            from app.energy import routes
            async def delayed_extract(raw):
                entered.set()
                await release.wait()
                return normalize({'provider':'CI Utility'})
            monkeypatch.setattr(routes,'extract_pdf',delayed_extract)
            upload_task=asyncio.create_task(c.post(separate_base+'/bills',files={'file':('bill.pdf',pdf('Slow bill'), 'application/pdf')},data={'month':'2025-01','consent':'true'}))
            await asyncio.wait_for(entered.wait(),timeout=5)
            try:
                conflict=await c.put(separate_base+'/form/1_Project_Site',json={'revision':0,'cells':{},'start':'2024-01'})
                assert conflict.status_code==409,conflict.text
            finally:
                release.set()
            uploaded=await upload_task
            assert uploaded.status_code==200,uploaded.text
            separate_detail=(await c.get(separate_base)).json()
            assert separate_detail['start']=='2025-01'
            assert separate_detail['bills'][0]['month'] in separate_detail['expected']
            # Old applicable area is not silently relabelled as conditioned area.
            legacy=(await c.post('/api/energy/audits',json={'name':'Legacy building','city':'City','start':'2025-01','area':800})).json()
            legacy_form=(await c.get('/api/energy/audits/'+legacy['id']+'/form')).json()
            assert 'D42' not in legacy_form['sections']['1_Project_Site']['cells']
            assert legacy_form['migration_notes']
            # Reassign a real expert draft containing a stored PDF and an open request.
            url=separate_base+'/draft-work'
            assert (await c.put(url,json=expert)).status_code==200
            await login('admin')
            first={'auditor_id':principals['auditor']['id']}
            assert (await c.post(separate_base+'/assign',json=first)).status_code==200
            await login('auditor')
            assert (await c.put(url,json={'action':'awaiting_information','note':'Confirm usage'})).status_code==200
            await login('client')
            assert (await c.put(url,json={'action':'allow_submit','assignment_version':1})).status_code==200
            await login('admin')
            change={'auditor_id':principals['unassigned']['id'],'previous_id':first['auditor_id'],
                    'confirmed':True,'reason':'Leave','instructions':'Continue metering','assignment_version':1}
            moved=await c.post(separate_base+'/assign',json=change)
            assert moved.status_code==200,moved.text
            assert (await c.post(separate_base+'/assign',json=change)).status_code==409
            info=(await c.get(separate_base)).json()
            assert info['assignment_history'][-1]['reason']=='Leave'
            assert info['draft_stage']=='Awaiting information' and info['draft_note']=='Confirm usage'
            assert info['auditor_edit'] and not info['draft_submit'] and info['expert_request']['note']==expert['note']
            await login('client')
            assert (await c.put(url,json={'action':'allow_submit','assignment_version':1})).status_code==409
            original=separate_base+'/bills/'+uploaded.json()['id']+'/file'
            await login('auditor')
            for suffix_path in ('','/room','/form','/draft-work'):
                assert (await c.get(separate_base+suffix_path)).status_code==404
            assert (await c.get(original)).status_code==404
            assert (await c.post(separate_base+'/submit')).status_code==404
            await login('unassigned')
            assert (await c.get(original)).status_code==200
            assert (await c.get(separate_base+'/room')).status_code==200
            assert 'assignment_history' not in (await c.get(separate_base)).json()
            assert (await c.post(separate_base+'/submit')).status_code==403
            await login('admin')
            await db.energy_audits.update_one({'id':separate['id']},{'$set':{'status':'completed'}})
            reverse=dict(change,auditor_id=first['auditor_id'],previous_id=change['auditor_id'],assignment_version=2)
            assert (await c.post(separate_base+'/assign',json=reverse)).status_code==409
    asyncio.run(exercise())
