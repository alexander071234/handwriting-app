const PROFILE_ID = "default";

const state = {
  catalog: null,
  status: null,
  activeLang: "ko",
  currentChar: "ㄱ",
  strokes: [],
  activeStroke: null,
  penOnly: false,
  penAutoNotified: false,
  lanUrl: "",
  // PDF state
  pdfDoc: null,
  currentPage: 0,
  regions: [],
  selectedRegionId: null,
  addingBoxMode: false,
  dragBoxStart: null,
  compositePreviewMode: false,
  deferredInstallPrompt: null,
};

const $ = (sel) => document.querySelector(sel);
const $$ = (sel) => Array.from(document.querySelectorAll(sel));

function showToast(msg) {
  const el = $("#toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(el._timer);
  el._timer = setTimeout(() => el.classList.add("hidden"), 2800);
}

// --- Tabs ---
$$(".tab-btn").forEach((btn) => {
  btn.addEventListener("click", () => {
    $$(".tab-btn").forEach((b) => b.classList.remove("active"));
    $$(".tab-panel").forEach((p) => p.classList.remove("active"));
    btn.classList.add("active");
    $(`#tab-${btn.dataset.tab}`).classList.add("active");
  });
});

// --- API Helpers ---
async function fetchJSON(url, opts = {}) {
  const res = await fetch(url, opts);
  if (!res.ok) {
    let detail = `HTTP ${res.status}`;
    try {
      const data = await res.json();
      detail = data.detail || detail;
    } catch (_) {}
    throw new Error(detail);
  }
  return res.json();
}

// --- Sufficiency & Charset Rendering ---
function renderSufficiency() {
  const st = state.status;
  if (!st) return;

  $("#stat-total-samples").textContent = st.total_samples;
  $("#stat-unique-chars").textContent = st.unique_chars;

  const badge = $("#overall-badge");
  badge.textContent = st.overall_label;
  badge.className = `badge badge-${st.overall_status}`;
  $("#overall-guidance").textContent = st.overall_guidance;

  const grid = $("#lang-sufficiency-grid");
  grid.innerHTML = "";
  for (const code of ["ko", "en", "kk"]) {
    const lang = st.languages[code];
    const card = document.createElement("div");
    card.className = "lang-card";
    card.innerHTML = `
      <div class="lang-card-top">
        <strong>${lang.name}</strong>
        <span class="badge badge-${lang.status}">${lang.status_label}</span>
      </div>
      <div class="progress-bar">
        <div class="progress-fill ${lang.status}" style="width: ${lang.core_pct}%"></div>
      </div>
      <div class="muted" style="margin-bottom:4px;">
        필수: <b>${lang.core_collected}/${lang.core_total}</b> (${lang.core_pct}%) · 다중 샘플: ${lang.multi_sample_pct}%
      </div>
      <p class="muted">${lang.guidance}</p>
    `;
    grid.appendChild(card);
  }
}

function renderCharsetGroups() {
  if (!state.catalog || !state.status) return;
  const spec = state.catalog[state.activeLang];
  const counts = state.status.sample_counts || {};
  const container = $("#charset-groups");
  container.innerHTML = "";

  const allGroups = { ...spec.core_groups, ...spec.recommended_groups };
  for (const [groupName, chars] of Object.entries(allGroups)) {
    const title = document.createElement("div");
    title.className = "char-group-title";
    title.textContent = groupName;
    container.appendChild(title);

    const grid = document.createElement("div");
    grid.className = "char-grid";
    for (const ch of chars) {
      const cnt = counts[ch] || 0;
      const btn = document.createElement("button");
      btn.className = "char-btn";
      if (cnt > 0) btn.classList.add("collected");
      if (ch === state.currentChar) btn.classList.add("active");
      btn.textContent = ch;
      if (cnt > 0) {
        const dot = document.createElement("span");
        dot.className = "char-count-dot";
        dot.textContent = cnt;
        btn.appendChild(dot);
      }
      btn.addEventListener("click", () => selectChar(ch));
      grid.appendChild(btn);
    }
    container.appendChild(grid);
  }
  updateCurrentCharHeader();
}

function updateCurrentCharHeader() {
  const counts = state.status?.sample_counts || {};
  const cnt = counts[state.currentChar] || 0;
  $("#current-char-display").textContent = state.currentChar;
  $("#canvas-ghost").textContent = state.currentChar;
  $("#current-char-count").textContent = `${cnt}회 입력됨`;
}

function selectChar(ch) {
  state.currentChar = ch;
  clearCanvas();
  renderCharsetGroups();
}

function jumpToNextMissing() {
  if (!state.status || !state.catalog) return;
  const langStatus = state.status.languages[state.activeLang];
  const missing = langStatus.missing_core;
  if (missing && missing.length > 0) {
    const idx = missing.indexOf(state.currentChar);
    const nextChar = idx >= 0 && idx + 1 < missing.length ? missing[idx + 1] : missing[0];
    selectChar(nextChar);
    return;
  }
  // All core collected; advance sequentially through core_groups
  const groups = state.catalog[state.activeLang].core_groups;
  const flat = Object.values(groups).flat();
  const idx = flat.indexOf(state.currentChar);
  const nextChar = flat[(idx + 1) % flat.length];
  selectChar(nextChar);
}

$$(".lang-tab").forEach((tab) => {
  tab.addEventListener("click", () => {
    $$(".lang-tab").forEach((t) => t.classList.remove("active"));
    tab.classList.add("active");
    state.activeLang = tab.dataset.lang;
    const firstGroup = Object.values(state.catalog[state.activeLang].core_groups)[0];
    if (firstGroup && firstGroup.length) {
      state.currentChar = firstGroup[0];
    }
    clearCanvas();
    renderCharsetGroups();
  });
});

$("#btn-next-missing").addEventListener("click", jumpToNextMissing);

// --- Drawing Canvas ---
const canvas = $("#draw-canvas");
const ctx = canvas.getContext("2d");

function redrawCanvas() {
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  ctx.lineCap = "round";
  ctx.lineJoin = "round";
  ctx.strokeStyle = "#16181d";

  const allStrokes = state.activeStroke ? [...state.strokes, state.activeStroke] : state.strokes;
  for (const stroke of allStrokes) {
    if (stroke.length < 2) continue;
    for (let i = 0; i < stroke.length - 1; i++) {
      const p1 = stroke[i];
      const p2 = stroke[i + 1];
      const pressure = ((p1[2] || 0.7) + (p2[2] || 0.7)) * 0.5;
      ctx.lineWidth = Math.max(2.5, pressure * 9);
      ctx.beginPath();
      ctx.moveTo(p1[0] * canvas.width, p1[1] * canvas.height);
      ctx.lineTo(p2[0] * canvas.width, p2[1] * canvas.height);
      ctx.stroke();
    }
  }
}

function clearCanvas() {
  state.strokes = [];
  state.activeStroke = null;
  redrawCanvas();
}

function getCanvasPoint(e) {
  const rect = canvas.getBoundingClientRect();
  const x = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
  const y = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
  const p = e.pressure && e.pressure > 0 ? Math.max(0.3, Math.min(1.3, e.pressure * 1.2)) : 0.75;
  return [x, y, p];
}

$("#chk-pen-only").addEventListener("change", (e) => {
  state.penOnly = e.target.checked;
  showToast(state.penOnly ? "스타일러스 펜 전용 모드 켜짐 (손 터치 무시)" : "모든 입력 허용 (마우스/터치/펜)");
});

canvas.addEventListener("pointerdown", (e) => {
  if (e.pointerType === "pen" && !state.penOnly) {
    state.penOnly = true;
    $("#chk-pen-only").checked = true;
    if (!state.penAutoNotified) {
      state.penAutoNotified = true;
      showToast("스타일러스 펜 감지됨: 손바닥 터치 무시 모드가 켜졌습니다.");
    }
  }
  if (state.penOnly && e.pointerType === "touch") {
    return;
  }
  e.preventDefault();
  canvas.setPointerCapture(e.pointerId);
  state.activeStroke = [getCanvasPoint(e)];
  redrawCanvas();
});

canvas.addEventListener("pointermove", (e) => {
  if (!state.activeStroke) return;
  if (state.penOnly && e.pointerType === "touch") return;
  state.activeStroke.push(getCanvasPoint(e));
  redrawCanvas();
});

function finishStroke() {
  if (state.activeStroke && state.activeStroke.length >= 2) {
    state.strokes.push(state.activeStroke);
  }
  state.activeStroke = null;
  redrawCanvas();
}

canvas.addEventListener("pointerup", finishStroke);
canvas.addEventListener("pointercancel", finishStroke);

$("#btn-undo").addEventListener("click", () => {
  state.strokes.pop();
  redrawCanvas();
});
$("#btn-clear").addEventListener("click", clearCanvas);

async function saveCurrentGlyph(advance = false) {
  if (state.strokes.length === 0) {
    showToast("먼저 캔버스에 글자를 써 주세요.");
    return;
  }
  try {
    let res;
    if (window.LocalStudio) {
      res = JSON.parse(window.LocalStudio.addGlyph(state.currentChar, JSON.stringify(state.strokes)));
      if (res.error) throw new Error(res.error);
    } else {
      res = await fetchJSON(`/api/profile/${PROFILE_ID}/glyph`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ char: state.currentChar, strokes: state.strokes }),
      });
    }
    state.status = res.status;
    renderSufficiency();
    renderCharsetGroups();
    showToast(`'${state.currentChar}' 필기체 저장 완료!`);
    clearCanvas();
    if (advance) {
      jumpToNextMissing();
    }
  } catch (err) {
    showToast(`저장 실패: ${err.message}`);
  }
}

