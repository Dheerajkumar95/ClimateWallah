import os
from pathlib import Path
from dotenv import load_dotenv
from motor.motor_asyncio import AsyncIOMotorClient

ROOT_DIR = Path(__file__).parent
load_dotenv(ROOT_DIR / ".env")

mongo_url = os.environ["MONGO_URL"]
client = AsyncIOMotorClient(mongo_url)
db = client[os.environ["DB_NAME"]]

async def workspace_indexes(database):
    members = database.team_members
    await members.create_index("id", unique=True)
    await members.create_index([("owner", 1), ("updated", -1)])
    await members.create_index([("owner", 1), ("uid", 1), ("status", 1)])
    await members.create_index([("email", 1), ("status", 1), ("expires", 1)])
    await members.create_index([("status", 1), ("expires", 1)])
    await database.notifications.create_index([("user_id", 1), ("id", 1)])


async def create_indexes():
    for source in (db.energy_audits, db.certification_projects):
        await source.create_index("updated_at")
        await source.create_index([("status", 1), ("updated_at", -1)])
    await db.energy_audits.create_index("created_at")
    await db.users.create_index([("role", 1), ("created_at", 1)])
    await db.payment_orders.create_index([("status", 1), ("paid_at", 1)])
    await db.auth_sessions.create_index("expires", expireAfterSeconds=0)
    await db.auth_sessions.create_index([("uid",1), ("role",1)])
    await db.room_messages.create_index([("project",1),("created_at",-1)])
    await db.room_messages.create_index([("project",1),("created_at",-1),("id",-1)])
    await db.room_messages.create_index([("project",1),("changed_at",-1),("id",-1)])
    for stamp in ("created_at","changed_at"):
        await db.room_messages.create_index([("project",1),("kind",1),(stamp,-1),("id",-1)])
    await db.room_messages.create_index([("project",1),("due",1),("id",1)])
    await db.certification_projects.create_index("members.id")
    await db.certification_projects.create_index([("client_id",1),("id",1)])
    await db.certification_projects.create_index([("id",1),("status",1)])
    await db.certification_projects.create_index([("client_id",1),("created_at",-1)])
    await db.certification_projects.create_index([("reviewer_id",1),("submitted_at",-1)])
    await db.certification_projects.create_index([("reviewer_id",1),("status",1)])
    await db.certification_projects.create_index("created_at")
    for stamp in ("created_at","changed_at"):
        await db.energy_messages.create_index([("audit_id",1),("kind",1),(stamp,-1),("id",-1)])
    await db.energy_events.create_index([("audit_id",1),("created_at",-1),("id",-1)])
    for col in (db.energy_messages,db.energy_bills):
        await col.create_index([("audit_id",1),("created_at",1)])
    for field in ("client_id","auditor_id"):
        await db.energy_audits.create_index([(field,1),("created_at",-1)])
    await db.admins.create_index("login_id", unique=True)
    await db.admins.create_index("email", unique=True)
    await db.services.create_index("slug", unique=True)
    await db.projects.create_index("slug", unique=True)
    await db.blog_posts.create_index("slug", unique=True)
    await db.login_attempts.create_index("identifier")
    await db.users.create_index("email", unique=True)
    await db.users.create_index("id")
    await db.users.create_index("public_id", unique=True, sparse=True)
    await db.users.create_index("role")
    await db.pending_registrations.create_index("email", unique=True)
    await db.pending_password_resets.create_index("user_id", unique=True)
    await db.certification_projects.create_index("client_id")
    await db.certification_projects.create_index("reviewer_id")
    await db.pending_reviewer_registrations.create_index("email", unique=True)
    await db.reviewer_applications.create_index("reviewer_id", unique=True)
    await db.reviewer_documents.create_index([("reviewer_id", 1), ("uploaded_at", -1)])
    await db.certification_types.create_index("code", unique=True)
    await db.certification_checklists.create_index(
        [("certification_code", 1), ("project_type", 1)], unique=True
    )
    await db.payment_orders.create_index(
    "razorpay_order_id",
    unique=True,
    partialFilterExpression={
        "razorpay_order_id": {"$type": "string"}
    }
)
    await db.payment_orders.create_index([("project_id", 1), ("status", 1)])
    await db.payment_orders.create_index("transaction_id", unique=True, sparse=True)
    await db.payment_orders.create_index([("created_at", -1), ("id", -1)])
    await db.payment_orders.create_index("request_key", unique=True, sparse=True)
    await db.payment_orders.create_index([("owner_id", 1), ("created_at", -1)])
    await db.reviewer_earnings.create_index(
        [("project_id", 1), ("reviewer_id", 1), ("kind", 1)], unique=True
    )
    await db.reviewer_earnings.create_index([("reviewer_id", 1), ("status", 1)])
    await db.payouts.create_index("id", unique=True)
    await db.payouts.create_index("manual_reference", unique=True, sparse=True)
    await db.reviewer_earnings.create_index("payout_id", sparse=True)
    await db.payouts.create_index("razorpay_payout_id", unique=True, sparse=True)
    await db.notifications.create_index([("user_id", 1), ("key", 1)], unique=True)
    await db.notifications.create_index([("user_id", 1), ("created_at", -1)])
    await db.audit_logs.create_index([("created_at", -1)])
    await db.audit_logs.create_index([("actor_id", 1), ("created_at", -1)])

    await db.energy_requests.create_index([("requested_by",1),("status",1)])
    await db.energy_audits.create_index("id", unique=True)
    await db.team_members.create_index([("uid", 1), ("status", 1), ("id", 1)])
    await db.energy_audits.create_index("audit_members.uid", sparse=True)
    await db.energy_audits.create_index("client_id")
    await db.energy_audits.create_index("auditor_id")
    await db.energy_bills.create_index([("audit_id",1),("month",1)], unique=True)
    await db.energy_bills.create_index([("audit_id",1),("sha256",1)], unique=True)

    await db.energy_assets.create_index([("audit_id",1),("tag",1)], unique=True)
    await db.energy_scenarios.create_index([("audit_id",1),("created_at",-1)])

    await db.energy_auditor_applications.create_index("email", unique=True)
    await db.energy_signup_limits.create_index("until", expireAfterSeconds=0)
    await db.energy_credentials.create_index("auditor_id")
    await db.energy_buildings.create_index("client_id")
    await db.energy_actions.create_index("audit_id")
    await db.energy_reviews.create_index("id", unique=True)
    await db.profile_avatars.create_index([("user_id", 1), ("role", 1)], unique=True)
    await db.notifications.create_index([("user_id", 1), ("read", 1), ("created_at", -1)])
    await db.energy_bills.create_index([("month", 1), ("confirmed", 1)])
    await db.energy_reviews.create_index("audit_id")
    await db.energy_visits.create_index([("audit_id", 1), ("created_at", -1)])
    await db.energy_events.create_index([("audit_id", 1), ("created_at", 1)])
    await db.energy_requests.create_index([("audit_id", 1), ("created_at", 1)])
    await db.energy_ai_reports.create_index("id", unique=True)
    await db.energy_ai_reports.create_index([("audit_id", 1), ("created_at", -1)])
    await db.energy_documents.create_index([("audit_id", 1), ("created_at", 1)])
