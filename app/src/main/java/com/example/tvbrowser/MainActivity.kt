package com.example.tvbrowser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var webContainer: FrameLayout
    private lateinit var urlInput: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var cursorView: View
    private lateinit var btnCursorMode: Button

    private lateinit var pdfViewerLayout: LinearLayout
    private lateinit var pdfImageView: ImageView
    private lateinit var txtPdfPage: TextView
    private var pdfRenderer: PdfRenderer? = null
    private var pdfDescriptor: ParcelFileDescriptor? = null
    private var currentPdfPage = 0

    private val homeUrl = "https://www.google.com"
    private val targetFrameIntervalMs = 100L // 10 FPS

    private var isCursorMode = false
    private var cursorX = 400f
    private var cursorY = 300f
    private var lastCursorMoveTime = 0L

    private val pickPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openPdfFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableTrue4KResolution()
        setContentView(R.layout.activity_main)

        webContainer = findViewById(R.id.webContainer)
        webView = findViewById(R.id.webView)
        urlInput = findViewById(R.id.urlInput)
        progressBar = findViewById(R.id.progressBar)
        cursorView = findViewById(R.id.cursorView)
        btnCursorMode = findViewById(R.id.btnCursorMode)

        pdfViewerLayout = findViewById(R.id.pdfViewerLayout)
        pdfImageView = findViewById(R.id.pdfImageView)
        txtPdfPage = findViewById(R.id.txtPdfPage)

        setupCursorAppearance()
        setupWebView()
        setupBrowserControls()
        setupPdfControls()

        webView.loadUrl(homeUrl)
    }

    private fun setupCursorAppearance() {
        cursorView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CCFF5722"))
            setStroke(3, Color.WHITE)
        }
    }

    private fun setupWebView() {
        val density = resources.displayMetrics.density
        // إلغاء تكبير النظام التلقائي ليظهر كل بكسل بحجمه الحقيقي
        val exactScale = (100f / density).toInt().coerceIn(25, 100)
        webView.setInitialScale(exactScale)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = 100
            mediaPlaybackRequiresUserGesture = true

            // تفعيل أزرار التكبير والتصغير البرمجية وإجبار المواقع على نسخة الكمبيوتر
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        }

        // عرض الدقة الفعلية التي سمحت بها الشاشة للتأكد
        webView.post {
            Toast.makeText(
                this,
                "الدقة الفعلية: ${webView.width}x${webView.height} | التكبير: ${exactScale}%",
                Toast.LENGTH_LONG
            ).show()
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.lowercase().endsWith(".pdf")) {
                    downloadAndOpenPdf(url)
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                urlInput.setText(url)
                apply10FpsThrottle()
                applyDesktopViewportScale() // فرض عرض سطح المكتب الكامل
            }
        }

        webView.setDownloadListener { url, _, _, mimetype, _ ->
            if (mimetype == "application/pdf" || url.lowercase().contains(".pdf")) {
                downloadAndOpenPdf(url)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }
        }
    }

    private fun setupBrowserControls() {
        findViewById<Button>(R.id.btnBack).setOnClickListener { if (webView.canGoBack()) webView.goBack() }
        findViewById<Button>(R.id.btnForward).setOnClickListener { if (webView.canGoForward()) webView.goForward() }
        findViewById<Button>(R.id.btnReload).setOnClickListener { webView.reload() }
        findViewById<Button>(R.id.btnHome).setOnClickListener { webView.loadUrl(homeUrl) }
        findViewById<Button>(R.id.goButton).setOnClickListener { loadEnteredUrl() }
        findViewById<Button>(R.id.btnSaveBookmark).setOnClickListener { saveCurrentBookmark() }
        findViewById<Button>(R.id.btnBookmarks).setOnClickListener { showBookmarksDialog() }
        findViewById<Button>(R.id.btnOpenPdf).setOnClickListener {
            pickPdfLauncher.launch(arrayOf("application/pdf"))
        }
        btnCursorMode.setOnClickListener { toggleCursorMode(!isCursorMode) }

        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                loadEnteredUrl()
                true
            } else false
        }
    }

    private fun setupPdfControls() {
        findViewById<Button>(R.id.btnPdfPrev).setOnClickListener {
            if (currentPdfPage > 0) renderPdfPage(currentPdfPage - 1)
        }
        findViewById<Button>(R.id.btnPdfNext).setOnClickListener {
            val count = pdfRenderer?.pageCount ?: 0
            if (currentPdfPage < count - 1) renderPdfPage(currentPdfPage + 1)
        }
        findViewById<Button>(R.id.btnPdfClose).setOnClickListener { closePdfViewer() }
    }

    private fun downloadAndOpenPdf(pdfUrl: String) {
        Toast.makeText(this, "جاري تحميل ملف PDF...", Toast.LENGTH_SHORT).show()
        Executors.newSingleThreadExecutor().execute {
            try {
                val tempFile = File(cacheDir, "temp_document.pdf")
                URL(pdfUrl).openStream().use { input ->
                    FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                }
                runOnUiThread { openPdfFromFile(tempFile) }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "تعذر فتح ملف PDF: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openPdfFromUri(uri: Uri) {
        try {
            closePdfResources()
            pdfDescriptor = contentResolver.openFileDescriptor(uri, "r") ?: return
            pdfRenderer = PdfRenderer(pdfDescriptor!!)
            pdfViewerLayout.visibility = View.VISIBLE
            renderPdfPage(0)
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر قراءة ملف PDF", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openPdfFromFile(file: File) {
        try {
            closePdfResources()
            pdfDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pdfRenderer = PdfRenderer(pdfDescriptor!!)
            pdfViewerLayout.visibility = View.VISIBLE
            renderPdfPage(0)
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر عرض ملف PDF", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderPdfPage(index: Int) {
        val renderer = pdfRenderer ?: return
        if (index < 0 || index >= renderer.pageCount) return

        currentPdfPage = index
        val page = renderer.openPage(index)

        val targetWidth = 2160
        val targetHeight = (targetWidth * page.height) / page.width
        val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)

        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()

        pdfImageView.setImageBitmap(bitmap)
        txtPdfPage.text = "${index + 1} / ${renderer.pageCount}"
    }

    private fun closePdfViewer() {
        pdfViewerLayout.visibility = View.GONE
        closePdfResources()
    }

    private fun closePdfResources() {
        pdfRenderer?.close()
        pdfRenderer = null
        pdfDescriptor?.close()
        pdfDescriptor = null
    }

    private fun toggleCursorMode(enable: Boolean) {
        isCursorMode = enable
        if (enable) {
            cursorX = webContainer.width / 2f
            cursorY = webContainer.height / 2f
            cursorView.x = cursorX
            cursorView.y = cursorY
            cursorView.visibility = View.VISIBLE
            btnCursorMode.text = "إيقاف الفأرة"
        } else {
            cursorView.visibility = View.GONE
            btnCursorMode.text = "فأرة"
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isCursorMode && event.action == KeyEvent.ACTION_DOWN) {
            val step = 32f
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { moveCursor(0f, -step); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { moveCursor(0f, step); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { moveCursor(-step, 0f); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { moveCursor(step, 0f); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    simulateClickOnWebView(cursorX + 11f, cursorY + 11f)
                    return true
                }
                KeyEvent.KEYCODE_BACK -> { toggleCursorMode(false); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun moveCursor(dx: Float, dy: Float) {
        val now = System.currentTimeMillis()
        if (now - lastCursorMoveTime < targetFrameIntervalMs) return
        lastCursorMoveTime = now

        val maxW = (webContainer.width - cursorView.width).coerceAtLeast(0).toFloat()
        val maxH = (webContainer.height - cursorView.height).coerceAtLeast(0).toFloat()

        if (cursorY + dy <= 0f) webView.scrollBy(0, -120)
        if (cursorY + dy >= maxH) webView.scrollBy(0, 120)

        cursorX = (cursorX + dx).coerceIn(0f, maxW)
        cursorY = (cursorY + dy).coerceIn(0f, maxH)
        cursorView.x = cursorX
        cursorView.y = cursorY
    }

    private fun simulateClickOnWebView(x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(down)
        webView.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun saveCurrentBookmark() {
        val url = webView.url ?: return
        val title = webView.title ?: url
        val prefs = getSharedPreferences("tv_bookmarks", Context.MODE_PRIVATE)
        val set = prefs.getStringSet("items", emptySet())?.toMutableSet() ?: mutableSetOf()
        set.add("$title|$url")
        prefs.edit().putStringSet("items", set).apply()
        Toast.makeText(this, "تم الحفظ في المفضلة", Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarksDialog() {
        val prefs = getSharedPreferences("tv_bookmarks", Context.MODE_PRIVATE)
        val items = prefs.getStringSet("items", emptySet())?.toList() ?: emptyList()
        if (items.isEmpty()) {
            Toast.makeText(this, "المفضلة فارغة حالياً", Toast.LENGTH_SHORT).show()
            return
        }
        val titles = items.map { it.substringBefore("|") }.toTypedArray()
        val urls = items.map { it.substringAfter("|") }

        AlertDialog.Builder(this)
            .setTitle("المفضلة")
            .setItems(titles) { _, which -> webView.loadUrl(urls[which]) }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun enableTrue4KResolution() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            val display: Display = windowManager.defaultDisplay
            val mode4k = display.supportedModes
                .filter { it.physicalWidth >= 3840 && it.physicalHeight >= 2160 }
                .minByOrNull { it.refreshRate }
            if (mode4k != null) {
                val params = window.attributes
                params.preferredDisplayModeId = mode4k.modeId
                window.attributes = params
            }
        }
    }

    private fun apply10FpsThrottle() {
        val jsThrottle = """
            (function() {
                if (window.__fpsThrottled) return;
                window.__fpsThrottled = true;
                const originalRAF = window.requestAnimationFrame;
                let lastTime = 0;
                window.requestAnimationFrame = function(callback) {
                    const now = Date.now();
                    const delay = Math.max(0, $targetFrameIntervalMs - (now - lastTime));
                    return setTimeout(function() {
                        lastTime = Date.now();
                        originalRAF(callback);
                    }, delay);
                };
                const style = document.createElement('style');
                style.innerHTML = '* { transition-duration: 0.01ms !important; animation-duration: 0.01ms !important; }';
                document.head.appendChild(style);
            })();
        """.trimIndent()
        webView.evaluateJavascript(jsThrottle, null)
    }

    private fun applyDesktopViewportScale() {
        val jsViewport = """
            (function() {
                var meta = document.querySelector('meta[name="viewport"]');
                if (!meta) {
                    meta = document.createElement('meta');
                    meta.name = 'viewport';
                    document.head.appendChild(meta);
                }
                // إجبار الصفحة على العرض بدقة سطح مكتب عريضة وإلغاء التكبير
                var scale = (1 / (window.devicePixelRatio || 1)).toFixed(2);
                meta.content = 'width=3840, initial-scale=' + scale;
            })();
        """.trimIndent()
        webView.evaluateJavascript(jsViewport, null)
    }

    private fun loadEnteredUrl() {
        var url = urlInput.text.toString().trim()
        if (url.isNotEmpty()) {
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "https://$url"
            }
            if (url.lowercase().endsWith(".pdf")) {
                downloadAndOpenPdf(url)
            } else {
                webView.loadUrl(url)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        closePdfResources()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (pdfViewerLayout.visibility == View.VISIBLE) {
            closePdfViewer()
        } else if (isCursorMode) {
            toggleCursorMode(false)
        } else if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
