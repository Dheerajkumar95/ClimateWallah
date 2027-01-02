"""Public file serving from GridFS.

Replaces the old ``StaticFiles`` disk mount. URL scheme is preserved so every
image/document/evidence reference already stored in the database keeps working.
"""
from fastapi import APIRouter, HTTPException, Depends
from portal_auth import get_current_user
from app.api.collaboration import room
from fastapi.responses import Response

from app.services import storage, project_access as policy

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
    policy.require(project,user,role,"download")
    keys=policy.permitted_keys(project,user,role,"documents") if role in policy.MEMBER else None
    groups=[v for k,v in (project.get("evidence") or {}).items() if keys is None or k in keys]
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


def render_page(content,filename,page):
    from io import BytesIO
    from base64 import b64encode
    from PIL import Image, ImageOps
    try:
        if filename.lower().endswith(".pdf"):
            import fitz
            with fitz.open(stream=content,filetype="pdf") as pdf:
                pages=len(pdf)
                if not 1<=page<=pages:
                    raise ValueError
                sheet=pdf[page-1]
                zoom=min(3,1400/max(sheet.rect.width,sheet.rect.height))
                png=sheet.get_pixmap(matrix=fitz.Matrix(zoom,zoom),alpha=False).tobytes("png")
        else:
            with Image.open(BytesIO(content),formats=("JPEG","PNG","WEBP")) as img:
                if img.width*img.height>24000000 or page!=1:
                    raise ValueError
                pages=1
                img.thumbnail((1400,1400))
                out=BytesIO()
                ImageOps.exif_transpose(img).convert("RGB").save(out,"PNG")
                png=out.getvalue()
    except Exception as exc:
        raise HTTPException(422,"Preview unavailable. Choose a valid PDF, JPEG, PNG or WebP image.") from exc
    return {"pages":pages,"image":b64encode(png).decode("ascii")}


@router.get("/evidence/preview/{pid}/{source}/{fid}")
async def preview(pid:str,source:str,fid:str,page:int=1,user=Depends(get_current_user)):
    from fastapi.responses import JSONResponse
    from starlette.concurrency import run_in_threadpool
    from database import db
    p,role=await room(pid,user,fields=("template_snapshot","project_type","occupancy_type","evidence"))
    key=None
    if source=="chat":
        policy.require(p,user,role,"read_chat")
        row=await db.room_messages.find_one({"project":pid,"id":fid})
        key=row and row.get("key")
    elif source=="evidence":
        policy.require(p,user,role,"documents")
        for k,files in (p.get("evidence") or {}).items():
            match=next((f for f in files if f["id"]==fid),None)
            if match:
                if role in policy.MEMBER:
                    policy.criterion(p,user,role,"documents",k)
                key=f"evidence/{pid}/{match['filename']}"
                break
    data=await storage.open_by_key(key) if key else None
    if not data:
        raise HTTPException(404,"Attachment no longer available.")
    result=await run_in_threadpool(render_page,data[0],key,page)
    return JSONResponse(result,headers={"Cache-Control":"private, no-store"})
