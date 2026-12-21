# import os
# import logging
# import httpx

# logger = logging.getLogger(__name__)

# EMAIL_BASE_URL = "https://integrations.emergentagent.com"
# EMAIL_KEY = os.environ.get("EMERGENT_EMAIL_KEY")
# EMAIL_FROM_NAME = os.environ.get("EMAIL_FROM_NAME", "Resilient Earth Solutions")
# NOTIFY_EMAIL = os.environ.get("ENQUIRY_NOTIFY_EMAIL")


# async def send_enquiry_notification(enquiry: dict):
#     if not EMAIL_KEY or not NOTIFY_EMAIL:
#         logger.warning("Email not configured; skipping enquiry notification")
#         return
#     rows = "".join(
#         f"<tr><td style='padding:6px 12px;font-weight:600;color:#133A26'>{k}</td>"
#         f"<td style='padding:6px 12px;color:#1C211E'>{v or '-'}</td></tr>"
#         for k, v in [
#             ("Name", enquiry.get("name")),
#             ("Email", enquiry.get("email")),
#             ("Phone", enquiry.get("phone")),
#             ("Company", enquiry.get("company")),
#             ("Subject", enquiry.get("subject")),
#             ("Service of Interest", enquiry.get("service_of_interest")),
#             ("Source Page", enquiry.get("source_page")),
#         ]
#     )
#     html = f"""
#     <table style="width:100%;max-width:600px;font-family:Arial,sans-serif;border-collapse:collapse">
#       <tr><td style="background:#133A26;color:#F8F9F7;padding:20px;font-size:18px;font-weight:700">
#         New Enquiry — Resilient Earth Solutions</td></tr>
#       <tr><td style="padding:16px"><table style="width:100%;border-collapse:collapse">{rows}</table></td></tr>
#       <tr><td style="padding:0 16px 20px 16px">
#         <div style="font-weight:600;color:#133A26;margin-bottom:6px">Message</div>
#         <div style="color:#1C211E;line-height:1.5">{enquiry.get('message','')}</div></td></tr>
#     </table>
#     """
#     payload = {
#         "to": [NOTIFY_EMAIL],
#         "subject": f"New Enquiry: {enquiry.get('subject') or enquiry.get('name')}",
#         "html": html,
#         "from_name": EMAIL_FROM_NAME,
#     }
#     if enquiry.get("email"):
#         payload["contact_email"] = enquiry["email"]
#     try:
#         async with httpx.AsyncClient(timeout=30) as client:
#             resp = await client.post(
#                 f"{EMAIL_BASE_URL}/api/v1/email/send",
#                 headers={"X-Email-Key": EMAIL_KEY},
#                 json=payload,
#             )
#         resp.raise_for_status()
#     except Exception as e:
#         logger.error(f"Enquiry email failed: {e}")


# async def send_otp_email(to_email: str, name: str, otp: str) -> bool:
#     """Send a 6-digit registration OTP. Returns True on success."""
#     if not EMAIL_KEY:
#         logger.warning("Email not configured; skipping OTP email")
#         return False
#     html = f"""
#     <table style="width:100%;max-width:560px;margin:0 auto;font-family:Arial,sans-serif;border-collapse:collapse">
#       <tr><td style="background:#101827;color:#EAFBF4;padding:24px;font-size:18px;font-weight:700">
#         Resilient Earth Solutions — Verify your email</td></tr>
#       <tr><td style="padding:24px;color:#1C211E;line-height:1.6">
#         <p style="margin:0 0 12px 0">Hi {name or 'there'},</p>
#         <p style="margin:0 0 18px 0">Use the verification code below to complete your registration for the RES Client Certification Portal. This code expires in <strong>5 minutes</strong>.</p>
#         <div style="font-size:34px;font-weight:800;letter-spacing:10px;color:#009C72;background:#EAFBF4;border:1px solid #E2E7EC;border-radius:12px;padding:18px;text-align:center">{otp}</div>
#         <p style="margin:18px 0 0 0;color:#64748b;font-size:13px">If you did not request this, you can safely ignore this email.</p>
#       </td></tr>
#     </table>
#     """
#     payload = {
#         "to": [to_email],
#         "subject": f"Your RES verification code: {otp}",
#         "html": html,
#         "from_name": EMAIL_FROM_NAME,
#     }
#     try:
#         async with httpx.AsyncClient(timeout=30) as client:
#             resp = await client.post(
#                 f"{EMAIL_BASE_URL}/api/v1/email/send",
#                 headers={"X-Email-Key": EMAIL_KEY},
#                 json=payload,
#             )
#         resp.raise_for_status()
#         return True
#     except Exception as e:
#         logger.error(f"OTP email failed: {e}")
#         return False
import os
import ssl
import asyncio
import smtplib
import logging
from pathlib import Path
from html import escape
from email.message import EmailMessage
from email.utils import formataddr

