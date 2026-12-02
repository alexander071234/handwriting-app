"""Handwriting profile storage, Hangul Jamo composition, and stroke-to-image rendering."""

from __future__ import annotations

import json
import math
import random
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from PIL import Image, ImageDraw, ImageFont

from .charsets import (
    BOTTOM_VOWELS,
    CHOSEONG_LIST,
    COMPOUND_JONGSEONG,
    JONGSEONG_LIST,
    JUNGSEONG_LIST,
    RIGHT_VOWELS,
    evaluate_profile_sufficiency,
)

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = BASE_DIR / "data"
PROFILES_DIR = DATA_DIR / "profiles"

INK_COLORS: Dict[str, Tuple[int, int, int, int]] = {
    "black": (22, 24, 29, 235),
    "blue": (18, 56, 148, 235),
    "navy": (14, 32, 82, 240),
    "pencil": (78, 82, 90, 200),
}


def _ensure_profile_dir(profile_id: str) -> Path:
    safe_id = "".join(c for c in profile_id if c.isalnum() or c in "-_") or "default"
    pdir = PROFILES_DIR / safe_id
    pdir.mkdir(parents=True, exist_ok=True)
    return pdir


def _glyphs_path(profile_id: str) -> Path:
    return _ensure_profile_dir(profile_id) / "glyphs.json"


def load_glyphs(profile_id: str = "default") -> Dict[str, List[Dict[str, Any]]]:
    path = _glyphs_path(profile_id)
    if not path.exists():
        return {}
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (json.JSONDecodeError, OSError):
        return {}


def save_glyphs(profile_id: str, glyphs: Dict[str, List[Dict[str, Any]]]) -> None:
    path = _glyphs_path(profile_id)
    path.write_text(json.dumps(glyphs, ensure_ascii=False), encoding="utf-8")


def add_glyph_sample(
    profile_id: str,
    char: str,
    strokes: List[List[List[float]]],
) -> Dict[str, Any]:
    """Save a normalized stroke sample for a character."""
    if not char or len(char) != 1:
        raise ValueError("char must be a single character")
    cleaned_strokes: List[List[List[float]]] = []
    for stroke in strokes:
        if len(stroke) < 2:
            continue
        pts = []
        for pt in stroke:
            x = max(0.0, min(1.0, float(pt[0])))
            y = max(0.0, min(1.0, float(pt[1])))
            p = max(0.1, min(1.5, float(pt[2]) if len(pt) > 2 else 0.7))
            pts.append([round(x, 4), round(y, 4), round(p, 3)])
        if len(pts) >= 2:
            cleaned_strokes.append(pts)

    if not cleaned_strokes:
        raise ValueError("At least one valid stroke with 2+ points is required")

    glyphs = load_glyphs(profile_id)
    sample = {
        "id": uuid.uuid4().hex[:10],
        "strokes": cleaned_strokes,
        "created_at": datetime.now(timezone.utc).isoformat(),
    }
    glyphs.setdefault(char, []).append(sample)
    save_glyphs(profile_id, glyphs)
    return sample


def delete_char_samples(profile_id: str, char: str) -> int:
    glyphs = load_glyphs(profile_id)
    removed = len(glyphs.pop(char, []))
    save_glyphs(profile_id, glyphs)
    return removed


def get_sample_counts(profile_id: str = "default") -> Dict[str, int]:
    glyphs = load_glyphs(profile_id)
    return {ch: len(samples) for ch, samples in glyphs.items() if samples}


def get_profile_status(profile_id: str = "default") -> Dict[str, Any]:
    counts = get_sample_counts(profile_id)
    sufficiency = evaluate_profile_sufficiency(counts)
    sufficiency["profile_id"] = profile_id
    sufficiency["sample_counts"] = counts
    return sufficiency


def _normalize_strokes_bbox(strokes: List[List[List[float]]]) -> List[List[List[float]]]:
    """Normalize strokes tightly into [0, 1] x [0, 1] preserving aspect ratio."""
    xs = [pt[0] for s in strokes for pt in s]
    ys = [pt[1] for s in strokes for pt in s]
    if not xs or not ys:
        return strokes
    min_x, max_x = min(xs), max(xs)
    min_y, max_y = min(ys), max(ys)
    span_x = max(max_x - min_x, 0.08)
    span_y = max(max_y - min_y, 0.08)
    scale = max(span_x, span_y)
    pad_x = (scale - span_x) / 2.0
    pad_y = (scale - span_y) / 2.0

    out = []
    for s in strokes:
        out.append([
            [(pt[0] - min_x + pad_x) / scale, (pt[1] - min_y + pad_y) / scale, pt[2] if len(pt) > 2 else 0.7]
            for pt in s
        ])
    return out


