package com.handwriting.studio

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class PdfLocalEngine(
    private val context: Context,
    private val handwriting: HandwritingEngine
) {
    init {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    private val labelRegex = Regex(
        "(답\\s*[:：]|답변\\s*[:：]|이름\\s*[:：]?|학번\\s*[:：]?|제출일\\s*[:：]?|날짜\\s*[:：]?|" +
            "answer\\s*[:：]|name\\s*[:：]|date\\s*[:：]|" +
            "жауабы\\s*[:：]|аты-жөні\\s*[:：]|күні\\s*[:：])",
        RegexOption.IGNORE_CASE
    )
    private val underscoreRegex = Regex("_{3,}|[（(]\\s{3,}[)）]|\\[\\s{3,}\\]")
    private val questionRegex = Regex(
        "(^\\s*(\\d+[.)]|Q\\d+[.):]?|문제\\s*\\d*|Тапсырма\\s*\\d*)|[?？]$|서술하시오|설명하시오|작성하시오)",
        RegexOption.IGNORE_CASE
    )

    private fun docDir(docId: String): File {
        val safe = docId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "doc" }
        return File(context.filesDir, "pdfs/$safe").apply { mkdirs() }
    }

    private data class LineBox(
        val text: String,
        val rawText: String,
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
        val positions: List<TextPosition>
    )

    private data class Candidate(
        val id: String,
        val page: Int,
        val x: Double,
        val y: Double,
        val w: Double,
        val h: Double,
        var label: String,
        val sourceType: String,
        val confidence: Double,
        val fontSize: Int,
        var contextText: String = ""
    )

    fun analyzePdfUri(uri: Uri, filename: String): JSONObject {
        val docId = UUID.randomUUID().toString().replace("-", "").take(12)
        val dir = docDir(docId)
        val origFile = File(dir, "original.pdf")
        context.contentResolver.openInputStream(uri)?.use { input ->
            origFile.outputStream().use { output -> input.copyTo(output) }
        } ?: error("PDF 파일을 읽을 수 없습니다.")

        val pagesArr = JSONArray()
        val allRegions = JSONArray()

        val pfd = ParcelFileDescriptor.open(origFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(pfd)
        val pdDoc = PDDocument.load(origFile)

        try {
            val pageCount = renderer.pageCount
            for (i in 0 until pageCount) {
                // Render preview PNG via Android PdfRenderer
                val rPage = renderer.openPage(i)
                val targetW = 1190
                val targetH = max(100, (targetW.toFloat() * rPage.height / rPage.width.coerceAtLeast(1)).toInt())
                val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                rPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                rPage.close()

                val pngFile = File(dir, "page_$i.png")
                pngFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 92, it) }
                bmp.recycle()

                val pdPage = pdDoc.getPage(i)
                val pw = pdPage.mediaBox.width.coerceAtLeast(1f)
                val ph = pdPage.mediaBox.height.coerceAtLeast(1f)

                val lines = extractLines(pdDoc, i + 1)
                val pageText = lines.joinToString("\n") { it.text }.take(3000)

                pagesArr.put(JSONObject().apply {
                    put("index", i)
                    put("width_pt", pw.toDouble())
                    put("height_pt", ph.toDouble())
                    put("preview_url", "https://appassets.androidplatform.net/pdfs/$docId/page_$i.png")
                    put("page_text", pageText)
                })

                val pageRegions = analyzePageRegions(pdDoc, i, pw, ph, lines)
                for (reg in pageRegions) {
                    allRegions.put(JSONObject().apply {
                        put("id", reg.id)
                        put("page", reg.page)
                        put("x", reg.x)
                        put("y", reg.y)
                        put("w", reg.w)
                        put("h", reg.h)
                        put("label", reg.label)
                        put("source_type", reg.sourceType)
                        put("confidence", reg.confidence)
                        put("font_size", reg.fontSize)
                        put("context_text", reg.contextText)
                        put("text", "")
                    })
                }
            }
        } finally {
            pdDoc.close()
            renderer.close()
            pfd.close()
        }

        return JSONObject().apply {
            put("doc_id", docId)
            put("filename", filename)
            put("page_count", pagesArr.length())
            put("pages", pagesArr)
            put("regions", allRegions)
        }
    }

    private fun extractLines(doc: PDDocument, oneBasedPage: Int): List<LineBox> {
        val collected = mutableListOf<LineBox>()
        val stripper = object : PDFTextStripper() {
            init {
                startPage = oneBasedPage
                endPage = oneBasedPage
            }

            override fun writeString(text: String?, textPositions: List<TextPosition>?) {
                val raw = text ?: return
                val t = raw.trim()
                if (t.isEmpty() || textPositions.isNullOrEmpty()) return
                var minX = Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxX = 0f
                var maxY = 0f
                for (tp in textPositions) {
                    minX = min(minX, tp.xDirAdj)
                    minY = min(minY, tp.yDirAdj - tp.heightDir)
                    maxX = max(maxX, tp.xDirAdj + tp.widthDirAdj)
                    maxY = max(maxY, tp.yDirAdj)
                }
                collected.add(LineBox(t, raw, minX, minY, maxX, maxY, textPositions.toList()))
            }
        }
        try {
            stripper.getText(doc)
        } catch (_: Exception) {
        }
        return collected.sortedWith(compareBy({ it.y0 }, { it.x0 }))
    }

    private fun analyzePageRegions(
        doc: PDDocument,
        pageIndex: Int,
        pw: Float,
        ph: Float,
        lines: List<LineBox>
    ): List<Candidate> {
        val candidates = mutableListOf<Candidate>()

        fun add(x0: Float, y0: Float, x1: Float, y1: Float, label: String, src: String, conf: Double, fs: Int) {
            val nx0 = (x0 / pw).toDouble().coerceIn(0.01, 0.98)
            val ny0 = (y0 / ph).toDouble().coerceIn(0.01, 0.98)
            val nx1 = (x1 / pw).toDouble().coerceIn(nx0 + 0.03, 0.99)
            val ny1 = (y1 / ph).toDouble().coerceIn(ny0 + 0.018, 0.99)
            if ((nx1 - nx0) * pw < 28 || (ny1 - ny0) * ph < 12) return
            candidates.add(
                Candidate(
                    id = UUID.randomUUID().toString().replace("-", "").take(8),
                    page = pageIndex,
                    x = Math.round(nx0 * 10000.0) / 10000.0,
                    y = Math.round(ny0 * 10000.0) / 10000.0,
                    w = Math.round((nx1 - nx0) * 10000.0) / 10000.0,
                    h = Math.round((ny1 - ny0) * 10000.0) / 10000.0,
                    label = label,
                    sourceType = src,
                    confidence = conf,
                    fontSize = fs
                )
            )
        }

        // 1. AcroForm fields
        try {
            val acro = doc.documentCatalog.acroForm
            if (acro != null) {
                val targetPage = doc.getPage(pageIndex)
                for (field in acro.fields) {
                    if (field !is PDTerminalField) continue
                    for (widget in field.widgets) {
                        if (widget.page == targetPage && widget.rectangle != null) {
                            val r = widget.rectangle
                            val topY = ph - r.upperRightY
                            val botY = ph - r.lowerLeftY
                            add(r.lowerLeftX, topY, r.upperRightX, botY, "폼 필드: ${field.partialName ?: "입력"}", "form_field", 0.98, 14)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Blank lines (exact paren/underscore bounds via TextPosition.unicode) & label spaces
        for (idx in lines.indices) {
            val line = lines[idx]

            // 2a. Direct "(" ... ")" inside the same LineBox
            val openTp = line.positions.firstOrNull { it.unicode == "(" || it.unicode == "（" || it.unicode == "[" }
            val closeTp = line.positions.lastOrNull { it.unicode == ")" || it.unicode == "）" || it.unicode == "]" }
            if (openTp != null && closeTp != null && closeTp.xDirAdj > openTp.xDirAdj + 35f) {
                val bx0 = openTp.xDirAdj + openTp.widthDirAdj + 4f
                val bx1 = closeTp.xDirAdj - 4f
                add(bx0, max(0f, line.y0 - 4f), bx1, line.y1 + 3f, "괄호 빈칸 영역", "blank_line", 0.95, 14)
                continue
            }

            // 2b. Split "(" ... ")" across adjacent LineBoxes on the same horizontal line
            if (openTp != null && closeTp == null) {
                val nextCloseTp = lines.drop(idx + 1)
                    .filter { abs(it.y0 - line.y0) < 8f }
                    .flatMap { it.positions }
                    .firstOrNull { (it.unicode == ")" || it.unicode == "）" || it.unicode == "]") && it.xDirAdj > openTp.xDirAdj + 35f }
                if (nextCloseTp != null) {
                    val bx0 = openTp.xDirAdj + openTp.widthDirAdj + 4f
                    val bx1 = nextCloseTp.xDirAdj - 4f
                    add(bx0, max(0f, line.y0 - 4f), bx1, line.y1 + 3f, "괄호 빈칸 영역", "blank_line", 0.95, 14)
                    continue
                }
            }

            // 2c. Underscore blanks "_____"
            val uMatch = underscoreRegex.find(line.rawText)
            if (uMatch != null) {
                val underTps = line.positions.filter { it.unicode == "_" }
                val bx0 = underTps.firstOrNull()?.xDirAdj ?: line.x0
                val bx1 = underTps.lastOrNull()?.let { it.xDirAdj + it.widthDirAdj } ?: max(line.x1, line.x0 + 120f)
                if (bx1 - bx0 > 28f) {
                    add(bx0, max(0f, line.y0 - 4f), bx1, line.y1 + 3f, "밑줄 빈칸 영역", "blank_line", 0.92, 14)
                }
                continue
            }

            val m = labelRegex.find(line.text)
            if (m != null && line.x1 < pw * 0.85f) {
                val nextSameLine = lines.drop(idx + 1).firstOrNull {
                    abs(it.y0 - line.y0) < 8f && it.x0 > line.x1 + 10f
                }
                val rx0 = line.x1 + 8f
                val rx1 = if (nextSameLine != null) nextSameLine.x0 - 8f else pw * 0.90f
                if (rx1 - rx0 > 50f) {
                    add(rx0, max(0f, line.y0 - 3f), rx1, line.y1 + 4f, "항목 입력 (${m.value.trim()})", "label_space", 0.86, 14)
                }
            }
        }

        // 3. Question whitespace gaps
        for (idx in lines.indices) {
            val cur = lines[idx]
            if (!questionRegex.containsMatchIn(cur.text)) continue
            var nextY = ph * 0.92f
            for (j in idx + 1 until lines.size) {
                if (lines[j].y0 > cur.y1 + 6f) {
                    nextY = min(nextY, lines[j].y0 - 6f)
                    break
                }
            }
            val gap = nextY - (cur.y1 + 6f)
            if (gap >= 38f) {
                add(
                    max(pw * 0.07f, cur.x0),
                    cur.y1 + 6f,
                    pw * 0.92f,
                    min(cur.y1 + 6f + min(gap, 220f), nextY),
                    "문제 아래 답안 여백",
                    "question_gap",
                    0.76,
                    15
                )
            }
        }

        // Deduplicate
        candidates.sortByDescending { it.confidence }
        val kept = mutableListOf<Candidate>()
        for (c in candidates) {
            if (kept.none { iou(c, it) > 0.45 }) kept.add(c)
        }
        kept.sortWith(compareBy({ Math.round(it.y * 100) }, { Math.round(it.x * 100) }))
        kept.forEachIndexed { idx, item ->
            item.label = "#${idx + 1} ${item.label}"
            item.contextText = findNearbyContext(item, lines, pw, ph)
        }
        return kept
    }

    private fun iou(a: Candidate, b: Candidate): Double {
        val ix0 = max(a.x, b.x); val iy0 = max(a.y, b.y)
        val ix1 = min(a.x + a.w, b.x + b.w); val iy1 = min(a.y + a.h, b.y + b.h)
        if (ix1 <= ix0 || iy1 <= iy0) return 0.0
        val inter = (ix1 - ix0) * (iy1 - iy0)
        val areaA = max(1e-6, a.w * a.h)
        val areaB = max(1e-6, b.w * b.h)
        return inter / min(areaA, areaB)
    }

    private fun findNearbyContext(reg: Candidate, lines: List<LineBox>, pw: Float, ph: Float): String {
        val rx0 = (reg.x * pw).toFloat()
        val ry0 = (reg.y * ph).toFloat()
        val ry1 = ((reg.y + reg.h) * ph).toFloat()
        var bestText = ""
        var bestDist = Float.MAX_VALUE
        for (b in lines) {
            if (b.y1 >= ry0 - 8f && b.y0 <= ry1 + 8f && b.x0 <= rx0 + 30f) {
                val dist = max(0f, rx0 - b.x1) + abs(b.y0 - ry0) * 0.5f
                if (dist < bestDist) { bestDist = dist; bestText = b.text }
            } else if (b.y1 <= ry0 + 10f && (ry0 - b.y1) <= 160f) {
                val dist = (ry0 - b.y1) + abs(b.x0 - rx0) * 0.25f
                if (dist < bestDist) { bestDist = dist; bestText = b.text }
            }
        }
        return bestText.replace(Regex("\\s+"), " ").take(220)
    }

    fun previewCompositePng(
        docId: String,
        pageIndex: Int,
        regions: JSONArray,
        inkColor: String,
        jitter: Float
    ): Pair<ByteArray, List<String>> {
        val origFile = File(docDir(docId), "original.pdf")
        require(origFile.exists()) { "PDF를 찾을 수 없습니다." }

        val pfd = ParcelFileDescriptor.open(origFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(pfd)
        val rPage = renderer.openPage(pageIndex)
        val scale = 2.0f
        val bmpW = (rPage.width * scale).toInt().coerceAtLeast(100)
        val bmpH = (rPage.height * scale).toInt().coerceAtLeast(100)
        val pageBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        pageBmp.eraseColor(Color.WHITE)
        rPage.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val ptW = rPage.width.toFloat()
        val ptH = rPage.height.toFloat()
        rPage.close()
        renderer.close()
        pfd.close()

        val canvas = Canvas(pageBmp)
        val missingAll = mutableListOf<String>()
        val missingSeen = mutableSetOf<String>()

        for (i in 0 until regions.length()) {
            val reg = regions.getJSONObject(i)
            if (reg.optInt("page", 0) != pageIndex) continue
            val text = reg.optString("text", "").trim()
            if (text.isEmpty()) continue

            val x = reg.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f)
            val y = reg.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f)
            val w = reg.optDouble("w", 0.2).toFloat().coerceIn(0.02f, 1f - x)
            val h = reg.optDouble("h", 0.05).toFloat().coerceIn(0.015f, 1f - y)
            val fs = reg.optInt("font_size", 15).coerceIn(8, 48)

            val boxW = max(20, (w * ptW * scale).toInt())
            val boxH = max(20, (h * ptH * scale).toInt())
            val (hwBmp, missing) = handwriting.renderTextBlockBitmap(
                text, boxW, boxH, (fs * scale).toInt(), "default", inkColor, jitter, seed = 1000 + pageIndex * 100 + i
            )
            for (m in missing) if (missingSeen.add(m)) missingAll.add(m)
            canvas.drawBitmap(hwBmp, x * ptW * scale, y * ptH * scale, null)
            hwBmp.recycle()
        }

        val out = ByteArrayOutputStream()
        pageBmp.compress(Bitmap.CompressFormat.PNG, 95, out)
        pageBmp.recycle()
        return out.toByteArray() to missingAll
    }

    fun exportHandwrittenPdfToDownloads(
        docId: String,
        outFileName: String,
        regions: JSONArray,
        inkColor: String,
        jitter: Float
    ): List<String> {
        val origFile = File(docDir(docId), "original.pdf")
        require(origFile.exists()) { "PDF를 찾을 수 없습니다." }

        val doc = PDDocument.load(origFile)
        val missingAll = mutableListOf<String>()
        val missingSeen = mutableSetOf<String>()
        val scale = 2.5f

        try {
            for (i in 0 until regions.length()) {
                val reg = regions.getJSONObject(i)
                val text = reg.optString("text", "").trim()
                if (text.isEmpty()) continue
                val pageIdx = reg.optInt("page", 0)
                if (pageIdx < 0 || pageIdx >= doc.numberOfPages) continue

                val page = doc.getPage(pageIdx)
                val pw = page.mediaBox.width
                val ph = page.mediaBox.height

                val x = reg.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f)
                val y = reg.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f)
                val w = reg.optDouble("w", 0.2).toFloat().coerceIn(0.02f, 1f - x)
                val h = reg.optDouble("h", 0.05).toFloat().coerceIn(0.015f, 1f - y)
                val fs = reg.optInt("font_size", 15).coerceIn(8, 48)

                val boxW = max(20, (w * pw * scale).toInt())
                val boxH = max(20, (h * ph * scale).toInt())
                val (hwBmp, missing) = handwriting.renderTextBlockBitmap(
                    text, boxW, boxH, (fs * scale).toInt(), "default", inkColor, jitter, seed = 1000 + pageIdx * 100 + i
                )
                for (m in missing) if (missingSeen.add(m)) missingAll.add(m)

                val pdImg = LosslessFactory.createFromImage(doc, hwBmp)
                hwBmp.recycle()

                val pdfX = x * pw
                val pdfW = w * pw
                val pdfH = h * ph
                val pdfY = ph - (y * ph) - pdfH

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.drawImage(pdImg, pdfX, pdfY, pdfW, pdfH)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, outFileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("다운로드 저장 경로를 열 수 없습니다.")
                context.contentResolver.openOutputStream(uri)?.use { doc.save(it) }
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                File(dir, outFileName).outputStream().use { doc.save(it) }
            }
        } finally {
            doc.close()
        }
        return missingAll
    }
}