$("#btn-save-glyph").addEventListener("click", () => saveCurrentGlyph(false));
$("#btn-save-next").addEventListener("click", () => saveCurrentGlyph(true));

$("#btn-delete-char").addEventListener("click", async () => {
  try {
    const res = window.LocalStudio
      ? JSON.parse(window.LocalStudio.deleteGlyph(state.currentChar))
      : await fetchJSON(`/api/profile/${PROFILE_ID}/glyph/${encodeURIComponent(state.currentChar)}`, {
          method: "DELETE",
        });
    state.status = res.status;
    renderSufficiency();
    renderCharsetGroups();
    showToast(`'${state.currentChar}' 샘플 삭제됨`);
  } catch (err) {
    showToast(`삭제 실패: ${err.message}`);
  }
});

// --- Live Sentence Preview ---
$("#btn-render-preview").addEventListener("click", async () => {
  const text = $("#preview-text").value.trim();
  if (!text) return;
  try {
    let missing = [];
    if (window.LocalStudio) {
      const res = JSON.parse(
        window.LocalStudio.renderPreview(
          text,
          $("#pdf-ink-color").value,
          parseFloat($("#pdf-jitter").value),
          28,
          760,
          220
        )
      );
      $("#preview-img").src = res.image_data_url;
      missing = res.missing || [];
    } else {
      const res = await fetch(`/api/profile/${PROFILE_ID}/preview`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ text, ink_color: $("#pdf-ink-color").value, jitter: parseFloat($("#pdf-jitter").value) }),
      });
      if (!res.ok) throw new Error("미리보기 생성 실패");
      const missingHeader = res.headers.get("X-Missing-Chars");
      missing = missingHeader ? JSON.parse(missingHeader) : [];
      const blob = await res.blob();
      $("#preview-img").src = URL.createObjectURL(blob);
    }

    const warnEl = $("#preview-missing");
    if (missing.length > 0) {
      warnEl.textContent = `미수집 글자(${missing.join(", ")})는 기본 글꼴로 대체 표시되었습니다.`;
      warnEl.classList.remove("hidden");
    } else {
      warnEl.classList.add("hidden");
    }
  } catch (err) {
    showToast(err.message);
  }
});

