"""PDF upload, writable-region analysis, page preview rendering, and handwritten PDF export."""

from __future__ import annotations

import io
import json
import re
import uuid
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import fitz  # PyMuPDF

from .handwriting import DATA_DIR, render_text_block_image

PDFS_DIR = DATA_DIR / "pdfs"

LABEL_PATTERNS = re.compile(
    r"(답\s*[:：]|답변\s*[:：]|이름\s*[:：]|학번\s*[:：]|날짜\s*[:：]|"
    r"answer\s*[:：]|name\s*[:：]|date\s*[:：]|"
    r"жауабы\s*[:：]|аты-жөні\s*[:：]|күні\s*[:：])",
    re.IGNORECASE,
)
UNDERSCORE_PATTERN = re.compile(r"_{3,}|[（(]\s{3,}[)）]|\[?\s{4,}\]?")
QUESTION_PATTERN = re.compile(
    r"(^\s*(\d+[\.\)]|Q\d+[\.\):]?|문제\s*\d*|Тапсырма\s*\d*)|[?？]$|서술하시오|설명하시오|작성하시오)",
    re.IGNORECASE,
)


def _pdf_dir(doc_id: str) -> Path:
    safe_id = "".join(c for c in doc_id if c.isalnum() or c in "-_") or "doc"
    d = PDFS_DIR / safe_id
    d.mkdir(parents=True, exist_ok=True)
    return d


def _iou(a: Tuple[float, float, float, float], b: Tuple[float, float, float, float]) -> float:
    ax0, ay0, ax1, ay1 = a
    bx0, by0, bx1, by1 = b
    ix0, iy0 = max(ax0, bx0), max(ay0, by0)
    ix1, iy1 = min(ax1, bx1), min(ay1, by1)
    if ix1 <= ix0 or iy1 <= iy0:
        return 0.0
    inter = (ix1 - ix0) * (iy1 - iy0)
    area_a = max(1e-6, (ax1 - ax0) * (ay1 - ay0))
    area_b = max(1e-6, (bx1 - bx0) * (by1 - by0))
    return inter / min(area_a, area_b)


def _text_inside_rect(text_rects: List[Tuple[float, float, float, float]], rect: fitz.Rect) -> int:
    count = 0
    for tr in text_rects:
        r = fitz.Rect(tr)
        if rect.intersects(r):
            inter = rect & r
            if inter.get_area() > r.get_area() * 0.3:
                count += 1
    return count


def _find_nearby_context(
    reg: Dict[str, Any],
    blocks_info: List[Tuple[fitz.Rect, str]],
    pw: float,
    ph: float,
) -> str:
    """Find the closest question/label text above or to the left of a region."""
    rx0, ry0 = reg["x"] * pw, reg["y"] * ph
    ry1 = (reg["y"] + reg["h"]) * ph
    best_text = ""
    best_dist = float("inf")

    for b_rect, b_text in blocks_info:
        # Case 1: Same horizontal band, to the left of the region (or overlapping slightly)
        if b_rect.y1 >= ry0 - 8 and b_rect.y0 <= ry1 + 8 and b_rect.x0 <= rx0 + 30:
            dist = max(0.0, rx0 - b_rect.x1) + abs(b_rect.y0 - ry0) * 0.5
            if dist < best_dist:
                best_dist = dist
                best_text = b_text
        # Case 2: Above the region (within ~160pt)
        elif b_rect.y1 <= ry0 + 10 and (ry0 - b_rect.y1) <= 160:
            dist = (ry0 - b_rect.y1) + abs(b_rect.x0 - rx0) * 0.25
            if dist < best_dist:
                best_dist = dist
                best_text = b_text

    return " ".join(best_text.split())[:220]


