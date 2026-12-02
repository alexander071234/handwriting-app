package com.handwriting.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

typealias StrokePt = FloatArray // [x, y, pressure]
typealias Stroke = List<StrokePt>

class HandwritingEngine(private val context: Context) {

    private fun glyphsFile(profileId: String = "default"): File {
        val safe = profileId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "default" }
        val dir = File(context.filesDir, "profiles/$safe")
        dir.mkdirs()
        return File(dir, "glyphs.json")
    }

    @Synchronized
    fun loadGlyphs(profileId: String = "default"): MutableMap<String, MutableList<List<Stroke>>> {
        val file = glyphsFile(profileId)
        val result = mutableMapOf<String, MutableList<List<Stroke>>>()
        if (!file.exists()) return result
        try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val keys = root.keys()
            while (keys.hasNext()) {
                val ch = keys.next()
                val arr = root.getJSONArray(ch)
                val samples = mutableListOf<List<Stroke>>()
                for (i in 0 until arr.length()) {
                    val sampleObj = arr.getJSONObject(i)
                    val strokesArr = sampleObj.getJSONArray("strokes")
                    val strokes = mutableListOf<Stroke>()
                    for (s in 0 until strokesArr.length()) {
                        val ptsArr = strokesArr.getJSONArray(s)
                        val pts = mutableListOf<StrokePt>()
                        for (p in 0 until ptsArr.length()) {
                            val pt = ptsArr.getJSONArray(p)
                            pts.add(
                                floatArrayOf(
                                    pt.getDouble(0).toFloat(),
                                    pt.getDouble(1).toFloat(),
                                    if (pt.length() > 2) pt.getDouble(2).toFloat() else 0.7f
                                )
                            )
                        }
                        if (pts.size >= 2) strokes.add(pts)
                    }
                    if (strokes.isNotEmpty()) samples.add(strokes)
                }
                if (samples.isNotEmpty()) result[ch] = samples
            }
        } catch (_: Exception) {
        }
        return result
    }

    @Synchronized
    private fun saveRawJson(profileId: String, root: JSONObject) {
        glyphsFile(profileId).writeText(root.toString(), Charsets.UTF_8)
    }

    @Synchronized
    fun addGlyphSample(profileId: String, ch: String, strokesJson: JSONArray): JSONObject {
        val file = glyphsFile(profileId)
        val root = if (file.exists()) {
            try { JSONObject(file.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
        } else JSONObject()

        val cleaned = JSONArray()
        for (s in 0 until strokesJson.length()) {
            val sArr = strokesJson.getJSONArray(s)
            if (sArr.length() < 2) continue
            val pts = JSONArray()
            for (p in 0 until sArr.length()) {
                val pt = sArr.getJSONArray(p)
                val x = min(1f, max(0f, pt.getDouble(0).toFloat()))
                val y = min(1f, max(0f, pt.getDouble(1).toFloat()))
                val pr = min(1.5f, max(0.1f, if (pt.length() > 2) pt.getDouble(2).toFloat() else 0.7f))
                pts.put(JSONArray().apply { put(x); put(y); put(pr) })
            }
            if (pts.length() >= 2) cleaned.put(pts)
        }
        require(cleaned.length() > 0) { "유효한 획이 없습니다." }

        val sample = JSONObject().apply {
            put("id", UUID.randomUUID().toString().take(10))
            put("strokes", cleaned)
        }
        val list = root.optJSONArray(ch) ?: JSONArray()
        list.put(sample)
        root.put(ch, list)
        saveRawJson(profileId, root)
        return sample
    }

    @Synchronized
    fun deleteCharSamples(profileId: String, ch: String): Int {
        val file = glyphsFile(profileId)
        if (!file.exists()) return 0
        val root = try { JSONObject(file.readText(Charsets.UTF_8)) } catch (_: Exception) { return 0 }
        val removed = root.optJSONArray(ch)?.length() ?: 0
        root.remove(ch)
        saveRawJson(profileId, root)
        return removed
    }

    fun getProfileStatus(profileId: String = "default"): JSONObject {
        val glyphs = loadGlyphs(profileId)
        val counts = glyphs.mapValues { it.value.size }
        return CharsetsAndSufficiency.evaluateProfileSufficiency(counts, profileId)
    }

    @Synchronized
    fun exportRawGlyphsJson(profileId: String = "default"): String {
        val file = glyphsFile(profileId)
        return if (file.exists()) file.readText(Charsets.UTF_8) else "{}"
    }

    @Synchronized
    fun importRawGlyphsJson(profileId: String = "default", rawJson: String): Int {
        val incoming = JSONObject(rawJson)
        val file = glyphsFile(profileId)
        val current = if (file.exists()) {
            try { JSONObject(file.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
        } else JSONObject()

        var added = 0
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val ch = keys.next()
            val arr = incoming.optJSONArray(ch) ?: continue
            val existing = current.optJSONArray(ch) ?: JSONArray()
            for (i in 0 until arr.length()) {
                existing.put(arr.getJSONObject(i))
                added += 1
            }
            current.put(ch, existing)
        }
        saveRawJson(profileId, current)
        return added
    }

    private fun normalizeBbox(strokes: List<Stroke>): List<Stroke> {
        var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
        var any = false
        for (s in strokes) for (pt in s) {
            any = true
            minX = min(minX, pt[0]); maxX = max(maxX, pt[0])
            minY = min(minY, pt[1]); maxY = max(maxY, pt[1])
        }
        if (!any) return strokes
        val spanX = max(maxX - minX, 0.08f)
        val spanY = max(maxY - minY, 0.08f)
        val scale = max(spanX, spanY)
        val padX = (scale - spanX) / 2f
        val padY = (scale - spanY) / 2f
        return strokes.map { s ->
            s.map { pt -> floatArrayOf((pt[0] - minX + padX) / scale, (pt[1] - minY + padY) / scale, pt[2]) }
        }
    }

    private fun placeStrokes(strokes: List<Stroke>, x0: Float, y0: Float, x1: Float, y1: Float): List<Stroke> {
        val w = x1 - x0; val h = y1 - y0
        return strokes.map { s ->
            s.map { pt -> floatArrayOf(x0 + pt[0] * w, y0 + pt[1] * h, pt[2]) }
        }
    }

    private fun pickStrokes(glyphs: Map<String, List<List<Stroke>>>, ch: String, rng: Random): List<Stroke>? {
        val samples = glyphs[ch] ?: return null
        if (samples.isEmpty()) return null
        return samples[rng.nextInt(samples.size)]
    }

    private fun composeHangul(ch: String, glyphs: Map<String, List<List<Stroke>>>, rng: Random): List<Stroke>? {
        val code = ch[0].code
        if (code !in 0xAC00..0xD7A3) return null
        val off = code - 0xAC00
        val cho = CharsetsAndSufficiency.CHOSEONG_LIST[off / 588]
        val jung = CharsetsAndSufficiency.JUNGSEONG_LIST[(off % 588) / 28]
        val jong = CharsetsAndSufficiency.JONGSEONG_LIST[off % 28]

        val choS = pickStrokes(glyphs, cho, rng)?.let { normalizeBbox(it) } ?: return null
        val jungS = pickStrokes(glyphs, jung, rng)?.let { normalizeBbox(it) } ?: return null

        if (jong.isEmpty()) {
            return when (jung) {
                in CharsetsAndSufficiency.RIGHT_VOWELS ->
                    placeStrokes(choS, 0.06f, 0.14f, 0.48f, 0.84f) + placeStrokes(jungS, 0.50f, 0.08f, 0.94f, 0.90f)
                in CharsetsAndSufficiency.BOTTOM_VOWELS ->
                    placeStrokes(choS, 0.16f, 0.06f, 0.84f, 0.50f) + placeStrokes(jungS, 0.08f, 0.50f, 0.92f, 0.92f)
                else ->
                    placeStrokes(choS, 0.10f, 0.08f, 0.56f, 0.54f) + placeStrokes(jungS, 0.08f, 0.08f, 0.94f, 0.92f)
            }
        }

        val (choBox, jungBox, jongBox) = when (jung) {
            in CharsetsAndSufficiency.RIGHT_VOWELS -> Triple(
                floatArrayOf(0.06f, 0.06f, 0.48f, 0.54f),
                floatArrayOf(0.50f, 0.05f, 0.94f, 0.56f),
                floatArrayOf(0.14f, 0.58f, 0.86f, 0.95f)
            )
            in CharsetsAndSufficiency.BOTTOM_VOWELS -> Triple(
                floatArrayOf(0.18f, 0.04f, 0.82f, 0.36f),
                floatArrayOf(0.08f, 0.36f, 0.92f, 0.60f),
                floatArrayOf(0.16f, 0.62f, 0.84f, 0.95f)
            )
            else -> Triple(
                floatArrayOf(0.10f, 0.05f, 0.54f, 0.42f),
                floatArrayOf(0.08f, 0.05f, 0.92f, 0.58f),
                floatArrayOf(0.15f, 0.60f, 0.85f, 0.95f)
            )
        }

        val combined = placeStrokes(choS, choBox[0], choBox[1], choBox[2], choBox[3]) +
            placeStrokes(jungS, jungBox[0], jungBox[1], jungBox[2], jungBox[3])

        val compound = CharsetsAndSufficiency.COMPOUND_JONGSEONG[jong]
        if (compound != null && glyphs[jong].isNullOrEmpty()) {
            val s1 = pickStrokes(glyphs, compound.first, rng)?.let { normalizeBbox(it) } ?: return null
            val s2 = pickStrokes(glyphs, compound.second, rng)?.let { normalizeBbox(it) } ?: return null
            val midX = (jongBox[0] + jongBox[2]) / 2f
            return combined +
                placeStrokes(s1, jongBox[0], jongBox[1], midX - 0.02f, jongBox[3]) +
                placeStrokes(s2, midX + 0.02f, jongBox[1], jongBox[2], jongBox[3])
        }

        val jongS = pickStrokes(glyphs, jong, rng)?.let { normalizeBbox(it) } ?: return null
        return combined + placeStrokes(jongS, jongBox[0], jongBox[1], jongBox[2], jongBox[3])
    }

    private fun isWideChar(ch: Char): Boolean {
        val c = ch.code
        return (c in 0xAC00..0xD7A3) || (c in 0x3131..0x318E) || (c in 0x4E00..0x9FFF)
    }

    private fun advanceFactor(ch: Char): Float = when {
        ch == ' ' -> 0.42f
        isWideChar(ch) -> 0.92f
        ch in "ilI1.,!':;|" -> 0.42f
        ch in "mwMW" -> 0.78f
        else -> 0.58f
    }

    private fun inkColorInt(name: String): Int = when (name) {
        "blue" -> Color.argb(235, 18, 56, 148)
        "navy" -> Color.argb(240, 14, 32, 82)
        "pencil" -> Color.argb(200, 78, 82, 90)
        else -> Color.argb(235, 22, 24, 29)
    }

    fun renderTextBlockBitmap(
        text: String,
        widthPx: Int,
        heightPx: Int,
        fontSizePx: Int = 28,
        profileId: String = "default",
        inkColor: String = "black",
        jitter: Float = 0.35f,
        lineHeightMult: Float = 1.45f,
        seed: Int = 42
    ): Pair<Bitmap, List<String>> {
        val w = max(10, widthPx)
        val h = max(10, heightPx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val glyphs = loadGlyphs(profileId)
        val rng = Random(seed)
        val color = inkColorInt(inkColor)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.argb((Color.alpha(color) * 0.65f).toInt(), Color.red(color), Color.green(color), Color.blue(color))
            textSize = fontSizePx * 0.82f
            typeface = Typeface.DEFAULT
        }

        val fs = fontSizePx.toFloat()
        val lineH = fs * lineHeightMult
        val padX = fs * 0.25f
        val padY = fs * 0.20f
        val maxX = w - padX

        val missing = mutableListOf<String>()
        val missingSeen = mutableSetOf<String>()

        val lines = mutableListOf<String>()
        val rawLines = text.split("\n")
        for (raw in rawLines) {
            if (raw.isEmpty()) {
                lines.add("")
                continue
            }
            var cur = ""
            var curW = 0f
            for (ch in raw) {
                val adv = fs * advanceFactor(ch)
                if (cur.isNotEmpty() && curW + adv > maxX - padX) {
                    val spaceIdx = if (!isWideChar(ch)) cur.lastIndexOf(' ') else -1
                    if (spaceIdx > 0) {
                        lines.add(cur.substring(0, spaceIdx))
                        cur = cur.substring(spaceIdx + 1) + ch
                        curW = cur.sumOf { (fs * advanceFactor(it)).toDouble() }.toFloat()
                        continue
                    }
                    lines.add(cur)
                    cur = ch.toString()
                    curW = adv
                } else {
                    cur += ch
                    curW += adv
                }
            }
            if (cur.isNotEmpty()) lines.add(cur)
        }

        var y = padY
        for (line in lines) {
            if (y + fs * 0.9f > h) break
            var x = padX
            val lineDriftY = (rng.nextFloat() * 0.08f - 0.04f) * fs * jitter
            for (ch in line) {
                val chStr = ch.toString()
                val adv = fs * advanceFactor(ch)
                if (ch == ' ') {
                    x += adv + (rng.nextFloat() * 0.08f - 0.04f) * fs * jitter
                    continue
                }

                val strokes = pickStrokes(glyphs, chStr, rng) ?: composeHangul(chStr, glyphs, rng)
                val jx = (rng.nextFloat() * 0.08f - 0.04f) * fs * jitter
                val jy = lineDriftY + (rng.nextFloat() * 0.10f - 0.05f) * fs * jitter
                val scaleJ = 1f + (rng.nextFloat() * 0.12f - 0.06f) * jitter
                val angle = (rng.nextFloat() * 0.12f - 0.06f) * jitter
                val cosA = cos(angle.toDouble()).toFloat()
                val sinA = sin(angle.toDouble()).toFloat()

                if (strokes != null) {
                    val boxW = fs * (if (isWideChar(ch)) 0.94f else 0.78f) * scaleJ
                    val boxH = fs * 0.94f * scaleJ
                    val cx = x + boxW * 0.5f + jx
                    val cy = y + boxH * 0.5f + jy
                    val baseW = max(1.8f, fs * 0.065f)

                    for (s in strokes) {
                        for (i in 0 until s.size - 1) {
                            val p1 = s[i]; val p2 = s[i + 1]
                            val lx1 = (p1[0] - 0.5f) * boxW; val ly1 = (p1[1] - 0.5f) * boxH
                            val lx2 = (p2[0] - 0.5f) * boxW; val ly2 = (p2[1] - 0.5f) * boxH
                            val rx1 = cx + (lx1 * cosA - ly1 * sinA); val ry1 = cy + (lx1 * sinA + ly1 * cosA)
                            val rx2 = cx + (lx2 * cosA - ly2 * sinA); val ry2 = cy + (lx2 * sinA + ly2 * cosA)
                            strokePaint.strokeWidth = max(1.2f, baseW * ((p1[2] + p2[2]) * 0.5f))
                            canvas.drawLine(rx1, ry1, rx2, ry2, strokePaint)
                        }
                    }
                } else {
                    if (missingSeen.add(chStr)) missing.add(chStr)
                    canvas.drawText(chStr, x + jx, y + fs * 0.8f + jy, textPaint)
                }
                x += adv + (rng.nextFloat() * 0.05f - 0.02f) * fs * jitter
            }
            y += lineH
        }
        return bmp to missing
    }

    fun renderPreviewPngBytes(
        text: String,
        widthPx: Int,
        heightPx: Int,
        fontSizePx: Int,
        inkColor: String,
        jitter: Float
    ): Pair<ByteArray, List<String>> {
        val (bmp, missing) = renderTextBlockBitmap(text, widthPx, heightPx, fontSizePx, "default", inkColor, jitter)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray() to missing
    }
}
