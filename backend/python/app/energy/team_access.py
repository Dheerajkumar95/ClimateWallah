"""Per-audit grants. Existing owner-only endpoints never inherit delegated access."""
from datetime import datetime, timedelta, timezone
from typing import Literal
from fastapi import Depends
from pydantic import BaseModel, ConfigDict, Field
from demo_guard import require_same_demo_scope
from .form_schema import get_schema
from .routes import router, db, fail, now, client_write, require_role

BILLS = '11_Energy_Bills'
DOCS = '12_Document_Checklist'
CLIENT = require_role('client')
SUMMARY = ('id', 'name', 'city', 'status', 'start', 'expected', 'is_demo', 'workflow_version')
OPEN = {'draft', 'changes_requested'}


def presets():
    keys = [s['id'] for s in get_schema()['sections']]
    view = dict.fromkeys(keys, 'view')
    edit = dict.fromkeys(keys, 'edit')
    return {'viewer': view, 'contributor': {**view, DOCS:'edit'},
            'editor': edit, 'manager': {**edit, 'remove_documents':'edit'}}


class Change(BaseModel):
    model_config = ConfigDict(extra='forbid')
    version: int = Field(ge=0)
    action: Literal['assign','remove','auditor','accept','decline']
    ids: list[str] = Field(default_factory=list, max_length=100)
    level: Literal['viewer','contributor','editor','manager','custom'] = 'viewer'
    sections: dict[str, Literal['view','edit']] = Field(default_factory=dict, max_length=80)
    enabled: bool = False
    chat: bool = False


def member(a, uid):
    return next((m for m in a.get('audit_members', []) if m['uid'] == uid), None)


async def active(a, u, m):
    if not m or not await db.team_members.find_one(
        {'owner':a['client_id'], 'uid':u['id'], 'id':m['team_id'], 'status':'active'}, {'_id':1}):
        fail('Audit not found', 404)
    require_same_demo_scope(a, u)


async def scoped(aid, u, section=None, edit=False):
    from .routes import access
    if u['role'] != 'client':
        a = await access(aid, u)
        if edit and (u['role'] != 'auditor' or not a.get('auditor_edit') or
                     (a['status'] not in {'assigned','under_review','changes_requested'} and
                      not (a['status']=='draft' and a.get('draft_authorized')))):
            fail('The owner must allow editing for this assigned audit.', 403)
        return a
    a = await db.energy_audits.find_one({'id':aid,'status':{'$ne':'deleted'},
        '$or':[{'client_id':u['id']},{'audit_members.uid':u['id']}]}, {'_id':0,'access_history':0})
    if not a:
        fail('Audit not found', 404)
    if a['client_id'] == u['id']:
        return a
    m = member(a, u['id'])
    await active(a, u, m)
    if not m['accepted']:
        fail('Accept your audit invitation first.', 403)
    rights = m['sections']
    if a['status'] not in OPEN:
        rights = {k:'view' for k in rights if k != 'remove_documents'}
    a['shared_access'] = rights
    a['chat_access'] = bool(m.get('chat'))
    if section and (section not in rights or (edit and rights[section] != 'edit')):
        fail('Permission required for this audit section.', 403)
    return a


def visible_form(a, bills):
    from .workflow import form_payload
    if 'shared_access' not in a:
        return form_payload(a, bills)
    rights = a['shared_access']
    from .workflow import form_state
    form = form_state(a)
    form['sections'] = {k:v for k,v in form['sections'].items() if k in rights}
    form['current_section'] = next((s['id'] for s in get_schema()['sections'] if s['id'] in rights), None)
    form.pop('migration_notes', None)
    data = form_payload({**a,'form':form}, bills if BILLS in rights else None)
    data['calculated'] = {k:v for k,v in data['calculated'].items() if k in rights}
    data['progress']['total'] = len([k for k in rights if k != 'remove_documents'])
    return data


async def shared_detail(a):
    rights = a['shared_access']
    result = {k:a[k] for k in SUMMARY if k in a}
    if a.get('expert_request') and a['status']=='draft':
        result['expert_stage']=a.get('draft_stage')
    result['shared_access'] = rights
    result['chat_access'] = a.get('chat_access',False)
    if BILLS in rights:
        result['bills'] = await db.energy_bills.find({'audit_id':a['id']},{'_id':0,'file_id':0,'replacement_history':0}).to_list(300)
        result['analysis'] = {'confirmed_bills':sum(bool(b.get('confirmed')) for b in result['bills'])}
    if DOCS in rights:
        result['documents'] = await db.energy_documents.find({'audit_id':a['id']},{'_id':0,'file_id':0}).to_list(100)
    result['form_progress'] = visible_form(a,result.get('bills'))['progress']
    return result


@router.get('/shared')
async def shared(u=Depends(CLIENT)):
    teams = await db.team_members.distinct('id',{'uid':u['id'],'status':'active'})
    if not teams:
        return []
    rows = []
    async for a in db.energy_audits.find({'audit_members.uid':u['id'],'status':{'$ne':'deleted'}},
            {**dict.fromkeys(SUMMARY,1),'audit_members':{'$elemMatch':{'uid':u['id']}},'access_version':1}):
        m = member(a,u['id'])
        if m['team_id'] in teams and (m['accepted'] or m['expires'] > now()):
            rows.append({**{k:a[k] for k in SUMMARY if k in a},'shared':True,'level':m['level'],
                         'pending':not m['accepted'],'expires':m['expires'],'version':a['access_version']})
    return rows