def _analyze_page_regions(page: fitz.Page, page_index: int) -> List[Dict[str, Any]]:
    pw = float(page.rect.width) or 595.0
    ph = float(page.rect.height) or 842.0
    candidates: List[Dict[str, Any]] = []

    def add_candidate(
        rect: fitz.Rect,
        label: str,
        source_type: str,
        confidence: float,
        font_size: int = 16,
    ) -> None:
        x0 = max(0.01, min(0.98, rect.x0 / pw))
        y0 = max(0.01, min(0.98, rect.y0 / ph))
        x1 = max(x0 + 0.03, min(0.99, rect.x1 / pw))
        y1 = max(y0 + 0.018, min(0.99, rect.y1 / ph))
        if (x1 - x0) * pw < 28 or (y1 - y0) * ph < 12:
            return
        candidates.append({
            "id": uuid.uuid4().hex[:8],
            "page": page_index,
            "x": round(x0, 4),
            "y": round(y0, 4),
            "w": round(x1 - x0, 4),
            "h": round(y1 - y0, 4),
            "label": label,
            "source_type": source_type,
            "confidence": round(confidence, 2),
            "font_size": font_size,
            "text": "",
        })

    # 1. Interactive PDF Form Fields
    try:
        for widget in page.widgets() or []:
            if widget.field_type in (fitz.PDF_WIDGET_TYPE_TEXT, 7):
                lbl = widget.field_name or "입력 필드"
                add_candidate(widget.rect, f"폼 필드: {lbl}", "form_field", 0.98, font_size=14)
    except Exception:
        pass

    # Collect text blocks and spans
    text_dict = page.get_text("dict")
    text_rects: List[Tuple[float, float, float, float]] = []
    blocks_info: List[Tuple[fitz.Rect, str]] = []

    for block in text_dict.get("blocks", []):
        if block.get("type") != 0:
            continue
        b_rect = fitz.Rect(block["bbox"])
        text_rects.append(tuple(b_rect))
        block_lines_text: List[str] = []

        for line in block.get("lines", []):
            line_text = "".join(span.get("text", "") for span in line.get("spans", []))
            block_lines_text.append(line_text)
            l_rect = fitz.Rect(line["bbox"])

            # 2a. Underscore / blank bracket patterns
            if UNDERSCORE_PATTERN.search(line_text):
                r = fitz.Rect(l_rect.x0, max(0, l_rect.y0 - 6), max(l_rect.x1, l_rect.x0 + 120), l_rect.y1 + 2)
                add_candidate(r, "밑줄/빈칸 영역", "blank_line", 0.90, font_size=14)
                continue

            # 2b. Label patterns (e.g. "이름:", "Answer:", "Жауабы:") with space to the right
            m = LABEL_PATTERNS.search(line_text)
            if m and l_rect.x1 < pw * 0.72:
                rx0 = min(pw * 0.90, l_rect.x1 + 8)
                rx1 = pw * 0.92
                if rx1 - rx0 > 60:
                    r = fitz.Rect(rx0, max(0, l_rect.y0 - 3), rx1, l_rect.y1 + 4)
                    add_candidate(r, f"항목 입력 ({m.group(1).strip()})", "label_space", 0.85, font_size=14)

        full_block_text = "\n".join(block_lines_text).strip()
        if full_block_text:
            blocks_info.append((b_rect, full_block_text))

    # 3. Empty drawn rectangles / boxes / table cells
    try:
        for drawing in page.get_drawings():
            d_rect = drawing.get("rect")
            if not d_rect:
                continue
            r = fitz.Rect(d_rect)
            rw, rh = r.width, r.height
            # Ignore page borders or tiny decorative ticks
            if rw < 55 or rh < 18:
                continue
            if rw > pw * 0.93 and rh > ph * 0.85:
                continue
            if _text_inside_rect(text_rects, r) == 0:
                add_candidate(r, "빈 답안 박스", "empty_box", 0.88, font_size=15)
    except Exception:
        pass

    # 4. Whitespace gaps below question blocks
    blocks_info.sort(key=lambda item: (item[0].y0, item[0].x0))
    for idx, (b_rect, b_text) in enumerate(blocks_info):
        if not QUESTION_PATTERN.search(b_text):
            continue
        next_y = ph * 0.92
        for n_rect, _ in blocks_info[idx + 1 :]:
            if n_rect.y0 > b_rect.y1 + 6:
                next_y = min(next_y, n_rect.y0 - 6)
                break
        gap = next_y - (b_rect.y1 + 6)
        if gap >= 38:
            ans_rect = fitz.Rect(
                max(pw * 0.07, b_rect.x0),
                b_rect.y1 + 6,
                pw * 0.92,
                min(b_rect.y1 + 6 + min(gap, 220), next_y),
            )
            add_candidate(ans_rect, "문제 아래 답안 여백", "question_gap", 0.76, font_size=15)

    # Deduplicate overlapping regions (keep higher confidence)
    candidates.sort(key=lambda c: c["confidence"], reverse=True)
    kept: List[Dict[str, Any]] = []
    for c in candidates:
        c_box = (c["x"], c["y"], c["x"] + c["w"], c["y"] + c["h"])
        if any(_iou(c_box, (k["x"], k["y"], k["x"] + k["w"], k["y"] + k["h"])) > 0.45 for k in kept):
            continue
        kept.append(c)

    # Sort top-to-bottom, left-to-right for clean numbering
    kept.sort(key=lambda c: (round(c["y"], 2), round(c["x"], 2)))
    for i, item in enumerate(kept, start=1):
        item["label"] = f"#{i} {item['label']}"
        item["context_text"] = _find_nearby_context(item, blocks_info, pw, ph)
    return kept