// --- PDF Workspace ---
function _applyAnalyzedPdf(data) {
  state.pdfDoc = data;
  state.currentPage = 0;
  state.compositePreviewMode = false;
  state.regions = data.regions || [];
  state.selectedRegionId = state.regions[0]?.id || null;

  $("#pdf-filename").textContent = `${data.filename} (${data.page_count}페이지 · ${state.regions.length}개 영역 감지됨)`;
  $("#pdf-export-filename").value = data.filename || "output.pdf";
  $("#pdf-workspace").classList.remove("hidden");
  $("#btn-export-pdf").disabled = false;
  renderPdfPage();
  showToast(`PDF 분석 완료! 작성 가능 영역 ${state.regions.length}개를 찾았습니다.`);
}

window.__onLocalPdfAnalyzed = (jsonStr) => {
  try {
    _applyAnalyzedPdf(JSON.parse(jsonStr));
  } catch (err) {
    $("#pdf-filename").textContent = "분석 실패";
    showToast(`PDF 오류: ${err.message}`);
  }
};

window.__onLocalPdfError = (msg) => {
  $("#pdf-filename").textContent = "분석 실패";
  showToast(`PDF 오류: ${msg}`);
};

$('label[for="pdf-file-input"]').addEventListener("click", (e) => {
  if (window.LocalStudio?.pickAndAnalyzePdf) {
    e.preventDefault();
    $("#pdf-filename").textContent = "PDF 분석 중...";
    window.LocalStudio.pickAndAnalyzePdf();
  }
});

$("#pdf-file-input").addEventListener("change", async (e) => {
  const file = e.target.files?.[0];
  if (!file) return;
  $("#pdf-filename").textContent = `분석 중: ${file.name}...`;
  const fd = new FormData();
  fd.append("file", file);

  try {
    const data = await fetchJSON("/api/pdf/analyze", { method: "POST", body: fd });
    _applyAnalyzedPdf(data);
  } catch (err) {
    $("#pdf-filename").textContent = "분석 실패";
    showToast(`PDF 오류: ${err.message}`);
  }
});

async function renderPdfPage() {
  if (!state.pdfDoc) return;
  const pageInfo = state.pdfDoc.pages[state.currentPage];
  $("#page-indicator").textContent = `${state.currentPage + 1} / ${state.pdfDoc.page_count}`;
  if (state.compositePreviewMode) {
    $("#pdf-overlay").classList.add("hidden");
    $("#btn-composite-preview").textContent = "✏️ 영역 편집으로 돌아가기";
    try {
      if (window.LocalStudio) {
        const res = JSON.parse(
          window.LocalStudio.previewComposite(
            state.pdfDoc.doc_id,
            state.currentPage,
            JSON.stringify(state.regions),
            $("#pdf-ink-color").value,
            parseFloat($("#pdf-jitter").value)
          )
        );
        $("#pdf-page-img").src = res.image_data_url;
      } else {
        const res = await fetch(`/api/pdf/${state.pdfDoc.doc_id}/preview-composite/${state.currentPage}`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            regions: state.regions,
            profile_id: PROFILE_ID,
            ink_color: $("#pdf-ink-color").value,
            jitter: parseFloat($("#pdf-jitter").value),
          }),
        });
        if (!res.ok) throw new Error("미리보기 생성 실패");
        const blob = await res.blob();
        $("#pdf-page-img").src = URL.createObjectURL(blob);
      }
    } catch (err) {
      showToast(err.message);
      state.compositePreviewMode = false;
      $("#pdf-overlay").classList.remove("hidden");
      $("#pdf-page-img").src = pageInfo.preview_url;
    }
  } else {
    $("#pdf-overlay").classList.remove("hidden");
    $("#btn-composite-preview").textContent = "👁️ 필기체 미리보기";
    $("#pdf-page-img").src = pageInfo.preview_url;
  }
  renderRegionsOverlay();
  renderRegionsList();
}

$("#btn-composite-preview").addEventListener("click", () => {
  if (!state.pdfDoc) return;
  state.compositePreviewMode = !state.compositePreviewMode;
  renderPdfPage();
});