from dotenv import load_dotenv

load_dotenv(Path(__file__).resolve().parent / ".env")

logger = logging.getLogger(__name__)


def env_bool(name: str, default: bool = False) -> bool:
    value = os.getenv(name)
    if value is None:
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


EMAIL_ENABLED = env_bool("EMAIL_ENABLED", False)

SMTP_HOST = os.getenv("SMTP_HOST", "").strip()
SMTP_PORT = int(os.getenv("SMTP_PORT", "587"))
SMTP_USERNAME = os.getenv("SMTP_USERNAME", "").strip()

# Google App Password mein visible spaces automatically remove honge.
SMTP_PASSWORD = os.getenv("SMTP_PASSWORD", "").replace(" ", "").strip()

SMTP_FROM_EMAIL = (
    os.getenv("SMTP_FROM_EMAIL", "").strip() or SMTP_USERNAME
)

SMTP_FROM_NAME = (
    os.getenv("SMTP_FROM_NAME", "").strip()
    or os.getenv("EMAIL_FROM_NAME", "").strip()
    or "Resilient Earth Solutions"
)

SMTP_REPLY_TO = os.getenv("SMTP_REPLY_TO", "").strip()
SMTP_USE_TLS = env_bool("SMTP_USE_TLS", True)
SMTP_USE_SSL = env_bool("SMTP_USE_SSL", False)
SMTP_TIMEOUT_SECONDS = int(os.getenv("SMTP_TIMEOUT_SECONDS", "20"))

NOTIFY_EMAIL = (
    os.getenv("ENQUIRY_NOTIFY_EMAIL", "").strip()
    or SMTP_REPLY_TO
    or SMTP_FROM_EMAIL
)


def missing_email_settings() -> list[str]:
    if not EMAIL_ENABLED:
        return ["EMAIL_ENABLED=true"]

    required = {
        "SMTP_HOST": SMTP_HOST,
        "SMTP_USERNAME": SMTP_USERNAME,
        "SMTP_PASSWORD": SMTP_PASSWORD,
        "SMTP_FROM_EMAIL": SMTP_FROM_EMAIL,
    }

    return [name for name, value in required.items() if not value]