def _place_strokes(
    strokes: List[List[List[float]]],
    box: Tuple[float, float, float, float],
) -> List[List[List[float]]]:
    """Map normalized [0,1] strokes into target box (x0, y0, x1, y1)."""
    x0, y0, x1, y1 = box
    w = x1 - x0
    h = y1 - y0
    placed = []
    for s in strokes:
        placed.append([
            [x0 + pt[0] * w, y0 + pt[1] * h, pt[2] if len(pt) > 2 else 0.7]
            for pt in s
        ])
    return placed


def _pick_strokes(
    glyphs: Dict[str, List[Dict[str, Any]]],
    ch: str,
    rng: random.Random,
) -> Optional[List[List[List[float]]]]:
    samples = glyphs.get(ch)
    if not samples:
        return None
    chosen = rng.choice(samples)
    return chosen["strokes"]


def _compose_hangul_syllable(
    ch: str,
    glyphs: Dict[str, List[Dict[str, Any]]],
    rng: random.Random,
) -> Optional[List[List[List[float]]]]:
    """Compose a Hangul syllable from user-drawn Jamo if the syllable itself wasn't drawn."""
    code = ord(ch)
    if not (0xAC00 <= code <= 0xD7A3):
        return None
    offset = code - 0xAC00
    cho = CHOSEONG_LIST[offset // 588]
    jung = JUNGSEONG_LIST[(offset % 588) // 28]
    jong = JONGSEONG_LIST[offset % 28]

    cho_s = _pick_strokes(glyphs, cho, rng)
    jung_s = _pick_strokes(glyphs, jung, rng)
    if not cho_s or not jung_s:
        return None

    cho_s = _normalize_strokes_bbox(cho_s)
    jung_s = _normalize_strokes_bbox(jung_s)

    has_jong = bool(jong)
    if not has_jong:
        if jung in RIGHT_VOWELS:
            cho_box = (0.06, 0.14, 0.48, 0.84)
            jung_box = (0.50, 0.08, 0.94, 0.90)
        elif jung in BOTTOM_VOWELS:
            cho_box = (0.16, 0.06, 0.84, 0.50)
            jung_box = (0.08, 0.50, 0.92, 0.92)
        else:
            cho_box = (0.10, 0.08, 0.56, 0.54)
            jung_box = (0.08, 0.08, 0.94, 0.92)
        return _place_strokes(cho_s, cho_box) + _place_strokes(jung_s, jung_box)

    # Has jongseong
    if jung in RIGHT_VOWELS:
        cho_box = (0.06, 0.06, 0.48, 0.54)
        jung_box = (0.50, 0.05, 0.94, 0.56)
        jong_box = (0.14, 0.58, 0.86, 0.95)
    elif jung in BOTTOM_VOWELS:
        cho_box = (0.18, 0.04, 0.82, 0.36)
        jung_box = (0.08, 0.36, 0.92, 0.60)
        jong_box = (0.16, 0.62, 0.84, 0.95)
    else:
        cho_box = (0.10, 0.05, 0.54, 0.42)
        jung_box = (0.08, 0.05, 0.92, 0.58)
        jong_box = (0.15, 0.60, 0.85, 0.95)

    combined = _place_strokes(cho_s, cho_box) + _place_strokes(jung_s, jung_box)

    if jong in COMPOUND_JONGSEONG and not glyphs.get(jong):
        c1, c2 = COMPOUND_JONGSEONG[jong]
        s1 = _pick_strokes(glyphs, c1, rng)
        s2 = _pick_strokes(glyphs, c2, rng)
        if s1 and s2:
            jx0, jy0, jx1, jy1 = jong_box
            mid_x = (jx0 + jx1) / 2.0
            combined += _place_strokes(_normalize_strokes_bbox(s1), (jx0, jy0, mid_x - 0.02, jy1))
            combined += _place_strokes(_normalize_strokes_bbox(s2), (mid_x + 0.02, jy0, jx1, jy1))
            return combined
        return None

    jong_s = _pick_strokes(glyphs, jong, rng)
    if not jong_s:
        return None
    combined += _place_strokes(_normalize_strokes_bbox(jong_s), jong_box)
    return combined


def get_char_strokes(
    ch: str,
    glyphs: Dict[str, List[Dict[str, Any]]],
    rng: random.Random,
) -> Optional[List[List[List[float]]]]:
    """Return normalized strokes for a character, composing Hangul if needed."""
    direct = _pick_strokes(glyphs, ch, rng)
    if direct:
        return direct
    if 0xAC00 <= ord(ch) <= 0xD7A3:
        return _compose_hangul_syllable(ch, glyphs, rng)
    return None


def _load_fallback_font(size_px: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        "C:/Windows/Fonts/malgun.ttf",
        "C:/Windows/Fonts/gulim.ttc",
        "C:/Windows/Fonts/arial.ttf",
    ]
    for path in candidates:
        if Path(path).exists():
            try:
                return ImageFont.truetype(path, size_px)
            except OSError:
                continue
    return ImageFont.load_default()


def _is_wide_char(ch: str) -> bool:
    code = ord(ch)
    return (0xAC00 <= code <= 0xD7A3) or (0x3131 <= code <= 0x318E) or (0x4E00 <= code <= 0x9FFF)


def _char_advance_factor(ch: str) -> float:
    if ch == " ":
        return 0.42
    if _is_wide_char(ch):
        return 0.92
    if ch in "ilI1.,!':;|":
        return 0.42
    if ch in "mwMW":
        return 0.78
    return 0.58


def render_text_block_image(
    text: str,
    width_px: int,
    height_px: int,
    font_size_px: int = 28,
    profile_id: str = "default",
    ink_color: str = "black",
    jitter: float = 0.35,
    line_height_mult: float = 1.45,
    seed: Optional[int] = None,
) -> Tuple[Image.Image, List[str]]:
    """Render text into a transparent RGBA image using the user's handwriting strokes.

    Returns (image, missing_chars).
    """
    ss = 2  # 2x supersampling for smooth pen strokes
    w = max(10, int(width_px))
    h = max(10, int(height_px))
    img = Image.new("RGBA", (w * ss, h * ss), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    glyphs = load_glyphs(profile_id)
    rng = random.Random(seed if seed is not None else 42)
    rgba = INK_COLORS.get(ink_color, INK_COLORS["black"])
    fallback_font = _load_fallback_font(int(font_size_px * ss * 0.82))

    fs = float(font_size_px * ss)
    line_h = fs * line_height_mult
    pad_x = fs * 0.25
    pad_y = fs * 0.20
    max_x = (w * ss) - pad_x

    missing_chars: List[str] = []
    missing_seen = set()

    # Wrap text into lines
    lines: List[str] = []
    for raw_line in text.splitlines() or [""]:
        if not raw_line:
            lines.append("")
            continue
        cur = ""
        cur_w = 0.0
        for ch in raw_line:
            adv = fs * _char_advance_factor(ch)
            if cur and (cur_w + adv > max_x - pad_x):
                # Break at last space if possible for Latin/Cyrillic
                if " " in cur and not _is_wide_char(ch):
                    split_idx = cur.rfind(" ")
                    if split_idx > 0:
                        lines.append(cur[:split_idx])
                        rem = cur[split_idx + 1 :] + ch
                        cur = rem
                        cur_w = sum(fs * _char_advance_factor(c) for c in cur)
                        continue
                lines.append(cur)
                cur = ch
                cur_w = adv
            else:
                cur += ch
                cur_w += adv
        if cur:
            lines.append(cur)

    y = pad_y
    for line in lines:
        if y + fs * 0.9 > h * ss:
            break
        x = pad_x
        line_drift_y = rng.uniform(-0.04, 0.04) * fs * jitter
        for ch in line:
            adv = fs * _char_advance_factor(ch)
            if ch == " ":
                x += adv + rng.uniform(-0.04, 0.04) * fs * jitter
                continue

            strokes = get_char_strokes(ch, glyphs, rng)
            jx = rng.uniform(-0.04, 0.04) * fs * jitter
            jy = line_drift_y + rng.uniform(-0.05, 0.05) * fs * jitter
            scale_j = 1.0 + rng.uniform(-0.06, 0.06) * jitter
            angle = rng.uniform(-0.06, 0.06) * jitter  # radians
            cos_a, sin_a = math.cos(angle), math.sin(angle)

            if strokes:
                box_w = fs * (0.94 if _is_wide_char(ch) else 0.78) * scale_j
                box_h = fs * 0.94 * scale_j
                cx = x + box_w * 0.5 + jx
                cy = y + box_h * 0.5 + jy
                base_stroke_w = max(2.0, fs * 0.065)

                for stroke in strokes:
                    pts_px = []
                    for pt in stroke:
                        lx = (pt[0] - 0.5) * box_w
                        ly = (pt[1] - 0.5) * box_h
                        rx = cx + (lx * cos_a - ly * sin_a)
                        ry = cy + (lx * sin_a + ly * cos_a)
                        pts_px.append((rx, ry, pt[2] if len(pt) > 2 else 0.7))

                    for i in range(len(pts_px) - 1):
                        p1, p2 = pts_px[i], pts_px[i + 1]
                        w_seg = max(1, int(round(base_stroke_w * ((p1[2] + p2[2]) * 0.5))))
                        draw.line([(p1[0], p1[1]), (p2[0], p2[1])], fill=rgba, width=w_seg)
                        r = w_seg * 0.45
                        draw.ellipse([p1[0] - r, p1[1] - r, p1[0] + r, p1[1] + r], fill=rgba)
            else:
                if ch not in missing_seen:
                    missing_seen.add(ch)
                    missing_chars.append(ch)
                # Subtle fallback so layout remains legible
                fallback_rgba = (rgba[0], rgba[1], rgba[2], int(rgba[3] * 0.65))
                draw.text((x + jx, y + jy), ch, font=fallback_font, fill=fallback_rgba)

            x += adv + rng.uniform(-0.02, 0.03) * fs * jitter
        y += line_h

    final_img = img.resize((w, h), Image.Resampling.LANCZOS)
    return final_img, missing_chars