function renderRegionsOverlay() {
  const overlay = $("#pdf-overlay");
  overlay.innerHTML = "";
  const pageRegions = state.regions.filter((r) => r.page === state.currentPage);

  for (const reg of pageRegions) {
    const box = document.createElement("div");
    box.className = "region-box";
    if (reg.text && reg.text.trim()) box.classList.add("has-text");
    if (reg.id === state.selectedRegionId) box.classList.add("selected");

    box.style.left = `${reg.x * 100}%`;
    box.style.top = `${reg.y * 100}%`;
    box.style.width = `${reg.w * 100}%`;
    box.style.height = `${reg.h * 100}%`;

    const tag = document.createElement("span");
    tag.className = "region-box-tag";
    tag.textContent = reg.label;
    box.appendChild(tag);

    const handle = document.createElement("div");
    handle.className = "region-resize-handle";
    box.appendChild(handle);

    // Drag to move box
    box.addEventListener("pointerdown", (e) => {
      if (state.addingBoxMode || e.target === handle) return;
      e.stopPropagation();
      selectRegion(reg.id);
      const ovRect = overlay.getBoundingClientRect();
      const startX = e.clientX;
      const startY = e.clientY;
      const origX = reg.x;
      const origY = reg.y;
      box.setPointerCapture(e.pointerId);

      const onMove = (ev) => {
        const dx = (ev.clientX - startX) / ovRect.width;
        const dy = (ev.clientY - startY) / ovRect.height;
        reg.x = Number(Math.max(0, Math.min(1 - reg.w, origX + dx)).toFixed(4));
        reg.y = Number(Math.max(0, Math.min(1 - reg.h, origY + dy)).toFixed(4));
        box.style.left = `${reg.x * 100}%`;
        box.style.top = `${reg.y * 100}%`;
      };
      const onUp = () => {
        box.removeEventListener("pointermove", onMove);
        box.removeEventListener("pointerup", onUp);
      };
      box.addEventListener("pointermove", onMove);
      box.addEventListener("pointerup", onUp);
    });

    // Drag corner handle to resize box
    handle.addEventListener("pointerdown", (e) => {
      e.stopPropagation();
      selectRegion(reg.id);
      const ovRect = overlay.getBoundingClientRect();
      const startX = e.clientX;
      const startY = e.clientY;
      const origW = reg.w;
      const origH = reg.h;
      handle.setPointerCapture(e.pointerId);

      const onMove = (ev) => {
        const dx = (ev.clientX - startX) / ovRect.width;
        const dy = (ev.clientY - startY) / ovRect.height;
        reg.w = Number(Math.max(0.04, Math.min(1 - reg.x, origW + dx)).toFixed(4));
        reg.h = Number(Math.max(0.02, Math.min(1 - reg.y, origH + dy)).toFixed(4));
        box.style.width = `${reg.w * 100}%`;
        box.style.height = `${reg.h * 100}%`;
      };
      const onUp = () => {
        handle.removeEventListener("pointermove", onMove);
        handle.removeEventListener("pointerup", onUp);
      };
      handle.addEventListener("pointermove", onMove);
      handle.addEventListener("pointerup", onUp);
    });

    overlay.appendChild(box);
  }
}

function renderRegionsList() {
  const pageRegions = state.regions.filter((r) => r.page === state.currentPage);
  $("#region-count").textContent = pageRegions.length;
  const list = $("#regions-list");
  list.innerHTML = "";

  for (const reg of pageRegions) {
    const item = document.createElement("div");
    item.className = "region-item";
    if (reg.id === state.selectedRegionId) item.classList.add("selected");
    const filled = reg.text && reg.text.trim() ? "✅ 입력됨" : "빈칸";
    item.innerHTML = `<span>${reg.label}</span><span class="muted">${filled}</span>`;
    item.addEventListener("click", () => selectRegion(reg.id));
    list.appendChild(item);
  }
  renderRegionEditor();
}

function selectRegion(id) {
  state.selectedRegionId = id;
  renderRegionsOverlay();
  renderRegionsList();
}

function renderRegionEditor() {
  const editor = $("#region-editor");
  const reg = state.regions.find((r) => r.id === state.selectedRegionId);
  if (!reg) {
    editor.classList.add("hidden");
    return;
  }
  editor.classList.remove("hidden");
  $("#editor-label").textContent = reg.label;
  $("#editor-context").textContent = reg.context_text ? `주변 문맥: "${reg.context_text}"` : "";
  $("#editor-text").value = reg.text || "";
  $("#editor-font-size").value = reg.font_size || 15;
}

$("#editor-text").addEventListener("input", (e) => {
  const reg = state.regions.find((r) => r.id === state.selectedRegionId);
  if (!reg) return;
  reg.text = e.target.value;
  renderRegionsOverlay();
  renderRegionsList();
});

$("#editor-font-size").addEventListener("change", (e) => {
  const reg = state.regions.find((r) => r.id === state.selectedRegionId);
  if (!reg) return;
  reg.font_size = Math.max(8, Math.min(48, parseInt(e.target.value, 10) || 15));
});

$("#btn-delete-region").addEventListener("click", () => {
  state.regions = state.regions.filter((r) => r.id !== state.selectedRegionId);
  state.selectedRegionId = null;
  renderRegionsOverlay();
  renderRegionsList();
});

$("#btn-prev-page").addEventListener("click", () => {
  if (state.currentPage > 0) {
    state.currentPage -= 1;
    state.selectedRegionId = null;
    renderPdfPage();
  }
});

