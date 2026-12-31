"""Run the unmodified FastAPI application with its payment client pointed at the loopback fixture."""
import os

from app.services import razorpay_service

razorpay_service.API_BASE = 'http://127.0.0.1:%d/v1' % int(os.environ['CW_CONTRACT_GATEWAY_PORT'])

from server import app  # noqa: E402,F401
