"""Positive and negative business flows. Each step checks the reply and the records it changed on both sides."""
import json
import traceback

from flow import Flow

PDF = b'%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj 2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj ' \
      b'3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n'


def png(size=8):
    import io
    from PIL import Image
    out = io.BytesIO()
    Image.new('RGB', (size * 40, size * 20), (20, 120, 80)).save(out, 'PNG')
    return out.getvalue()


def pdf(text='Synthetic drawing'):
    import io
    from reportlab.pdfgen import canvas
    out = io.BytesIO()
    page = canvas.Canvas(out, invariant=1)
    page.drawString(40, 700, text)
    page.save()
    return out.getvalue()


def certification(stack, results):
    f = Flow(stack, results, 'certification')
    s = f.step
    ident = stack.info['ident']
    reviewer, second = ident('user', 'reviewer', 1), ident('user', 'reviewer', 2)
    body = dict(name='Contract Tower', certification_type='IGBC', project_type='Commercial', occupancy_type='owner',
                building_info={'built_up_area': 20000, 'area_unit': 'sq ft'}, location={'city': 'Pune'})
    s('short name', 'POST', '/api/client/projects', 'client', dict(body, name='x'), expect=422)
    s('unknown type', 'POST', '/api/client/projects', 'client', dict(body, project_type='Castle'), expect=422)
    s('reviewer cannot create', 'POST', '/api/client/projects', 'reviewer', body, expect=403)
    s('create', 'POST', '/api/client/projects', 'client', body, save={'pid': 'id'})
    base = '/api/client/projects/{pid}'
    s('detail', 'GET', base, 'client')
    whole, _ = s('admin detail', 'GET', '/api/admin/portal/certification-projects/{pid}', 'root')
    cats = whole.data['template']['categories']
    s('other client', 'GET', base, 'other', expect=404)
    s('contacts', 'PUT', base + '/contacts', 'client', [dict(role='Project manager', name='Meera Joshi', email='meera@example.com', phone='9876543210')])
    s('assessment', 'GET', base + '/assessment', 'client')
    credit = next(r for r in cats[0]['criteria'] if not r['mandatory'])
    # Claim the larger credits only. This passes the rating threshold with fewer uploads.
    ranked = sorted((r for c in cats for r in c['criteria'] if not r['mandatory']), key=lambda r: -r['max_points'])
    chosen, total = {credit['id']}, 0
    for row in ranked:
        if total < 62:
            chosen.add(row['id'])
            total += row['max_points']
    for n, cat in enumerate(cats):
        answers = {r['id']: {'met': True} for r in cat['criteria'] if r['mandatory']}
        if n == 0:
            s('unmet prerequisites', 'PUT', base + '/assessment/' + cat['slug'], 'client', dict(responses={}, completed_categories=[cat['id']]), expect=400)
            s('unknown criterion', 'PUT', base + '/assessment/' + cat['slug'], 'client', dict(responses={'nope': {'met': True}}), expect=422)
            s('too many points', 'PUT', base + '/assessment/' + cat['slug'], 'client', dict(responses={credit['id']: {'claimed_points': 99}}), expect=422)
            s('locked section', 'PUT', base + '/assessment/' + cats[1]['slug'], 'client', dict(responses={}), expect=403)
        for row in cat['criteria']:
            if row['id'] in chosen:
                answers[row['id']] = {'claimed_points': row['max_points'], 'notes': 'As designed'}
        s('save section', 'PUT', base + '/assessment/' + cat['slug'], 'client', dict(responses=answers, completed_categories=[cat['id']]))
        s('read section', 'GET', base + '/assessment/' + cat['slug'], 'client')
    s('missing evidence', 'POST', base + '/submit', 'client', expect=422)
    s('upload without a stage', 'POST', base + '/files', 'client', dict(criterion_id=credit['id']), files={'file': ('a.pdf', pdf(), 'application/pdf')}, save={'loose': 'id'})
    s('delete evidence', 'DELETE', base + '/files/{loose}?criterion_id=' + credit['id'], 'client')
    s('unknown stage', 'POST', base + '/files', 'client', dict(criterion_id=credit['id'], stage='Later'), files={'file': ('a.pdf', pdf(), 'application/pdf')}, expect=422)
    s('empty file', 'POST', base + '/files', 'client', dict(criterion_id=credit['id']), files={'file': ('a.pdf', b'', 'application/pdf')}, expect=422)
    s('wrong type', 'POST', base + '/files', 'client', dict(criterion_id=credit['id']), files={'file': ('a.exe', b'MZ', 'application/pdf')}, expect=400)
    s('upload', 'POST', base + '/files', 'client', dict(criterion_id=credit['id'], stage='Precertification'), files={'file': ('plan.pdf', pdf(), 'application/pdf')}, save={'file': 'id', 'url': 'url'})
    s('replace', 'POST', base + '/files', 'client', dict(criterion_id=credit['id'], replace_id='{file}'), files={'file': ('plan-2.pdf', pdf('Second'), 'application/pdf')},
      save={'file': 'id', 'url': 'url'})
    s('media upload', 'POST', base + '/files', 'client', dict(scope='media'), files={'file': ('site.png', png(), 'image/png')}, save={'media': 'id'})
    s('media delete', 'DELETE', base + '/files/{media}', 'client')
    from fixtures import at
    version = lambda actor='client': s('refresh version', 'GET', '/api/collaboration/{pid}', actor, save={'version': 'updated_at'})
    for cat in cats:
        for row in cat['criteria']:
            if row['id'] != credit['id'] and (row['mandatory'] or row['id'] in chosen):
                s('evidence', 'POST', base + '/files', 'client', dict(criterion_id=row['id'], stage='Precertification'), files={'file': ('proof.pdf', pdf(row['id']), 'application/pdf')},
                  save={'proof': 'id'})
    s('checkout preview', 'GET', base + '/review-quote', 'client')
    s('submit', 'POST', base + '/submit', 'client')
    s('submit twice', 'POST', base + '/submit', 'client', expect=409)
    s('locked after submission', 'PUT', base + '/assessment/' + cats[0]['slug'], 'client', dict(responses={}), expect=409)
    s('handoff before approval', 'GET', base + '/handoff', 'client', expect=409)
    s('admin list', 'GET', '/api/admin/portal/certification-projects', 'root')
    s('assignment options', 'GET', '/api/admin/portal/certification-projects/assignment/options', 'root')
    give = dict(project_id='{pid}', reviewer_id=reviewer, due_date='2027-03-01', priority='high', instructions='Check drawings')
    s('view only admin assigns', 'POST', '/api/admin/portal/assign', 'view', give, expect=403)
    s('blocked admin assigns', 'POST', '/api/admin/portal/assign', 'blocked', give, expect=403)
    s('unknown reviewer', 'POST', '/api/admin/portal/assign', 'manage', dict(give, reviewer_id='nobody'), expect=404)
    s('assign', 'POST', '/api/admin/portal/assign', 'manage', give)
    s('assign the same reviewer', 'POST', '/api/admin/portal/assign', 'manage', give, expect=409)
    desk = '/api/reviewer/projects/{pid}'
    s('reviewer assignments', 'GET', '/api/reviewer/assignments', 'reviewer')
    s('reviewer detail', 'GET', desk, 'reviewer')
    s('another reviewer', 'GET', desk, 'reviewer2', expect=404)
    move = dict(give, previous_id=reviewer, reviewer_id=second, assignment_version=1, reason='Schedule conflict', confirmed=True)
    s('replace without confirmation', 'POST', '/api/admin/portal/assign', 'manage', dict(move, confirmed=False), expect=422)
    s('replace without reason', 'POST', '/api/admin/portal/assign', 'manage', dict(move, reason=' '), expect=422)
    s('replace with stale version', 'POST', '/api/admin/portal/assign', 'manage', dict(move, assignment_version=0), expect=409)
    s('replace reviewer', 'POST', '/api/admin/portal/assign', 'manage', move)
    s('previous reviewer lost access', 'GET', desk, 'reviewer', expect=404)
    s('previous reviewer lost the room', 'GET', '/api/collaboration/{pid}', 'reviewer', expect=404)
    s('previous reviewer cannot forward', 'POST', desk + '/forward', 'reviewer', {}, expect=404)
    s('stale unassign', 'POST', '/api/admin/portal/projects/{pid}/unassign?assignment_version=1', 'manage', expect=409)
    s('unassign', 'POST', '/api/admin/portal/projects/{pid}/unassign?assignment_version=2', 'manage')
    s('unassign twice', 'POST', '/api/admin/portal/projects/{pid}/unassign?assignment_version=3', 'manage', expect=409)
    s('assign again', 'POST', '/api/admin/portal/assign', 'manage', dict(give, assignment_version=3))
    keys = [r['id'] for c in cats for r in c['criteria'] if r['mandatory'] or r['id'] in chosen]
    s('evidence review', 'POST', desk + '/evidence/{file}/review', 'reviewer', dict(criterion_id=credit['id'], status='approved', comment='Clear'))
    s('evidence review with unknown status', 'POST', desk + '/evidence/{file}/review', 'reviewer', dict(criterion_id=credit['id'], status='maybe'), expect=422)
    s('recommendation', 'PUT', desk + '/recommendations', 'reviewer', dict(recommendations={credit['id']: dict(recommended_points=1, feedback='Add a plan')}, reviewer_comment='First pass'))
    s('recommendation above limit', 'PUT', desk + '/recommendations', 'reviewer', dict(recommendations={credit['id']: dict(recommended_points=99)}), expect=422)
    s('draft recommendation stays private', 'GET', base + '/assessment/' + cats[0]['slug'], 'client')
    s('empty change request', 'POST', desk + '/request-changes', 'reviewer', dict(comment=' '), expect=422)
    s('request changes', 'POST', desk + '/request-changes', 'reviewer', dict(comment='Update the plan'))
    s('client sees shared review', 'GET', base + '/assessment/' + cats[0]['slug'], 'client')
    s('replace evidence', 'POST', base + '/files', 'client', dict(criterion_id=credit['id'], replace_id='{file}'),
      files={'file': ('plan-2.pdf', pdf('Second'), 'application/pdf')}, save={'file': 'id'})
    s('replace old evidence again', 'POST', base + '/files', 'client', dict(criterion_id=credit['id'], replace_id='missing'),
      files={'file': ('plan-3.pdf', pdf('Third'), 'application/pdf')}, expect=409)
    s('revise', 'PUT', base + '/assessment/' + cats[0]['slug'], 'client', dict(responses={credit['id']: {'claimed_points': credit['max_points'], 'notes': 'Revised'}}))
    s('submit again', 'POST', base + '/submit', 'client')
    s('forward with open decisions', 'POST', desk + '/forward', 'reviewer', {}, expect=409)
    room = '/api/collaboration/{pid}'
    s('decision without version', 'POST', room + '/decision/' + credit['id'], 'reviewer', dict(action='approve', version='old'), expect=409)
    s('version', 'GET', desk, 'reviewer', save={'version': 'updated_at'})
    s('request without feedback', 'POST', room + '/decision/' + credit['id'], 'reviewer', dict(action='request', version='{version}'), expect=422)
    s('criterion change request', 'POST', room + '/decision/' + credit['id'], 'reviewer', dict(action='request', feedback='Confirm the revision', version='{version}'))
    s('stale decision', 'POST', room + '/decision/' + credit['id'], 'reviewer', dict(action='approve', version='{version}'), expect=409)
    s('version', 'GET', base, 'client', save={'version': 'updated_at'})
    fix = dict(version='{version}', reply='Updated', response={'claimed_points': 1, 'notes': 'Updated'})
    s('reviewer cannot correct', 'POST', room + '/correction/' + credit['id'], 'reviewer', fix, expect=403)
    s('correction without reply', 'POST', room + '/correction/' + credit['id'], 'client', dict(fix, reply=' '), expect=409)
    s('correction', 'POST', room + '/correction/' + credit['id'], 'client', fix)
    for key in keys:
        s('version', 'GET', desk, 'reviewer', save={'version': 'updated_at'})
        s('approve', 'POST', room + '/decision/' + key, 'reviewer', dict(action='approve', version='{version}'))
    s('activity', 'GET', room + '/activity?offset=0', 'client')
    s('forward', 'POST', desk + '/forward', 'reviewer', dict(comment='Ready'))
    s('forward twice', 'POST', desk + '/forward', 'reviewer', {}, expect=409)
    s('review locked', 'PUT', desk + '/recommendations', 'reviewer', dict(recommendations={}), expect=409)
    end = '/api/admin/portal/projects/{pid}/finalize'
    final = {r['id']: ({'met': True} if r['mandatory'] else {'final_points': r['max_points'] if r['id'] != credit['id'] else 1}) for c in cats for r in c['criteria'] if r['id'] in keys}
    cert = dict(number='CW-CONTRACT-1', issued_date='2027-03-02', valid_until='2030-03-01', notes='Synthetic')
    s('blocked admin finalizes', 'POST', end, 'blocked', dict(decision='certified', final=final, certificate=cert), expect=403)
    s('unknown decision', 'POST', end, 'manage', dict(decision='maybe', final=final), expect=422)
    s('certify without number', 'POST', end, 'manage', dict(decision='certified', final=final), expect=400)
    s('certify with missing prerequisites', 'POST', end, 'manage', dict(decision='certified', final={}, certificate=cert), expect=422)
    s('finalize', 'POST', end, 'manage', dict(decision='certified', final=final, certificate=cert))
    s('finalize twice', 'POST', end, 'manage', dict(decision='certified', final=final, certificate=cert), expect=409)
    s('handoff copy', 'GET', base + '/handoff', 'client')
    s('client result', 'GET', base, 'client')
    s('admin result', 'GET', '/api/admin/portal/certification-projects/{pid}', 'root')
    for kind in ('certificate', 'docket', 'review-report'):
        s(kind + ' as client', 'GET', '/api/uploads/certificates/{pid}-' + kind + '.pdf', 'client')
        s(kind + ' as other client', 'GET', '/api/uploads/certificates/{pid}-' + kind + '.pdf', 'other', expect=404)
    filing = dict(expected_revision=0, status='Filed', reference='EXT-1', occurred='2026-12-01')
    s('client files award', 'POST', room + '/award/filing', 'client', filing, expect=403)
    s('filing', 'POST', room + '/award/filing', 'root', filing)
    s('stale filing', 'POST', room + '/award/filing', 'root', filing, expect=409)
    s('award upload', 'POST', room + '/award/upload', 'root', dict(number='IGBC-1', level='Gold'), files={'file': ('award.pdf', pdf('Award'), 'application/pdf')}, save={'award': 'id'})
    s('award hidden before publication', 'GET', room + '/award/status', 'client')
    s('award file hidden', 'GET', room + '/award/pdf', 'client', expect=404)
    s('award with wrong number', 'POST', room + '/award/{award}/publish', 'root', dict(number='X', verified_against_authority=True), expect=403)
    s('award without attestation', 'POST', room + '/award/{award}/publish', 'root', dict(number='IGBC-1', verified_against_authority=False), expect=422)
    s('award publication', 'POST', room + '/award/{award}/publish', 'root', dict(number='IGBC-1', verified_against_authority=True))
    s('award status', 'GET', room + '/award/status', 'client')
    s('award file', 'GET', room + '/award/pdf', 'client')
    s('notices', 'GET', '/api/workspace/notifications', 'client')


def scenario_list():
    import scenarios_energy
    import scenarios_money
    import scenarios_people
    import scenarios_rest
    import scenarios_site
    return [certification, *scenarios_energy.SCENARIOS, *scenarios_site.SCENARIOS, *scenarios_rest.SCENARIOS, *scenarios_money.SCENARIOS, *scenarios_people.SCENARIOS]


def run(stack, results, only=None):
    for scenario in scenario_list():
        if only and scenario.__name__ not in only.split(','):
            continue
        try:
            scenario(stack, results)
        except Exception as failure:
            traceback.print_exc()
            results.broken(scenario.__name__, failure)