$("#btn-next-page").addEventListener("click", () => {
  if (state.pdfDoc && state.currentPage < state.pdfDoc.page_count - 1) {
    state.currentPage += 1;
    state.selectedRegionId = null;
    renderPdfPage();
  }
});

// Add custom region by dragging on PDF stage
$("#btn-toggle-add-box").addEventListener("click", () => {
  state.addingBoxMode = !state.addingBoxMode;
  $("#pdf-stage").classList.toggle("adding-box", state.addingBoxMode);
  $("#btn-toggle-add-box").textContent = state.addingBoxMode ? "영역 그리기 취소" : "+ 직접 영역 그리기";
});

const pdfOverlay = $("#pdf-overlay");
pdfOverlay.addEventListener("pointerdown", (e) => {
  if (!state.addingBoxMode) return;
  const rect = pdfOverlay.getBoundingClientRect();
  state.dragBoxStart = {
    x: (e.clientX - rect.left) / rect.width,
    y: (e.clientY - rect.top) / rect.height,
  };
});

pdfOverlay.addEventListener("pointerup", (e) => {
  if (!state.addingBoxMode || !state.dragBoxStart) return;
  const rect = pdfOverlay.getBoundingClientRect();
  const x2 = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
  const y2 = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
  const x = Math.min(state.dragBoxStart.x, x2);
  const y = Math.min(state.dragBoxStart.y, y2);
  const w = Math.abs(x2 - state.dragBoxStart.x);
  const h = Math.abs(y2 - state.dragBoxStart.y);
  state.dragBoxStart = null;

  if (w > 0.03 && h > 0.02) {
    const newReg = {
      id: `custom_${Date.now().toString(36)}`,
      page: state.currentPage,
      x: Number(x.toFixed(4)),
      y: Number(y.toFixed(4)),
      w: Number(w.toFixed(4)),
      h: Number(h.toFixed(4)),
      label: `#${state.regions.length + 1} 직접 지정 영역`,
      source_type: "manual",
      confidence: 1.0,
      font_size: 15,
      text: "",
    };
    state.regions.push(newReg);
    state.selectedRegionId = newReg.id;
    state.addingBoxMode = false;
    $("#pdf-stage").classList.remove("adding-box");
    $("#btn-toggle-add-box").textContent = "+ 직접 영역 그리기";
    renderRegionsOverlay();
    renderRegionsList();
  }
});

// Export handwritten PDF
$("#btn-export-pdf").addEventListener("click", async () => {
  if (!state.pdfDoc) return;
  const hasAnyText = state.regions.some((r) => r.text && r.text.trim());
  if (!hasAnyText) {
    showToast("최소 한 개 이상의 영역에 답안을 입력해 주세요.");
    return;
  }
  const rawName = ($("#pdf-export-filename").value || state.pdfDoc.filename || "output.pdf").trim();
  const cleanName = rawName.replace(/[\\/:*?"<>|]/g, "_") || "output.pdf";
  const outName = cleanName.toLowerCase().endsWith(".pdf") ? cleanName : `${cleanName}.pdf`;

  try {
    let missing = [];
    if (window.LocalStudio) {
      const res = JSON.parse(
        window.LocalStudio.exportPdf(
          state.pdfDoc.doc_id,
          outName,
          JSON.stringify(state.regions),
          $("#pdf-ink-color").value,
          parseFloat($("#pdf-jitter").value)
        )
      );
      if (res.error) throw new Error(res.error);
      missing = res.missing || [];
    } else {
      const res = await fetch(`/api/pdf/${state.pdfDoc.doc_id}/export`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          regions: state.regions,
          profile_id: PROFILE_ID,
          ink_color: $("#pdf-ink-color").value,
          jitter: parseFloat($("#pdf-jitter").value),
        }),
      });
      if (!res.ok) throw new Error("PDF 생성 실패");

      const missingHeader = res.headers.get("X-Missing-Chars");
      missing = missingHeader ? JSON.parse(missingHeader) : [];
      const blob = await res.blob();

      if (window.AndroidBridge?.saveBase64File) {
        const reader = new FileReader();
        reader.onloadend = () => {
          window.AndroidBridge.saveBase64File(reader.result, outName, "application/pdf");
        };
        reader.readAsDataURL(blob);
      } else {
        const a = document.createElement("a");
        a.href = URL.createObjectURL(blob);
        a.download = outName;
        a.click();
      }
    }

    if (missing.length > 0) {
      showToast(`PDF 내보내기 완료 (미수집 글자 ${missing.length}개는 기본 글꼴 대체)`);
    } else {
      showToast("내 필기체 PDF 내보내기 완료!");
    }
  } catch (err) {
    showToast(`내보내기 실패: ${err.message}`);
  }
});

