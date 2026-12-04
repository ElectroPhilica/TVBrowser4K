package com.example.tvbrowser

import android.app.Presentation
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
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
    private lateinit var btnVideo4kMode: Button
    private lateinit var video4kSurfaceView: SurfaceView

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

    // متغيرات خط أنابيب الفيديو 4K التجريبي
    private var isVideo4kActive = false
    private var pendingVideo4kStart = false
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: WebPresentation? = null
    private var encoder: MediaCodec? = null
    private var decoder: MediaCodec? = null
    @Volatile private var pipelineRunning = false

    private val pickPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openPdfFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableBestColorAnd4K()
        setContentView(R.layout.activity_main)

        webContainer = findViewById(R.id.webContainer)
        webView = findViewById(R.id.webView)
        urlInput = findViewById(R.id.urlInput)
        progressBar = findViewById(R.id.progressBar)
        cursorView = findViewById(R.id.cursorView)
        btnCursorMode = findViewById(R.id.btnCursorMode)
        btnVideo4kMode = findViewById(R.id.btnVideo4kMode)
        video4kSurfaceView = findViewById(R.id.video4kSurfaceView)

        pdfViewerLayout = findViewById(R.id.pdfViewerLayout)
        pdfImageView = findViewById(R.id.pdfImageView)
        txtPdfPage = findViewById(R.id.txtPdfPage)

        video4kSurfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (pendingVideo4kStart) {
                    pendingVideo4kStart = false
                    launchVideo4kWithSurface(holder.surface)
                }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })

        setupCursorAppearance()
        setupWebView()
        setupBrowserControls()
        setupPdfControls()

        webView.loadUrl(homeUrl)
    }

    private fun enableBestColorAnd4K() {
        // تفعيل أوسع نطاق لوني متاح في الشاشة (Wide Color Gamut)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        }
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

    private fun setupCursorAppearance() {
        cursorView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CCFF5722"))
            setStroke(3, Color.WHITE)
        }
    }

    private fun setupWebView() {
        val density = resources.displayMetrics.density
        val exactScale = (100f / density).toInt().coerceIn(25, 100)
        webView.setInitialScale(exactScale)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = 75
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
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
        findViewById<Button>(R.id.btnZoomOut).setOnClickListener { webView.zoomOut() }
        findViewById<Button>(R.id.btnZoomIn).setOnClickListener { webView.zoomIn() }
        findViewById<Button>(R.id.btnSaveBookmark).setOnClickListener { saveCurrentBookmark() }
        findViewById<Button>(R.id.btnBookmarks).setOnClickListener { showBookmarksDialog() }
        findViewById<Button>(R.id.btnOpenPdf).setOnClickListener {
            pickPdfLauncher.launch(arrayOf("application/pdf"))
        }
        btnCursorMode.setOnClickListener { toggleCursorMode(!isCursorMode) }
        btnVideo4kMode.setOnClickListener {
            if (isVideo4kActive) stopVideo4kPipeline() else startVideo4kPipeline()
        }

        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                loadEnteredUrl()
                true
            } else false
        }
    }

    // =========================================================================
    // البحث عن أفضل مشفر 4K عتادي + أفضل نظام ألوان وتشغيل طبقة الفيديو
    // =========================================================================
    private data class EncoderMatch(
        val codecName: String,
        val mimeType: String,
        val bestProfile: Int,
        val width: Int,
        val height: Int,
        val isSoftware: Boolean
    )

    private fun collectCandidateEncoders(): List<EncoderMatch> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val preferredMimes = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)
        val candidates = mutableListOf<EncoderMatch>()

        // نجمع مشفرات المعالج (CPU) ومشفرات العتاد، مع تجربة الدقة الكاملة ثم الأقل
        for (mime in preferredMimes) {
            for (info in list) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue

                val isSw = info.name.startsWith("OMX.google.", ignoreCase = true) ||
                    info.name.startsWith("c2.android.", ignoreCase = true) ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly)

                val caps = info.getCapabilitiesForType(mime)
                val vCaps = caps.videoCapabilities ?: continue
                val bestProfile = pickBestColorProfile(mime, caps.profileLevels)

                if (vCaps.isSizeSupported(3840, 2160)) {
                    candidates.add(EncoderMatch(info.name, mime, bestProfile, 3840, 2160, isSw))
                }
                val maxW = vCaps.supportedWidths.upper.coerceAtMost(3840)
                val maxH = vCaps.getSupportedHeightsFor(maxW).upper.coerceAtMost(2160)
                if (vCaps.isSizeSupported(maxW, maxH) && (maxW != 3840 || maxH != 2160)) {
                    candidates.add(EncoderMatch(info.name, mime, bestProfile, maxW, maxH, isSw))
                }
                if (vCaps.isSizeSupported(1920, 1080)) {
                    candidates.add(EncoderMatch(info.name, mime, bestProfile, 1920, 1080, isSw))
                }
            }
        }

        // وضع مشفرات المعالج (CPU) أولاً لتفادي خطأ MediaTek OMX -12، مع ترتيب الأعلى دقة أولاً
        return candidates.sortedWith(
            compareByDescending<EncoderMatch> { it.isSoftware }
                .thenByDescending { it.width * it.height }
        )
    }

    private fun pickBestColorProfile(mime: String, levels: Array<MediaCodecInfo.CodecProfileLevel>?): Int {
        if (levels == null) return -1
        val priority = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
            listOf(
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
            )
        } else {
            listOf(
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444,
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10,
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                MediaCodecInfo.CodecProfileLevel.AVCProfileMain
            )
        }
        for (p in priority) {
            if (levels.any { it.profile == p }) return p
        }
        return -1
    }

    private fun startVideo4kPipeline() {
        video4kSurfaceView.visibility = View.VISIBLE
        val surface = video4kSurfaceView.holder.surface
        if (surface != null && surface.isValid) {
            launchVideo4kWithSurface(surface)
        } else {
            pendingVideo4kStart = true
        }
    }

    private fun launchVideo4kWithSurface(outputSurface: Surface) {
        val candidates = collectCandidateEncoders()
        if (candidates.isEmpty()) {
            Toast.makeText(this, "لم يتم العثور على أي مشفر فيديو مدعوم", Toast.LENGTH_LONG).show()
            stopVideo4kPipeline()
            return
        }

        var startedMatch: EncoderMatch? = null
        var startedFormat: MediaFormat? = null
        var lastError = ""

        for (match in candidates) {
            // نجرب أولاً مع تحسينات الألوان، ثم بالإعدادات الأساسية إذا رفضها المشفر
            for (useAdvancedColor in listOf(true, false)) {
                var testEnc: MediaCodec? = null
                var testSurface: Surface? = null
                try {
                    val bitrate = if (match.width >= 3840) 12_000_000 else 6_000_000
                    val format = MediaFormat.createVideoFormat(match.mimeType, match.width, match.height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, 10)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        if (useAdvancedColor) {
                            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                            if (match.bestProfile != -1) {
                                setInteger(MediaFormat.KEY_PROFILE, match.bestProfile)
                            }
                        }
                    }

                    testEnc = MediaCodec.createByCodecName(match.codecName)
                    testEnc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    testSurface = testEnc.createInputSurface()
                    testEnc.start()

                    encoder = testEnc
                    startedMatch = match
                    startedFormat = format

                    val dec = MediaCodec.createDecoderByType(match.mimeType)
                    dec.configure(format, outputSurface, null, 0)
                    dec.start()
                    decoder = dec

                    (webView.parent as? ViewGroup)?.removeView(webView)
                    val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                    virtualDisplay = dm.createVirtualDisplay(
                        "TV4KWebDisplay",
                        match.width,
                        match.height,
                        320,
                        testSurface,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                    )
                    presentation = WebPresentation(this, virtualDisplay!!.display, webView).apply { show() }
                    break
                } catch (e: Exception) {
                    lastError = e.message ?: "Error"
                    try { testSurface?.release() } catch (_: Exception) {}
                    try { testEnc?.stop(); testEnc?.release() } catch (_: Exception) {}
                    encoder = null
                    try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
                    decoder = null
                }
            }
            if (startedMatch != null) break
        }

        if (startedMatch == null || encoder == null || decoder == null || startedFormat == null) {
            Toast.makeText(this, "تعذر تشغيل أي مشفر: $lastError", Toast.LENGTH_LONG).show()
            stopVideo4kPipeline()
            return
        }

        isVideo4kActive = true
        pipelineRunning = true
        btnVideo4kMode.text = "إيقاف 4K"

        Toast.makeText(
            this,
            "تم التفعيل بدقة ${startedMatch.width}x${startedMatch.height} عبر: ${startedMatch.codecName}",
            Toast.LENGTH_LONG
        ).show()

        startCodecLoop(encoder!!, decoder!!)
    }

    private fun startCodecLoop(enc: MediaCodec, dec: MediaCodec) {
        Executors.newSingleThreadExecutor().execute {
            val encInfo = MediaCodec.BufferInfo()
            val decInfo = MediaCodec.BufferInfo()
            while (pipelineRunning) {
                try {
                    val outIdx = enc.dequeueOutputBuffer(encInfo, 10_000)
                    if (outIdx >= 0) {
                        val encBuf = enc.getOutputBuffer(outIdx)
                        if (encBuf != null && encInfo.size > 0) {
                            val inIdx = dec.dequeueInputBuffer(10_000)
                            if (inIdx >= 0) {
                                val decBuf = dec.getInputBuffer(inIdx)
                                decBuf?.clear()
                                decBuf?.put(encBuf)
                                dec.queueInputBuffer(inIdx, 0, encInfo.size, encInfo.presentationTimeUs, encInfo.flags)
                            }
                        }
                        enc.releaseOutputBuffer(outIdx, false)
                    }

                    val decOutIdx = dec.dequeueOutputBuffer(decInfo, 0)
                    if (decOutIdx >= 0) {
                        dec.releaseOutputBuffer(decOutIdx, true)
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private fun stopVideo4kPipeline() {
        pendingVideo4kStart = false
        pipelineRunning = false
        isVideo4kActive = false
        btnVideo4kMode.text = "4K فيديو"
        video4kSurfaceView.visibility = View.GONE

        try { presentation?.dismiss() } catch (_: Exception) {}
        presentation = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
        encoder = null
        try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
        decoder = null

        if (webView.parent !== webContainer) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webContainer.addView(webView, 0)
        }
    }

    private class WebPresentation(
        context: Context,
        display: Display,
        private val contentWebView: WebView
    ) : Presentation(context, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(contentWebView)
        }
    }

    // =========================================================================
    // قارئ PDF والفأرة والمفضلة
    // =========================================================================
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
                    val scaleX = if (isVideo4kActive && webContainer.width > 0) 3840f / webContainer.width else 1f
                    val scaleY = if (isVideo4kActive && webContainer.height > 0) 2160f / webContainer.height else 1f
                    simulateClickOnWebView((cursorX + 11f) * scaleX, (cursorY + 11f) * scaleY)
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
        stopVideo4kPipeline()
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