def branded_email(body: str) -> str:
    # Existing transactional templates are trusted HTML generated server-side.
    # Strip document wrappers where older templates already include them.
    import re
    match=re.search(r'<body\b[^>]*>([\s\S]*?)</body\s*>',body,re.I)
    if match: body=match.group(1)
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
    <body style="margin:0;padding:0;background:#eff5f2;font-family:Arial,Helvetica,sans-serif;color:#243447">
    <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background:#eff5f2"><tr><td align="center" style="padding:24px 12px">
    <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:600px;background:white;border:1px solid #dce3e9;border-radius:12px;overflow:hidden">
    <tr><td style="background:#103e34;border-bottom:4px solid #10a878;padding:22px 28px;color:white"><div style="font-size:24px;font-weight:bold;letter-spacing:-.5px">ClimateWallah</div><div style="font-size:11px;color:#bcdfd1;margin-top:5px;letter-spacing:1px">BUILDINGS &nbsp; / &nbsp; ENERGY &nbsp; / &nbsp; IMPACT</div></td></tr>
    <tr><td style="padding:28px;line-height:1.65;font-size:15px;overflow-wrap:anywhere">{body}</td></tr>
    <tr><td style="padding:20px 28px;background:#f8fafb;border-top:1px solid #dce3e9;color:#64748b;font-size:12px;line-height:1.6"><strong style="color:#243447">ClimateWallah</strong><br>Automated service notification from your ClimateWallah workspace.<br>For help, use the contact details provided by your account administrator.</td></tr>
    </table></td></tr></table></body></html>"""


def send_email_sync(
    to_email: str,
    subject: str,
    plain_body: str,
    html_body: str,
    attachments: list[dict] | None = None,
) -> None:
    from demo_guard import is_demo_email
    if is_demo_email(to_email):
        logger.info("Demonstration email suppressed.")
        return
    if SMTP_USE_TLS and SMTP_USE_SSL:
        raise RuntimeError(
            "SMTP_USE_TLS and SMTP_USE_SSL cannot both be true."
        )

    message = EmailMessage()
    message["From"] = formataddr(
        ("ClimateWallah", SMTP_FROM_EMAIL)
    )
    message["To"] = to_email
    message["Subject"] = subject

    if SMTP_REPLY_TO:
        message["Reply-To"] = SMTP_REPLY_TO

    message.set_content(plain_body)
    message.add_alternative(branded_email(html_body), subtype="html")
    for attachment in attachments or []:
        content = attachment.get("content")
        if not content:
            continue
        mime = attachment.get("content_type") or "application/octet-stream"
        maintype, _, subtype = mime.partition("/")
        message.add_attachment(
            content, maintype=maintype or "application", subtype=subtype or "octet-stream",
            filename=attachment.get("filename") or "attachment",
        )

    ssl_context = ssl.create_default_context()

    if SMTP_USE_SSL:
        with smtplib.SMTP_SSL(
            SMTP_HOST,
            SMTP_PORT,
            timeout=SMTP_TIMEOUT_SECONDS,
            context=ssl_context,
        ) as smtp:
            smtp.login(SMTP_USERNAME, SMTP_PASSWORD)
            smtp.send_message(message)
        return

    with smtplib.SMTP(
        SMTP_HOST,
        SMTP_PORT,
        timeout=SMTP_TIMEOUT_SECONDS,
    ) as smtp:
        smtp.ehlo()

        if SMTP_USE_TLS:
            smtp.starttls(context=ssl_context)
            smtp.ehlo()

        smtp.login(SMTP_USERNAME, SMTP_PASSWORD)
        smtp.send_message(message)


async def send_email(
    to_email: str,
    subject: str,
    plain_body: str,
    html_body: str,
    attachments: list[dict] | None = None,
) -> bool:
    from demo_guard import suppress_demo_email
    try:
        if await suppress_demo_email(to_email):
            logger.info("Demonstration email suppressed.")
            return False
    except Exception:
        logger.error("Email recipient policy could not be checked; delivery postponed.")
        return False
    missing = missing_email_settings()

    if missing:
        logger.warning(
            "Email not configured; missing settings: %s",
            ", ".join(missing),
        )
        return False

    try:
        await asyncio.to_thread(
            send_email_sync,
            to_email,
            subject,
            plain_body,
            html_body,
            attachments,
        )
        logger.info("Email sent successfully.")
        return True

    except smtplib.SMTPAuthenticationError:
        logger.error(
            "SMTP authentication failed. Check SMTP_USERNAME "
            "and Google App Password."
        )
        return False

    except Exception as exc:
        logger.error(
            "SMTP email delivery failed: %s",
            type(exc).__name__,
        )
        return False


async def send_otp_email(to_email: str, name: str, otp: str) -> bool:
    safe_name=escape(name or 'there')
    safe_otp=escape(otp)
    plain_body=f"Hi {name or 'there'},\n\nYour ClimateWallah verification code is: {otp}\nThis code expires in 5 minutes.\nIf you did not request it, ignore this email."
    html_body=f"""<div style="display:none;max-height:0;overflow:hidden">Your verification code expires in five minutes. Keep it private.</div>
    <div style="color:#087555;letter-spacing:1px;font-weight:bold;font-size:12px;margin-bottom:10px">ACCOUNT SECURITY</div>
    <h1 style="font-size:25px;color:#133e32;margin:0 0 18px">Verify your email</h1>
    <p>Hi {safe_name},</p><p>Enter this one-time code in your ClimateWallah window to continue.</p>
    <div style="font-size:32px;font-weight:bold;letter-spacing:5px;text-align:center;padding:18px 4px;background:#edf7f2;border:1px solid #bddbce;border-radius:8px;color:#065f46">{safe_otp}</div>
    <p>This code expires in <strong>5 minutes</strong>. ClimateWallah staff will never ask for your code.</p>
    <p style="color:#64748b;font-size:13px">If you did not request this code, you may safely ignore this email.</p>"""
    return await send_email(to_email,'Your ClimateWallah verification code',plain_body,html_body)


async def send_enquiry_notification(enquiry: dict) -> bool:
    if not NOTIFY_EMAIL:
        logger.warning(
            "ENQUIRY_NOTIFY_EMAIL is not configured."
        )
        return False

    details = [
        ("Name", enquiry.get("name")),
        ("Email", enquiry.get("email")),
        ("Phone", enquiry.get("phone")),
        ("Company", enquiry.get("company")),
        ("Subject", enquiry.get("subject")),
        (
            "Service of Interest",
            enquiry.get("service_of_interest"),
        ),
        ("Source Page", enquiry.get("source_page")),
    ]

    rows = "".join(
        f"""
        <tr>
            <td style="
                padding:8px 12px;
                font-weight:600;
                color:#103e34;
            ">
                {escape(str(key))}
            </td>
            <td style="
                padding:8px 12px;
                color:#111827;
            ">
                {escape(str(value or "-"))}
            </td>
        </tr>
        """
        for key, value in details
    )

    safe_message = escape(
        str(enquiry.get("message") or "-")
    ).replace("\n", "<br>")

    html_body = f"""
    <div style="
        max-width:600px;
        margin:0 auto;
        font-family:Arial,sans-serif;
        border:1px solid #E4E7EC;
        border-radius:14px;
        overflow:hidden;
    ">
        <div style="
            background:#103e34;
            color:#FFFFFF;
            padding:20px;
            font-size:18px;
            font-weight:700;
        ">
            New RES Website Enquiry
        </div>

        <div style="padding:20px;">
            <table style="
                width:100%;
                border-collapse:collapse;
            ">
                {rows}
            </table>

            <div style="
                margin-top:18px;
                padding:14px;
                background:#F6F8FA;
                border-radius:10px;
                color:#111827;
            ">
                <strong>Message</strong>
                <div style="margin-top:8px;">
                    {safe_message}
                </div>
            </div>
        </div>
    </div>
    """

    plain_body = (
        "A new RES website enquiry has been received.\n\n"
        f"Name: {enquiry.get('name') or '-'}\n"
        f"Email: {enquiry.get('email') or '-'}\n"
        f"Phone: {enquiry.get('phone') or '-'}\n"
        f"Message: {enquiry.get('message') or '-'}"
    )

    return await send_email(
        to_email=NOTIFY_EMAIL,
        subject=(
            "New RES enquiry: "
            f"{enquiry.get('subject') or enquiry.get('name') or 'Website'}"
        ),
        plain_body=plain_body,
        html_body=html_body,
    )