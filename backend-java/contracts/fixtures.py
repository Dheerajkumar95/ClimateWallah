"""Synthetic records for the FastAPI/Java comparison. Shapes come from the repository's own demo dataset.

Nothing here is copied from a customer record. Demo markers are removed so that ordinary business rules apply.
"""
import copy
import sys
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

BACKEND = Path(__file__).resolve().parents[2] / 'backend'
sys.path.insert(0, str(BACKEND))
PASSWORD = 'Synthetic-Contract-42'
ROOT_LOGIN = 'admin'
PERMISSIONS = ('energy', 'certification', 'checklists', 'billing', 'people', 'audit')
NOW = datetime.now(timezone.utc)


def at(days=0):
    return (NOW - timedelta(days=days)).isoformat()


def dataset():
    from demo_seed import TAGS, build_dataset, ident
    rows = build_dataset(date(2026, 11, 30))
    old = {ident('audit', person, site, year) for person in (1, 2) for site in (1, 2) for year in (2025, 2026)}
    keep = {}
    users = {ident('user', role, n) for role in ('client', 'auditor', 'reviewer') for n in (1, 2)}
    for name, docs in rows.items():
        selected = []
        for row in docs:
            row = copy.deepcopy(row)
            for tag in (*TAGS, 'outbound_email_disabled'):
                row.pop(tag, None)
            if name == 'users':
                if row['id'] not in users:
                    continue
                row.update(email=row['email'].replace('@gmail.com', '@example.com'), registration_source='contract',
                           public_id=row['public_id'].replace('DEMO', 'TEST'))
            elif name == 'energy_buildings':
                if row['client_id'] not in users:
                    continue
            elif name == 'energy_audits':
                if row['id'] not in old:
                    continue
            elif name == 'certification_projects':
                if row['client_id'] not in users or row['reporting_year'] < 2026:
                    continue
            elif name == 'notifications':
                if row['user_id'] not in users:
                    continue
            elif row.get('audit_id') not in old:
                continue
            selected.append(row)
        keep[name] = selected
    return keep, ident


def accounts(hashed, root):
    allow = dict.fromkeys(PERMISSIONS, 'manage')
    base = dict(password_hash=hashed, active=True, delegated=True, grant_history=[], created_at=at(9), updated_at=at(9),
                must_change_password=False, created_by=root)
    return [dict(base, id='admin-' + key, login_id='desk-' + key, email=key + '@example.org', name=key.title() + ' Desk', **extra)
            for key, extra in dict(
                manage=dict(permissions=allow, blocked_actions=[]),
                view=dict(permissions=dict.fromkeys(PERMISSIONS, 'view'), blocked_actions=[]),
                none=dict(permissions={}, blocked_actions=[]),
                blocked=dict(permissions=allow, blocked_actions=['assign', 'finalize', 'payouts', 'gateway', 'publish',
                                                                 'credentials', 'awards', 'assign_audits'])).items()]


