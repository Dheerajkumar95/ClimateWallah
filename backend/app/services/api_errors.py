"""Shared HTTP error responses without echoing request bodies or exceptions."""
import logging
from uuid import uuid4

from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException

logger = logging.getLogger(__name__)


def response(status, detail, headers=None, reference=None):
    ref = reference or uuid4().hex
    return JSONResponse(status_code=status, content={"detail": detail, "request_id": ref},
                        headers={**(headers or {}), "Cache-Control": "no-store", "X-Request-ID": ref})


async def invalid_request(request, exc):
    # Keep FastAPI's list shape for clients but strip input, context and validator URLs.
    issues = [{"loc": list(e["loc"]), "msg": e["msg"], "type": e["type"]}
              for e in exc.errors()[:10]]
    return response(422, issues)


async def http_error(request, exc):
    if exc.status_code >= 500:
        return await unavailable(request, exc)
    return response(exc.status_code, exc.detail, exc.headers)


async def unavailable(request, exc):
    ref = uuid4().hex
    route = getattr(request.scope.get("route"), "path", "unmatched")
    status = exc.status_code if isinstance(exc, HTTPException) else 500
    logger.error("API failure ref=%s method=%s route=%s error=%s", ref, request.method, route, type(exc).__name__)
    return response(status, "Service unavailable. Please retry shortly.", getattr(exc, "headers", None), ref)


def install(app):
    app.add_exception_handler(RequestValidationError, invalid_request)
    app.add_exception_handler(HTTPException, http_error)
    app.add_exception_handler(Exception, unavailable)