@router.get('/audits/{id}/access')
async def directory(id:str, u=Depends(CLIENT)):
    a = await db.energy_audits.find_one({'id':id,'client_id':u['id'],'status':{'$ne':'deleted'}},
        {'audit_members':1,'access_version':1,'auditor_id':1,'auditor_edit':1,'access_history':{'$slice':-100}})
    if not a:
        fail('Audit not found',404)
    team = await db.team_members.find({'owner':u['id'],'status':'active'},
        {'_id':0,'uid':1,'id':1,'name':1,'designation':1,'email':1}).to_list(1000)
    return {'team':team,'members':a.get('audit_members',[]),'history':a.get('access_history',[])[::-1],
            'version':a.get('access_version',0),'auditor':a.get('auditor_id'),'enabled':bool(a.get('auditor_edit')),
            'sections':[{'id':s['id'],'title':s['title']} for s in get_schema()['sections']], 'presets':presets()}


@router.put('/audits/{id}/access')
async def change(id:str, data:Change, u=Depends(client_write)):
    responding = data.action in ('accept','decline')
    scope = {'audit_members.uid':u['id']} if responding else {'client_id':u['id']}
    a = await db.energy_audits.find_one({'id':id,'status':{'$ne':'deleted'},**scope},
        {'_id':0,'name':1,'status':1,'expert_request.at':1,'audit_members':1,'access_version':1,'auditor_id':1,'client_id':1,'is_demo':1,'demo_batch_id':1})
    if not a:
        fail('Audit not found',404)
    if data.version != a.get('access_version',0):
        fail('Access changed. Refresh and try again.',409)
    members = {m['uid']:m for m in a.get('audit_members',[])}
    event = {'at':now(),'actor':u.get('name'),'action':data.action}
    patch = {}
    targets = []
    if responding:
        m = members.get(u['id'])
        await active(a,u,m)
        if m['accepted'] or m['expires'] <= now():
            fail('Invitation expired or already handled.',409)
        if data.action == 'accept':
            m['accepted'] = True
        else:
            del members[u['id']]
    elif data.action == 'auditor':
        if a.get('expert_request') and a['status']=='draft':
            fail('Editing is included during expert preparation.',409)
        if not a.get('auditor_id'):
            fail('Assign an auditor first.',409)
        patch['auditor_edit'] = data.enabled
        if not data.enabled:
            patch['draft_submit'] = False
        event.update(enabled=data.enabled, auditor=a['auditor_id'])
    elif data.action == 'remove':
        if len(data.ids)!=1 or data.ids[0] not in members:
            fail('Select an assigned member.',422)
        old = members.pop(data.ids[0])
        event.update(names=[old['name']],before=old['sections'])
    else:
        if not data.ids or len(set(data.ids))!=len(data.ids) or u['id'] in data.ids:
            fail('Select distinct team members.',422)
        choices = presets()
        rights = data.sections if data.level=='custom' else choices[data.level]
        if not rights or not rights.keys() <= choices['viewer'].keys() | {'remove_documents'} or (
            'remove_documents' in rights and (rights.get(DOCS) != 'edit' or rights['remove_documents'] != 'edit')):
            fail('Select valid audit sections.',422)
        people = await db.team_members.find({'owner':u['id'],'uid':{'$in':data.ids},'status':'active'},
            {'uid':1,'id':1,'name':1,'is_demo':1,'demo_batch_id':1}).to_list(101)
        if {p['uid'] for p in people} != set(data.ids):
            fail('Choose active members of My Team.',422)
        expires = (datetime.now(timezone.utc)+timedelta(days=7)).isoformat()
        event.update(names=[p['name'] for p in people],level=data.level,sections=rights,chat=data.chat)
        for person in people:
            require_same_demo_scope(person,u)
            uid = person['uid']
            old = members.get(uid,{})
            accepted = old.get('team_id') == person['id'] and old.get('accepted',False)
            members[uid] = {'uid':uid,'team_id':person['id'],'name':person['name'],'level':data.level,
                            'accepted':accepted,'chat':data.chat,'sections':rights,'expires':expires}
            targets.append((uid,accepted))
    patch['audit_members'] = list(members.values())
    guard = {'id':id,'status':{'$ne':'deleted'},'client_id':a['client_id'],'auditor_id':a.get('auditor_id'),
             'access_version':a.get('access_version')}
    saved = await db.energy_audits.update_one(guard,{'$set':patch,'$inc':{'access_version':1},
        '$push':{'access_history':event}})
    if not saved.modified_count:
        fail('Access changed. Refresh and try again.',409)
    if targets:
        from .routes import uid as new_id
        from demo_guard import demo_tags
        await db.notifications.insert_many([{**demo_tags(a),'id':new_id(),'key':new_id(),'user_id':target,
            'title':('Audit access updated' if accepted else 'Audit invitation'),'message':a['name']+' · Open AI Energy Audit',
            'href':'/portal/energy','level':'info','read':False,'created_at':now()} for target,accepted in targets])
    return {'version':data.version+1}