def extras(rows, ident):
    client, other = ident('user', 'client', 1), ident('user', 'client', 2)
    reviewer, auditor = ident('user', 'reviewer', 1), ident('user', 'auditor', 1)
    project, audit = ident('project', 1, 1, 2026), ident('audit', 1, 1, 2025)
    quote = dict(base_paise=10000, gst_rate=18, gst_paise=1800, total_paise=11800, product='certification')
    paid = dict(kind='project_review', currency='INR', provider='razorpay', status='paid', gateway_revision=0,
                amount_paise=11800, quote=quote, key_id='rzp_test_fixture')
    earning = dict(currency='INR', payment_mode='live', professional_role='reviewer', reviewer_id=reviewer,
                   assignment_version=0, base_paise=29900, gst_rate=0, gst_paise=0, gross_paise=29900, kind='project_review')
    return {
        'leads': [dict(id=f'lead-{n}', name=f'Lead {n}', company='', email=f'lead{n}@example.com', phone='', source='assessment',
                       interested_service='', message='', status='New', admin_note='', follow_up_date='', utm_source='',
                       utm_medium='', utm_campaign='', ref_id='', created_at=at(n)) for n in (1, 2, 3)],
        'enquiries': [dict(id=f'enquiry-{n}', name='Sample', email='ask@example.com', phone='1234567890', company='Sample Works',
                           subject='', service_of_interest='Audit', message='Please advise', source_page='', status='New',
                           admin_note='', ip='127.0.0.9', ts=NOW.timestamp() - 86400 * n, created_at=at(n)) for n in (1, 2)],
        'bookings': [dict(id='booking-1', name='Sample', company='', email='ask@example.com', phone='1234567890', service='Audit',
                          project_type='', preferred_date='2027-02-10', preferred_time='10:00', meeting_mode='', project_location='',
                          message='', status='New', admin_note='', ip='127.0.0.9', ts=NOW.timestamp() - 86400, created_at=at(1))],
        'payment_orders': [
            dict(paid, id='order-1', owner_id=client, project_id=project, request_key='client:one', created_at=at(3), updated_at=at(3),
                 paid_at=at(3), provider_order_id='order_AA1', razorpay_order_id='order_AA1', transaction_id='pay_AA1'),
            dict(paid, id='order-2', owner_id=client, project_id=ident('project', 1, 2, 2026), request_key='client:two', status='failed',
                 created_at=at(2), updated_at=at(2), provider_order_id='order_AA2', razorpay_order_id='order_AA2'),
            dict(paid, id='order-3', owner_id=reviewer, project_id=None, kind='reviewer_monthly_plan', request_key='plan:one',
                 quote=dict(quote, plan_days=30, limit=0), created_at=at(4), updated_at=at(4), paid_at=at(4),
                 provider_order_id='order_AA3', razorpay_order_id='order_AA3', transaction_id='pay_AA3')],
        'reviewer_earnings': [
            dict(earning, id='earning-1', project_id=ident('project', 1, 1, 2026), project_name='First', status='pending', created_at=at(5)),
            dict(earning, id='earning-2', project_id='finished-project', project_name='Finished', status='approved', created_at=at(6))],
        'payouts': [dict(id='payout-1', reviewer_id=reviewer, reviewer_name='Nandita Sen', professional_role='reviewer', amount_paise=29900,
                         currency='INR', earning_ids=['earning-old'], provider='manual', status='ready_for_transfer',
                         created_at=at(8), updated_at=at(8))],
        'audit_logs': [dict(id='audit-log-1', actor_id='seed', actor_email='desk@example.org', actor_role='admin',
                            action='billing_settings_updated', entity_type='billing_settings', entity_id='billing',
                            summary='Billing and pricing settings updated', metadata={'gst_rate': 18}, created_at=at(2))],
        'ghg_calculations': [dict(id='ghg-1', organization='Sample', name='Sample', email='ask@example.com', reporting_period='2025',
                                  total_kg=12500.0, total_t=12.5, scopes={}, source='Synthetic', created_at=at(2))],
        'assessment_results': [dict(id='result-1', reference='ASM-1', name='Sample', email='ask@example.com', score=60, created_at=at(2))],
        'certification_results': [dict(id='result-2', reference='CRT-1', name='Sample', email='ask@example.com', created_at=at(2))],
        'energy_tariffs': [dict(id='tariff-1', provider='BESCOM', tariff='HT-2A', unit='kVA', start='2025-01', end='2025-12', rate=300.0,
                                floor=.75, absolute_floor=0.0, historical_required=False, source='Synthetic order', approved=True,
                                approved_by='seed', created_at=at(20))],
        'room_messages': [dict(id='message-1', project=project, body='Please check the drawing', kind='Task', due='2027-01-31', role='reviewer',
                               sender=reviewer, name='Nandita Sen', created_at=at(3), changed_at=at(3), delivered=[], seen=[])],
        'invitations': [dict(_id=client + '|client2@example.com', id='invite-1', owner=client, inviter='Aarav Mehta', name='Kavya Sharma',
                             designation='Architect', email='client2@example.com', level='viewer', status='pending', expires=at(-5),
                             updated=at(1), history=[dict(actor='Aarav Mehta', at=at(1), kind='Invitation sent')])],
    }


def install(db):
    """Add the shared records to a database that the FastAPI application has already initialized."""
    import bcrypt
    hashed = bcrypt.hashpw(PASSWORD.encode(), bcrypt.gensalt(10)).decode()
    root = db.admins.find_one({'login_id': ROOT_LOGIN})['id']
    rows, ident = dataset()
    for user in rows['users']:
        user['password_hash'] = hashed
    more = extras(rows, ident)
    more['team_members'] = more.pop('invitations')
    rows['admins'] = accounts(hashed, root)
    for name, docs in more.items():
        rows.setdefault(name, []).extend(docs)
    # Give every row its own time, so that sorted lists have one correct order.
    for name in ('certification_projects', 'energy_audits', 'notifications', 'users'):
        for n, row in enumerate(rows[name]):
            for key in ('created_at', 'updated_at'):
                if row.get(key):
                    row[key] = (datetime.fromisoformat(row[key]) + timedelta(minutes=n)).isoformat()
    for name, docs in rows.items():
        if docs:
            db[name].insert_many(docs)
    import gridfs
    from bson import ObjectId
    from demo_seed import PROFILES, sample_bill_pdf
    bucket = gridfs.GridFSBucket(db, 'energy_files')
    building = rows['energy_buildings'][0]
    for bill in rows['energy_bills']:
        raw = sample_bill_pdf(bill, building, PROFILES[0])
        bucket.upload_from_stream_with_id(ObjectId(bill['file_id']), 'bill.pdf', raw,
                                          metadata=dict(audit_id=bill['audit_id'], bill_id=bill['id'], content_type='application/pdf'))
    return dict(root=root, ident=ident)