// --- ChatGPT 2중 영역 감지 & Custom GPT Bridge ---
const CUSTOM_GPT_INSTRUCTIONS = `당신은 '필기체 과제 스튜디오' 앱 전용 과제 분석 및 답안 작성 어시스턴트입니다.
사용자가 과제 PDF(또는 페이지 이미지)와 1차 감지된 영역 목록을 주면 다음 규칙을 반드시 지키세요.

1. 역할:
- 1차 감지된 작성 영역이 올바르면 해당 id를 유지하고 알맞은 답안(text)을 작성합니다.
- 1차 감지가 놓친 빈칸, 밑줄, 문제 아래 여백, 표 셀이 있다면 새 영역으로 추가합니다.
- 한국어, 영어(English), 카자흐어(Қазақша 키릴 문자) 과제를 정확히 풀어줍니다.

2. 필기체 출력 규칙 (매우 중요):
- 손글씨로 PDF에 그려지므로 **굵게**, ## 제목, - 목록 기호 같은 마크다운 문법을 절대 쓰지 마세요.
- 박스 크기(w, h)에 맞는 적절한 길이로 작성하세요.

3. 출력 형식 (매우 중요):
- 수정 사항이나 추가 영역까지 모두 합쳐서 **반드시 단 1개의 JSON 배열 코드블록**만 출력하세요. (배열을 2개 이상으로 나누거나 앞뒤 설명문을 쓰지 마세요.)
\`\`\`json
[
  {
    "id": "기존영역id 또는 null(새 영역일 때)",
    "page": 1,
    "x": 0.12,
    "y": 0.35,
    "w": 0.78,
    "h": 0.10,
    "font_size": 15,
    "label": "문제 1번 답안",
    "text": "여기에 손글씨로 들어갈 순수 텍스트"
  }
]
\`\`\`
- page는 1부터 시작하는 페이지 번호입니다.
- x, y, w, h는 페이지 전체 너비/높이 대비 0.0 ~ 1.0 정규화 비율입니다 (x, y는 왼쪽 위 모서리).`;

$("#custom-gpt-instructions").value = CUSTOM_GPT_INSTRUCTIONS;

$("#btn-custom-gpt-modal").addEventListener("click", () => {
  $("#custom-gpt-modal").classList.remove("hidden");
});
$("#btn-close-modal").addEventListener("click", () => {
  $("#custom-gpt-modal").classList.add("hidden");
});
$("#btn-copy-custom-gpt").addEventListener("click", async () => {
  try {
    await navigator.clipboard.writeText(CUSTOM_GPT_INSTRUCTIONS);
    showToast("Custom GPT 전용 지침서가 복사되었습니다!");
  } catch (_) {
    $("#custom-gpt-instructions").select();
    showToast("Ctrl+C로 복사해 주세요.");
  }
});

function buildGptPrompt() {
  const langChoice = $("#gpt-lang").value;
  const langMap = {
    auto: "각 문제의 언어에 맞춰서",
    ko: "한국어로",
    en: "영어로 (in English)",
    kk: "카자흐어로 (Қазақша)",
  };
  const langInstr = langMap[langChoice] || langMap.auto;

  const detectedSummary = state.regions.map((r) => ({
    id: r.id,
    page: r.page + 1,
    x: r.x,
    y: r.y,
    w: r.w,
    h: r.h,
    label: r.label,
    context: r.context_text || "",
  }));

  const lines = [
    `첨부한 과제 PDF를 읽고 ${langInstr} 답안을 작성해 주세요.`,
    "1차로 앱이 감지한 영역 목록은 아래와 같습니다. 누락된 빈칸/서술 영역이 있다면 좌표(0~1 비율)를 추가해 2중으로 체크해 주세요.",
    "중요 규칙: (1) 손글씨 변환용이므로 마크다운 기호(**, ##) 금지, (2) 수정/추가분까지 모두 합쳐서 반드시 단 1개의 JSON 배열 코드블록만 출력하세요. (배열을 2개로 나누거나 설명문을 쓰지 마세요.)\n",
    "[1차 감지 영역]",
    JSON.stringify(detectedSummary, null, 2),
  ];

  const pageTexts = (state.pdfDoc?.pages || [])
    .map((p) => (p.page_text ? `--- ${p.index + 1}페이지 원문 ---\n${p.page_text}` : ""))
    .filter(Boolean)
    .join("\n\n");

  if (pageTexts) {
    lines.push("\n[참고용 PDF 추출 텍스트]");
    lines.push(pageTexts.slice(0, 3500));
  }

  lines.push(`\n[출력 JSON 형식]
\`\`\`json
[
  {
    "id": "기존id 또는 null",
    "page": 1,
    "x": 0.10, "y": 0.25, "w": 0.80, "h": 0.12,
    "font_size": 15,
    "label": "문제 번호/이름",
    "text": "답안 내용"
  }
]
\`\`\``);
  return lines.join("\n");
}

$("#btn-copy-gpt-prompt").addEventListener("click", async () => {
  if (!state.pdfDoc) {
    showToast("먼저 PDF를 업로드해 주세요.");
    return;
  }
  const prompt = buildGptPrompt();
  try {
    await navigator.clipboard.writeText(prompt);
    showToast("2중 체크용 GPT 프롬프트가 복사되었습니다!");
  } catch (_) {
    $("#gpt-response-input").value = prompt;
    $("#gpt-response-input").select();
    showToast("클립보드 권한이 없어 입력창에 프롬프트를 표시했습니다. 복사하세요.");
  }
});

$("#btn-open-chatgpt").addEventListener("click", async () => {
  if (!state.pdfDoc) {
    showToast("먼저 PDF를 업로드해 주세요.");
    return;
  }
  const prompt = buildGptPrompt();
  try {
    await navigator.clipboard.writeText(prompt);
    showToast("프롬프트 복사 완료! 새 창의 ChatGPT에 PDF와 함께 붙여넣으세요.");
  } catch (_) {
    $("#gpt-response-input").value = prompt;
  }
  window.open("https://chatgpt.com/", "_blank", "noopener");
});

