package com.handwriting.studio

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var handwriting: HandwritingEngine
    private lateinit var pdfEngine: PdfLocalEngine

    private val pdfPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            val name = queryFileName(uri) ?: "assignment.pdf"
            thread {
                try {
                    val meta = pdfEngine.analyzePdfUri(uri, name)
                    val payload = JSONObject.quote(meta.toString())
                    runOnUiThread {
                        webView.evaluateJavascript("window.__onLocalPdfAnalyzed && window.__onLocalPdfAnalyzed($payload);", null)
                    }
                } catch (e: Exception) {
                    val err = JSONObject.quote(e.message ?: "PDF 분석 실패")
                    runOnUiThread {
                        webView.evaluateJavascript("window.__onLocalPdfError && window.__onLocalPdfError($err);", null)
                    }
                }
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        handwriting = HandwritingEngine(this)
        pdfEngine = PdfLocalEngine(this, handwriting)

        val pdfDir = File(filesDir, "pdfs").apply { mkdirs() }
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/static/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/pdfs/", WebViewAssetLoader.InternalStoragePathHandler(this, pdfDir))
            .build()

        val root = FrameLayout(this)
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true

            addJavascriptInterface(LocalStudioBridge(), "LocalStudio")

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val url = request?.url ?: return null
                    return assetLoader.shouldInterceptRequest(url)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val url = request?.url?.toString() ?: return false
                    val host = request.url.host ?: ""
                    if (host.contains("chatgpt.com") || host.contains("openai.com") || host.contains("google.com")) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        return true
                    }
                    return false
                }
            }

            webChromeClient = WebChromeClient()
        }
        root.addView(webView)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })

        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        checkGitHubUpdate()
    }

    private fun queryFileName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return uri.lastPathSegment
    }

    private fun checkGitHubUpdate(manual: Boolean = false) {
        val repo = "alexander071234/handwriting-app"
        thread {
            try {
                val conn = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode != 200) {
                    if (manual) {
                        runOnUiThread {
                            Toast.makeText(this, "GitHub 릴리스 페이지를 엽니다.", Toast.LENGTH_SHORT).show()
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$repo/releases/latest")))
                        }
                    }
                    return@thread
                }
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name", "").removePrefix("v")
                val current = packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.6"
                if (tag.isNotBlank() && tag != current) {
                    val assets = json.optJSONArray("assets")
                    var apkUrl = json.optString("html_url", "")
                    if (assets != null && assets.length() > 0) {
                        apkUrl = assets.getJSONObject(0).optString("browser_download_url", apkUrl)
                    }
                    runOnUiThread {
                        if (!isFinishing) {
                            AlertDialog.Builder(this)
                                .setTitle("새 APK 업데이트 (v$tag)")
                                .setMessage("최신 버전이 출시되었습니다. 다운로드하여 업데이트할까요?")
                                .setPositiveButton("업데이트") { _, _ ->
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)))
                                }
                                .setNegativeButton("나중에", null)
                                .show()
                        }
                    }
                } else if (manual) {
                    runOnUiThread {
                        Toast.makeText(this, "현재 최신 버전(v$current)입니다!", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                if (manual) {
                    runOnUiThread {
                        Toast.makeText(this, "버전 확인 실패: 인터넷 연결을 확인하세요.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    inner class LocalStudioBridge {
        @JavascriptInterface
        fun getAppVersion(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.6"
        } catch (_: Exception) {
            "1.0.6"
        }

        @JavascriptInterface
        fun checkUpdateManual() {
            checkGitHubUpdate(manual = true)
        }
        @JavascriptInterface
        fun getCharsets(): String = CharsetsAndSufficiency.getCatalogJson().toString()

        @JavascriptInterface
        fun getProfileStatus(): String = handwriting.getProfileStatus("default").toString()

        @JavascriptInterface
        fun addGlyph(charStr: String, strokesJson: String): String {
            return try {
                val sample = handwriting.addGlyphSample("default", charStr, JSONArray(strokesJson))
                JSONObject().apply {
                    put("sample", sample)
                    put("status", handwriting.getProfileStatus("default"))
                }.toString()
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "저장 실패").toString()
            }
        }

        @JavascriptInterface
        fun deleteGlyph(charStr: String): String {
            val removed = handwriting.deleteCharSamples("default", charStr)
            return JSONObject().apply {
                put("removed", removed)
                put("status", handwriting.getProfileStatus("default"))
            }.toString()
        }

        @JavascriptInterface
        fun exportGlyphsBackup(): String {
            return try {
                val raw = handwriting.exportRawGlyphsJson("default")
                val fileName = "handwriting_backup.json"
                val bytes = raw.toByteArray(Charsets.UTF_8)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                    dir.mkdirs()
                    File(dir, fileName).writeBytes(bytes)
                }
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "다운로드 폴더에 백업 저장됨: $fileName", Toast.LENGTH_LONG).show()
                }
                JSONObject().put("ok", true).put("filename", fileName).toString()
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "백업 실패").toString()
            }
        }

        @JavascriptInterface
        fun importGlyphsBackup(rawJson: String): String {
            return try {
                val added = handwriting.importRawGlyphsJson("default", rawJson)
                JSONObject().apply {
                    put("added", added)
                    put("status", handwriting.getProfileStatus("default"))
                }.toString()
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "복원 실패").toString()
            }
        }

        @JavascriptInterface
        fun renderPreview(
            text: String,
            inkColor: String,
            jitter: Double,
            fontSize: Int,
            width: Int,
            height: Int
        ): String {
            val (pngBytes, missing) = handwriting.renderPreviewPngBytes(
                text, width, height, fontSize, inkColor, jitter.toFloat()
            )
            val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)
            return JSONObject().apply {
                put("image_data_url", "data:image/png;base64,$b64")
                put("missing", JSONArray(missing))
            }.toString()
        }

        @JavascriptInterface
        fun pickAndAnalyzePdf() {
            runOnUiThread {
                pdfPickerLauncher.launch(arrayOf("application/pdf"))
            }
        }

        @JavascriptInterface
        fun previewComposite(
            docId: String,
            pageIndex: Int,
            regionsJson: String,
            inkColor: String,
            jitter: Double
        ): String {
            val (pngBytes, missing) = pdfEngine.previewCompositePng(
                docId, pageIndex, JSONArray(regionsJson), inkColor, jitter.toFloat()
            )
            val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)
            return JSONObject().apply {
                put("image_data_url", "data:image/png;base64,$b64")
                put("missing", JSONArray(missing))
            }.toString()
        }

        @JavascriptInterface
        fun exportPdf(
            docId: String,
            filename: String,
            regionsJson: String,
            inkColor: String,
            jitter: Double
        ): String {
            return try {
                val baseName = filename.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "output.pdf" }
                val outName = if (baseName.lowercase().endsWith(".pdf")) baseName else "$baseName.pdf"
                val missing = pdfEngine.exportHandwrittenPdfToDownloads(
                    docId, outName, JSONArray(regionsJson), inkColor, jitter.toFloat()
                )
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "다운로드 폴더에 저장됨: $outName", Toast.LENGTH_LONG).show()
                }
                JSONObject().apply {
                    put("ok", true)
                    put("filename", outName)
                    put("missing", JSONArray(missing))
                }.toString()
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "PDF 내보내기 실패").toString()
            }
        }
    }
}
