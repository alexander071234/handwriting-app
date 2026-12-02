"""FastAPI server for the Handwriting Assignment Studio."""

from __future__ import annotations

import io
import json
import socket
from pathlib import Path
from typing import Any, Dict, List

from fastapi import FastAPI, File, HTTPException, UploadFile
from fastapi.responses import FileResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from .charsets import get_charset_catalog
from .handwriting import (
    add_glyph_sample,
    delete_char_samples,
    get_profile_status,
    render_text_block_image,
)
from .pdf_engine import (
    analyze_pdf,
    export_handwritten_pdf,
    get_pdf_preview_bytes,
    render_composite_page_preview,
)

BASE_DIR = Path(__file__).resolve().parent.parent
FRONTEND_DIR = BASE_DIR / "frontend"
APP_VERSION = "0.2.0"

app = FastAPI(title="Handwriting Assignment Studio", version=APP_VERSION)


class GlyphSubmission(BaseModel):
    char: str = Field(..., min_length=1, max_length=1)
    strokes: List[List[List[float]]]


class PreviewRequest(BaseModel):
    text: str = Field(..., min_length=1, max_length=2000)
    ink_color: str = "black"
    jitter: float = Field(0.35, ge=0.0, le=1.0)
    font_size: int = Field(28, ge=12, le=72)
    width: int = Field(760, ge=100, le=2000)
    height: int = Field(220, ge=60, le=1200)


class ExportPdfRequest(BaseModel):
    regions: List[Dict[str, Any]]
    profile_id: str = "default"
    ink_color: str = "black"
    jitter: float = Field(0.35, ge=0.0, le=1.0)


@app.get("/api/health")
def health() -> Dict[str, str]:
    return {"status": "ok"}


@app.get("/api/version")
def api_version() -> Dict[str, str]:
    return {"version": APP_VERSION}


@app.get("/api/network-info")
def api_network_info() -> Dict[str, Any]:
    ip = "127.0.0.1"
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
    except OSError:
        pass
    return {"ip": ip, "port": 8000, "url": f"http://{ip}:8000"}


@app.get("/api/charsets")
def api_charsets() -> Dict[str, Any]:
    return get_charset_catalog()


@app.get("/api/profile/{profile_id}/status")
def api_profile_status(profile_id: str) -> Dict[str, Any]:
    return get_profile_status(profile_id)


@app.post("/api/profile/{profile_id}/glyph")
def api_add_glyph(profile_id: str, body: GlyphSubmission) -> Dict[str, Any]:
    try:
        sample = add_glyph_sample(profile_id, body.char, body.strokes)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    status = get_profile_status(profile_id)
    return {"sample": sample, "status": status}


@app.delete("/api/profile/{profile_id}/glyph/{char}")
def api_delete_glyph(profile_id: str, char: str) -> Dict[str, Any]:
    removed = delete_char_samples(profile_id, char)
    return {"removed": removed, "status": get_profile_status(profile_id)}


@app.post("/api/profile/{profile_id}/preview")
def api_preview_handwriting(profile_id: str, body: PreviewRequest) -> Response:
    img, missing = render_text_block_image(
        text=body.text,
        width_px=body.width,
        height_px=body.height,
        font_size_px=body.font_size,
        profile_id=profile_id,
        ink_color=body.ink_color,
        jitter=body.jitter,
    )
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    headers = {"X-Missing-Chars": json.dumps(missing, ensure_ascii=True)}
    return Response(content=buf.getvalue(), media_type="image/png", headers=headers)


@app.post("/api/pdf/analyze")
async def api_pdf_analyze(file: UploadFile = File(...)) -> Dict[str, Any]:
    raw = await file.read()
    if not raw or not raw.lstrip().startswith(b"%PDF"):
        raise HTTPException(status_code=400, detail="유효한 PDF 파일이 아닙니다.")
    try:
        return analyze_pdf(raw, filename=file.filename or "document.pdf")
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"PDF 분석 중 오류가 발생했습니다: {exc}") from exc


@app.get("/api/pdf/{doc_id}/preview/{page_index}")
def api_pdf_preview(doc_id: str, page_index: int) -> Response:
    data = get_pdf_preview_bytes(doc_id, page_index)
    if data is None:
        raise HTTPException(status_code=404, detail="페이지 미리보기를 찾을 수 없습니다.")
    return Response(content=data, media_type="image/png")


@app.post("/api/pdf/{doc_id}/preview-composite/{page_index}")
def api_pdf_preview_composite(doc_id: str, page_index: int, body: ExportPdfRequest) -> Response:
    try:
        png_bytes, missing = render_composite_page_preview(
            doc_id=doc_id,
            page_index=page_index,
            regions=body.regions,
            profile_id=body.profile_id,
            ink_color=body.ink_color,
            jitter=body.jitter,
        )
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except IndexError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"미리보기 합성 오류: {exc}") from exc

    headers = {"X-Missing-Chars": json.dumps(missing, ensure_ascii=True)}
    return Response(content=png_bytes, media_type="image/png", headers=headers)


@app.post("/api/pdf/{doc_id}/export")
def api_pdf_export(doc_id: str, body: ExportPdfRequest) -> Response:
    try:
        pdf_bytes, missing = export_handwritten_pdf(
            doc_id=doc_id,
            regions=body.regions,
            profile_id=body.profile_id,
            ink_color=body.ink_color,
            jitter=body.jitter,
        )
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"PDF 생성 중 오류가 발생했습니다: {exc}") from exc

    headers = {
        "Content-Disposition": f'attachment; filename="handwritten_{doc_id}.pdf"',
        "X-Missing-Chars": json.dumps(missing, ensure_ascii=True),
    }
    return Response(content=pdf_bytes, media_type="application/pdf", headers=headers)


if FRONTEND_DIR.exists():
    app.mount("/static", StaticFiles(directory=str(FRONTEND_DIR)), name="static")


@app.get("/manifest.json")
def manifest() -> FileResponse:
    return FileResponse(str(FRONTEND_DIR / "manifest.json"), media_type="application/manifest+json")


@app.get("/sw.js")
def service_worker() -> FileResponse:
    return FileResponse(str(FRONTEND_DIR / "sw.js"), media_type="application/javascript")


@app.get("/")
def index() -> FileResponse:
    index_path = FRONTEND_DIR / "index.html"
    if not index_path.exists():
        raise HTTPException(status_code=404, detail="Frontend not found")
    return FileResponse(str(index_path))