function _cleanGptNoise(raw) {
  return raw
    .replace(/^\s*\d+\s*초\s*동안\s*생각함.*$/gim, "")
    .replace(/^\s*Thought\s+for\s+[\d.]+\s*(?:s|sec|seconds|m|min).*$/gim, "")
    .replace(/^\s*ChatGPT의\s*말\s*[:：]?\s*$/gim, "")
    .replace(/&#x20;/g, " ")
    .replace(/\\\[/g, "[")
    .replace(/\\\]/g, "]")
    .replace(/[“”]/g, '"')
    .trim();
}

function _tryParseGptJson(raw) {
  const cleaned = _cleanGptNoise(raw);
  const allItems = [];
  let i = 0;

  while (i < cleaned.length) {
    if (cleaned[i] !== "[") {
      i += 1;
      continue;
    }
    let depth = 0;
    let inStr = false;
    let escaped = false;
    let endIdx = -1;

    for (let j = i; j < cleaned.length; j++) {
      const ch = cleaned[j];
      if (escaped) {
        escaped = false;
        continue;
      }
      if (ch === "\\" && inStr) {
        escaped = true;
        continue;
      }
      if (ch === '"') {
        inStr = !inStr;
        continue;
      }
      if (inStr) continue;
      if (ch === "[") depth += 1;
      else if (ch === "]") {
        depth -= 1;
        if (depth === 0) {
          endIdx = j;
          break;
        }
      }
    }

    if (endIdx > i) {
      const slice = cleaned.slice(i, endIdx + 1).replace(/,\s*([\]}])/g, "$1");
      try {
        const parsed = JSON.parse(slice);
        if (Array.isArray(parsed)) {
          for (const item of parsed) {
            if (item && typeof item === "object") allItems.push(item);
          }
          i = endIdx + 1;
          continue;
        }
      } catch (_) {}
    }
    i += 1;
  }

  if (allItems.length === 0) return null;

  // Deduplicate if GPT output a second corrected array for same id or label
  const merged = [];
  for (const item of allItems) {
    const matchIdx = merged.findIndex(
      (m) =>
        (item.id && m.id && item.id === m.id) ||
        (item.label && m.label && item.label === m.label && item.page === m.page)
    );
    if (matchIdx >= 0) {
      merged[matchIdx] = { ...merged[matchIdx], ...item };
    } else {
      merged.push(item);
    }
  }
  return merged;
}

