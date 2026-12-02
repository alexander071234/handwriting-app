"""Tests for handwriting sufficiency, Hangul composition, and PDF analysis/export."""

from __future__ import annotations

import shutil
from pathlib import Path

import fitz
import pytest
from fastapi.testclient import TestClient

from backend.charsets import LANGUAGE_SPECS, evaluate_language_sufficiency
from backend.handwriting import DATA_DIR, add_glyph_sample, render_text_block_image
from backend.main import app

client = TestClient(app)
TEST_PROFILE = "pytest_profile"


@pytest.fixture(autouse=True)
def clean_test_data():
    yield
    pdir = DATA_DIR / "profiles" / TEST_PROFILE
    if pdir.exists():
        shutil.rmtree(pdir, ignore_errors=True)


def test_network_info_and_pwa_endpoints():
    res = client.get("/api/network-info")
    assert res.status_code == 200
    data = res.json()
    assert data["port"] == 8000
    assert data["url"].startswith("http://")

    ver = client.get("/api/version")
    assert ver.status_code == 200
    assert "version" in ver.json()

    assert client.get("/manifest.json").status_code == 200
    assert client.get("/sw.js").status_code == 200


def test_sufficiency_thresholds():
    en_chars = LANGUAGE_SPECS["en"].core_chars
    empty = evaluate_language_sufficiency("en", {})
    assert empty["status"] == "empty"
    assert empty["can_generate"] is False

    partial_counts = {ch: 1 for ch in en_chars[:30]}
    insuff = evaluate_language_sufficiency("en", partial_counts)
    assert insuff["status"] == "insufficient"
    assert insuff["can_generate"] is False

    min_counts = {ch: 1 for ch in en_chars[:45]}
    minimal = evaluate_language_sufficiency("en", min_counts)
    assert minimal["status"] == "minimal"
    assert minimal["can_generate"] is True

    full_counts = {ch: 1 for ch in en_chars}
    suff = evaluate_language_sufficiency("en", full_counts)
    assert suff["status"] == "sufficient"
    assert suff["can_generate"] is True

    opt_counts = {ch: 2 for ch in en_chars}
    opt = evaluate_language_sufficiency("en", opt_counts)
    assert opt["status"] == "optimal"


def test_hangul_jamo_composition():
    stroke = [[[0.2, 0.2, 0.7], [0.8, 0.8, 0.7]]]
    for ch in ("ㅎ", "ㅏ", "ㄴ"):
        add_glyph_sample(TEST_PROFILE, ch, stroke)

    img, missing = render_text_block_image("한", 120, 120, profile_id=TEST_PROFILE)
    assert img.size == (120, 120)
    assert "한" not in missing


def test_api_glyph_validation_and_status():
    res = client.post(f"/api/profile/{TEST_PROFILE}/glyph", json={"char": "A", "strokes": []})
    assert res.status_code == 400

    res = client.post(
        f"/api/profile/{TEST_PROFILE}/glyph",
        json={"char": "Ә", "strokes": [[[0.2, 0.2, 0.8], [0.8, 0.8, 0.8]]]},
    )
    assert res.status_code == 200
    data = res.json()
    assert data["status"]["sample_counts"]["Ә"] == 1
    assert data["status"]["languages"]["kk"]["core_collected"] == 1


def test_pdf_analyze_and_export_roundtrip():
    # Create a synthetic assignment PDF with blank line, question gap, and empty box
    doc = fitz.open()
    page = doc.new_page(width=595, height=842)
    page.insert_text((50, 70), "Name: _______________", fontsize=14)
    page.insert_text((50, 140), "1. Describe your answer below?", fontsize=14)
    page.draw_rect(fitz.Rect(50, 320, 500, 440), color=(0, 0, 0), width=1)
    pdf_bytes = doc.tobytes()
    doc.close()

    # Invalid file check
    bad = client.post("/api/pdf/analyze", files={"file": ("bad.txt", b"not a pdf", "text/plain")})
    assert bad.status_code == 400

    # Valid PDF analyze
    res = client.post("/api/pdf/analyze", files={"file": ("homework.pdf", pdf_bytes, "application/pdf")})
    assert res.status_code == 200
    meta = res.json()
    assert meta["page_count"] == 1
    assert len(meta["regions"]) >= 2
    assert any(r.get("context_text") for r in meta["regions"])
    assert "Describe your answer" in meta["pages"][0]["page_text"]

    doc_id = meta["doc_id"]
    preview = client.get(f"/api/pdf/{doc_id}/preview/0")
    assert preview.status_code == 200
    assert preview.content.startswith(b"\x89PNG")

    # Fill regions with Korean, English, and Kazakh text and export
    regions = meta["regions"]
    regions[0]["text"] = "홍길동 / Сәлем"
    if len(regions) > 1:
        regions[1]["text"] = "This is a handwritten answer."

    comp = client.post(
        f"/api/pdf/{doc_id}/preview-composite/0",
        json={"regions": regions, "profile_id": TEST_PROFILE, "ink_color": "blue", "jitter": 0.3},
    )
    assert comp.status_code == 200
    assert comp.content.startswith(b"\x89PNG")

    exp = client.post(
        f"/api/pdf/{doc_id}/export",
        json={"regions": regions, "profile_id": TEST_PROFILE, "ink_color": "blue", "jitter": 0.3},
    )
    assert exp.status_code == 200
    assert exp.headers["content-type"] == "application/pdf"
    assert exp.content.lstrip().startswith(b"%PDF")

    # Cleanup generated pdf folder
    pdf_dir = DATA_DIR / "pdfs" / doc_id
    if pdf_dir.exists():
        shutil.rmtree(pdf_dir, ignore_errors=True)
