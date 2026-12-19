"""Public file serving from GridFS.

Replaces the old ``StaticFiles`` disk mount. URL scheme is preserved so every
image/document/evidence reference already stored in the database keeps working.
"""
from fastapi import APIRouter, HTTPException, Depends
from portal_auth import get_current_user
from app.api.collaboration import room
from fastapi.responses import Response

from app.services import storage

router = APIRouter(prefix="/api/uploads")


async def _serve(key: str) -> Response:
    result = await storage.open_by_key(key)
    if not result:
        raise HTTPException(status_code=404, detail="File not found")
    data, doc = result
    meta = doc.get("metadata") or {}
    ctype = storage.safe_content_type(key, meta.get("contentType"))
    original = meta.get("originalName", key.rsplit("/", 1)[-1])
    disposition = "inline" if ctype.startswith(("image/", "application/pdf")) else "attachment"
    return Response(
        content=data,
        media_type=ctype,
        headers={
            "Content-Disposition": storage.content_disposition(disposition, original),
            "Cache-Control": "public, max-age=86400",
            "Content-Security-Policy": "sandbox",
            "X-Content-Type-Options": "nosniff",
        },
    )


@router.get("/images/{filename}")
async def get_image(filename: str):
    return await _serve(f"images/{filename}")


@router.get("/documents/{filename}")
async def get_document(filename: str):
    return await _serve(f"documents/{filename}")


@router.get("/certificates/{filename}")
async def get_certificate(filename: str, user=Depends(get_current_user)):
    for suffix in ("-certificate.pdf", "-docket.pdf", "-review-report.pdf"):
        if filename.endswith(suffix):
            project, role = await room(filename[:-len(suffix)],user)
            if role not in ("admin","owner","reviewer") or not project.get("official_record"):
                raise HTTPException(404,"Document unavailable.")
            response = await _serve(f"certificates/{filename}")
            response.headers["Cache-Control"] = "private, no-store"
            return response
    raise HTTPException(404,"Document unavailable.")


@router.get("/evidence/{project_id}/{filename}")
async def get_evidence(project_id: str, filename: str, user=Depends(get_current_user)):
    project, role = await room(project_id,user)
    groups = list((project.get("evidence") or {}).values())
    if role in ("owner","reviewer","admin"):
        groups.append(project.get("media",[]))
    if not any(f.get("filename")==filename for group in groups for f in group):
        raise HTTPException(404,"Evidence unavailable.")
    response = await _serve(f"evidence/{project_id}/{filename}")
    response.headers["Cache-Control"] = "private, no-store"
    return response


@router.get("/payment/{filename}")
async def get_payment_asset(filename: str):
    return await _serve(f"payment/{filename}")