def analyze_pdf(pdf_bytes: bytes, filename: str = "document.pdf") -> Dict[str, Any]:
    """Store uploaded PDF, render page previews, and detect writable regions."""
    doc_id = uuid.uuid4().hex[:12]
    doc_dir = _pdf_dir(doc_id)
    original_path = doc_dir / "original.pdf"
    original_path.write_bytes(pdf_bytes)

    doc = fitz.open(stream=pdf_bytes, filetype="pdf")
    pages: List[Dict[str, Any]] = []
    regions: List[Dict[str, Any]] = []

    for i, page in enumerate(doc):
        pix = page.get_pixmap(dpi=144, alpha=False)
        preview_name = f"page_{i}.png"
        (doc_dir / preview_name).write_bytes(pix.tobytes("png"))

        pages.append({
            "index": i,
            "width_pt": round(float(page.rect.width), 2),
            "height_pt": round(float(page.rect.height), 2),
            "preview_url": f"/api/pdf/{doc_id}/preview/{i}",
            "page_text": page.get_text("text").strip()[:3000],
        })
        regions.extend(_analyze_page_regions(page, i))

    meta = {
        "doc_id": doc_id,
        "filename": filename,
        "page_count": len(pages),
        "pages": pages,
        "regions": regions,
    }
    (doc_dir / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    doc.close()
    return meta


def get_pdf_preview_bytes(doc_id: str, page_index: int) -> Optional[bytes]:
    path = _pdf_dir(doc_id) / f"page_{page_index}.png"
    if not path.exists():
        return None
    return path.read_bytes()


def _overlay_regions_on_page(
    page: fitz.Page,
    page_idx: int,
    regions: List[Dict[str, Any]],
    profile_id: str,
    ink_color: str,
    jitter: float,
    scale: float,
) -> List[str]:
    """Composite handwritten text images onto a single PyMuPDF page."""
    pw, ph = float(page.rect.width), float(page.rect.height)
    missing_chars: List[str] = []
    missing_seen = set()

    for idx, reg in enumerate(regions):
        if int(reg.get("page", 0)) != page_idx:
            continue
        text = (reg.get("text") or "").strip()
        if not text:
            continue

        x = max(0.0, min(1.0, float(reg.get("x", 0))))
        y = max(0.0, min(1.0, float(reg.get("y", 0))))
        w = max(0.02, min(1.0 - x, float(reg.get("w", 0.2))))
        h = max(0.015, min(1.0 - y, float(reg.get("h", 0.05))))
        font_size_pt = max(8, min(48, int(reg.get("font_size", 15))))

        target_rect = fitz.Rect(x * pw, y * ph, (x + w) * pw, (y + h) * ph)
        img, missing = render_text_block_image(
            text=text,
            width_px=max(20, int(target_rect.width * scale)),
            height_px=max(20, int(target_rect.height * scale)),
            font_size_px=int(font_size_pt * scale),
            profile_id=profile_id,
            ink_color=ink_color,
            jitter=jitter,
            seed=1000 + page_idx * 100 + idx,
        )
        for ch in missing:
            if ch not in missing_seen:
                missing_seen.add(ch)
                missing_chars.append(ch)

        buf = io.BytesIO()
        img.save(buf, format="PNG")
        page.insert_image(target_rect, stream=buf.getvalue(), overlay=True)

    return missing_chars


def render_composite_page_preview(
    doc_id: str,
    page_index: int,
    regions: List[Dict[str, Any]],
    profile_id: str = "default",
    ink_color: str = "black",
    jitter: float = 0.35,
) -> Tuple[bytes, List[str]]:
    """Render a single PDF page with handwriting overlaid as a PNG preview."""
    original_path = _pdf_dir(doc_id) / "original.pdf"
    if not original_path.exists():
        raise FileNotFoundError(f"PDF document '{doc_id}' not found")

    doc = fitz.open(str(original_path))
    if page_index < 0 or page_index >= len(doc):
        doc.close()
        raise IndexError(f"Page {page_index} out of range")

    page = doc[page_index]
    missing = _overlay_regions_on_page(page, page_index, regions, profile_id, ink_color, jitter, scale=2.0)
    pix = page.get_pixmap(dpi=144, alpha=False)
    png_bytes = pix.tobytes("png")
    doc.close()
    return png_bytes, missing


def export_handwritten_pdf(
    doc_id: str,
    regions: List[Dict[str, Any]],
    profile_id: str = "default",
    ink_color: str = "black",
    jitter: float = 0.35,
) -> Tuple[bytes, List[str]]:
    """Render user handwriting into the specified PDF regions and return final PDF bytes."""
    original_path = _pdf_dir(doc_id) / "original.pdf"
    if not original_path.exists():
        raise FileNotFoundError(f"PDF document '{doc_id}' not found")

    doc = fitz.open(str(original_path))
    all_missing: List[str] = []
    missing_seen = set()

    for page_idx in range(len(doc)):
        missing = _overlay_regions_on_page(doc[page_idx], page_idx, regions, profile_id, ink_color, jitter, scale=3.0)
        for ch in missing:
            if ch not in missing_seen:
                missing_seen.add(ch)
                all_missing.append(ch)

    out_bytes = doc.tobytes(deflate=True)
    doc.close()
    return out_bytes, all_missing