function applyGptResponse(rawInput) {
  const raw = _cleanGptNoise(rawInput || "");
  if (!raw) {
    showToast("GPT의 답변을 먼저 복사하거나 붙여넣어 주세요.");
    return;
  }

  const mode = $("#gpt-apply-mode").value;
  const jsonItems = _tryParseGptJson(raw);

  if (jsonItems) {
    const pageCount = state.pdfDoc?.page_count || 1;
    const normalizeItem = (item, idx) => {
      let pageIdx = typeof item.page === "number" ? Math.round(item.page) - 1 : 0;
      if (pageIdx < 0 || pageIdx >= pageCount) pageIdx = 0;
      return {
        id: item.id || `gpt_${Date.now().toString(36)}_${idx}`,
        page: pageIdx,
        x: Math.max(0.01, Math.min(0.95, Number(item.x ?? 0.1))),
        y: Math.max(0.01, Math.min(0.95, Number(item.y ?? 0.1))),
        w: Math.max(0.04, Math.min(0.98, Number(item.w ?? 0.7))),
        h: Math.max(0.02, Math.min(0.9, Number(item.h ?? 0.08))),
        font_size: Math.max(8, Math.min(48, Number(item.font_size ?? 15))),
        label: item.label ? `#${idx + 1} ${item.label}` : `#${idx + 1} GPT 영역`,
        source_type: "gpt",
        confidence: 0.95,
        text: String(item.text || "").trim(),
      };
    };

    if (mode === "replace") {
      state.regions = jsonItems.map(normalizeItem);
      showToast(`GPT 결과 ${state.regions.length}개 영역으로 교체되었습니다!`);
    } else {
      let updated = 0;
      let added = 0;
      jsonItems.forEach((item, idx) => {
        const existing = item.id ? state.regions.find((r) => r.id === item.id) : null;
        if (existing) {
          if (item.text) existing.text = String(item.text).trim();
          if (typeof item.x === "number") existing.x = Number(item.x);
          if (typeof item.y === "number") existing.y = Number(item.y);
          if (typeof item.w === "number") existing.w = Number(item.w);
          if (typeof item.h === "number") existing.h = Number(item.h);
          updated += 1;
        } else {
          state.regions.push(normalizeItem(item, state.regions.length + idx));
          added += 1;
        }
      });
      showToast(`병합 완료: ${updated}개 채움, ${added}개 누락 영역 추가됨!`);
    }
    renderRegionsOverlay();
    renderRegionsList();
    return;
  }

  // Fallback: [#1], [#2] tag format
  const pattern = /(?:^|\n)\s*(?:\*{0,2}\s*)?\[?#(\d+)\]?(?:\s*\*{0,2})?[:：]?\s*/g;
  const matches = [...raw.matchAll(pattern)];
  if (!matches.length) {
    showToast("JSON 배열 또는 [#1], [#2] 형식을 찾지 못했습니다.");
    return;
  }

  let applied = 0;
  for (let i = 0; i < matches.length; i++) {
    const num = parseInt(matches[i][1], 10);
    const start = matches[i].index + matches[i][0].length;
    const end = i + 1 < matches.length ? matches[i + 1].index : raw.length;
    const answer = raw.slice(start, end).trim();
    const target = state.regions[num - 1];
    if (target && answer) {
      target.text = answer;
      applied += 1;
    }
  }

  renderRegionsOverlay();
  renderRegionsList();
  showToast(`${applied}개 영역에 GPT 답안이 자동 입력되었습니다!`);
}

$("#btn-apply-gpt").addEventListener("click", () => {
  applyGptResponse($("#gpt-response-input").value);
});

$("#btn-paste-apply-gpt").addEventListener("click", async () => {
  try {
    const clip = await navigator.clipboard.readText();
    if (!clip || !clip.trim()) {
      showToast("클립보드가 비어 있습니다. ChatGPT에서 답변을 먼저 복사해 주세요.");
      return;
    }
    $("#gpt-response-input").value = clip;
    applyGptResponse(clip);
  } catch (_) {
    $("#gpt-response-input").focus();
    showToast("자동 읽기 권한이 제한되어 입력창을 선택했습니다. 붙여넣기 후 '적용'을 눌러주세요.");
  }
});

// --- Handwriting Backup & Restore ---
$("#btn-backup-glyphs").addEventListener("click", () => {
  if (window.LocalStudio?.exportGlyphsBackup) {
    const res = JSON.parse(window.LocalStudio.exportGlyphsBackup());
    if (res.error) showToast(`백업 실패: ${res.error}`);
    else showToast(`필기체 백업 완료: ${res.filename}`);
  } else {
    showToast("패드 APK 앱에서 백업을 지원합니다.");
  }
});

$("#btn-restore-glyphs").addEventListener("click", () => {
  $("#glyph-restore-input").click();
});

$("#glyph-restore-input").addEventListener("change", async (e) => {
  const file = e.target.files?.[0];
  if (!file) return;
  try {
    const text = await file.text();
    if (window.LocalStudio?.importGlyphsBackup) {
      const res = JSON.parse(window.LocalStudio.importGlyphsBackup(text));
      if (res.error) throw new Error(res.error);
      state.status = res.status;
      renderSufficiency();
      renderCharsetGroups();
      showToast(`필기체 ${res.added}개 샘플이 복원되었습니다!`);
    } else {
      showToast("패드 APK 앱에서 복원을 지원합니다.");
    }
  } catch (err) {
    showToast(`복원 실패: ${err.message}`);
  }
  e.target.value = "";
});

$("#btn-lan-url").addEventListener("click", async () => {
  if (!state.lanUrl) return;
  try {
    await navigator.clipboard.writeText(state.lanUrl);
    showToast(`패드 접속 주소(${state.lanUrl})가 복사되었습니다!`);
  } catch (_) {
    showToast(`패드 브라우저에서 ${state.lanUrl} 로 접속하세요.`);
  }
});

// --- PWA Service Worker & Install ---
if ("serviceWorker" in navigator) {
  navigator.serviceWorker.register("/sw.js").catch(() => {});
}

window.addEventListener("beforeinstallprompt", (e) => {
  e.preventDefault();
  state.deferredInstallPrompt = e;
  $("#btn-install-app").classList.remove("hidden");
});

$("#btn-install-app").addEventListener("click", async () => {
  if (!state.deferredInstallPrompt) return;
  state.deferredInstallPrompt.prompt();
  await state.deferredInstallPrompt.userChoice;
  state.deferredInstallPrompt = null;
  $("#btn-install-app").classList.add("hidden");
});

$("#btn-check-update").addEventListener("click", () => {
  if (window.LocalStudio?.checkUpdateManual) {
    showToast("최신 버전을 확인하고 있습니다...");
    window.LocalStudio.checkUpdateManual();
  } else {
    window.open("https://github.com/alexander071234/handwriting-app/releases/latest", "_blank", "noopener");
  }
});

// --- Init ---
async function init() {
  try {
    if (window.LocalStudio) {
      state.catalog = JSON.parse(window.LocalStudio.getCharsets());
      state.status = JSON.parse(window.LocalStudio.getProfileStatus());
      $("#btn-lan-url").textContent = "📱 패드 단독 로컬 모드";
      if (window.LocalStudio.getAppVersion) {
        const ver = window.LocalStudio.getAppVersion();
        $("#btn-check-update").textContent = `🔄 v${ver} 업데이트 확인`;
      }
    } else {
      const [catalog, status, net] = await Promise.all([
        fetchJSON("/api/charsets"),
        fetchJSON(`/api/profile/${PROFILE_ID}/status`),
        fetchJSON("/api/network-info").catch(() => null),
      ]);
      state.catalog = catalog;
      state.status = status;
      if (net?.url) {
        state.lanUrl = net.url;
        $("#btn-lan-url").textContent = `📱 패드 접속: ${net.url}`;
      } else {
        $("#btn-lan-url").textContent = "📱 패드 접속 (같은 Wi-Fi)";
      }
    }
    renderSufficiency();
    renderCharsetGroups();
  } catch (err) {
    showToast(`초기화 오류: ${err.message}`);
  }
}

init();
