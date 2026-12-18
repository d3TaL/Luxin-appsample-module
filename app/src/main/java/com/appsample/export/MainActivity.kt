package com.appsample.export

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import com.appsample.export.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var lastExportFile: File? = null
    private var exportScriptB64: String = ""
    private var resolvedUserAgent: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    private var popupWebView: WebView? = null
    private var popupCloseRunnable: Runnable? = null
    private var delayedDomCheckRunnable: Runnable? = null
    private var exportTimeoutRunnable: Runnable? = null
    private var renderProcessDead = false
    private var autoDiagnosedOnce = false
    private var isModuleMode = false

    private val logLock = Any()
    private val uiLogLines = ArrayDeque<String>(MAX_UI_LOG_LINES)
    private val fullLogLines = ArrayDeque<String>()
    private val blockedByHost = ConcurrentHashMap<String, AtomicInteger>()
    private val suppressedConsoleCount = AtomicInteger(0)
    private val suppressedErrorCount = AtomicInteger(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        isModuleMode = callingActivity != null || LuxinModuleContract.isLuxinAction(intent?.action)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val darkTheme = if (intent?.hasExtra(LuxinModuleContract.EXTRA_DARK_THEME) == true) {
            intent.getBooleanExtra(LuxinModuleContract.EXTRA_DARK_THEME, systemDark)
        } else {
            systemDark
        }
        applyLuxinTheme(darkTheme)

        val modeSubtitle = LuxinModuleContract.formatImportModeLabel(
            intent?.getStringExtra(LuxinModuleContract.EXTRA_IMPORT_MODE),
        )
        if (modeSubtitle != null) {
            binding.subtitleText.text = modeSubtitle
            binding.subtitleText.visibility = View.VISIBLE
        }
        binding.btnExport.setText(
            if (isModuleMode) R.string.btn_import_to_luxin else R.string.btn_export,
        )

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        WebView.setWebContentsDebuggingEnabled(true)

        val wvPkg = WebView.getCurrentWebViewPackage()
        uiLog(
            "init moduleMode=$isModuleMode caller=${callingPackage ?: "none"} " +
                "android=${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) " +
                "device=${Build.MANUFACTURER} ${Build.MODEL} " +
                "webview=${wvPkg?.packageName ?: "unknown"} ${wvPkg?.versionName ?: "?"}",
        )

        val raw = assets.open(ASSET_JS).readBytes()
        exportScriptB64 = Base64.encodeToString(raw, Base64.NO_WRAP)
        uiLog("asset js bytes=${raw.size} b64=${exportScriptB64.length}")

        resolvedUserAgent = buildCleanUserAgent()
        setupWebView(binding.webView, isPopup = false)

        binding.btnBack.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
        binding.btnToggleDebug.setOnClickListener {
            binding.debugPanel.visibility =
                if (binding.debugPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        binding.btnExport.setOnClickListener { runExport() }
        binding.btnReload.setOnClickListener { reloadMap() }
        binding.btnShare.setOnClickListener { shareLastExport() }
        binding.btnDiagnose.setOnClickListener { runDiagnose(source = "button") }
        binding.btnExportLog.setOnClickListener { exportLog() }
        binding.btnCopyLog.setOnClickListener { copyLog() }
        binding.btnClearLog.setOnClickListener { clearLogs() }

        binding.statusText.setText(R.string.status_loading)
        uiLog("loadUrl $MAP_URL")
        binding.webView.loadUrl(MAP_URL)
    }

    private fun applyLuxinTheme(darkTheme: Boolean) {
        val bg = Color.parseColor(if (darkTheme) "#141319" else "#F3EBDC")
        val surface = Color.parseColor(if (darkTheme) "#1C1B22" else "#FBF6EC")
        val textPrimary = Color.parseColor(if (darkTheme) "#ECE5D8" else "#3B2F22")
        val textSecondary = Color.parseColor(if (darkTheme) "#B3ECE5D8" else "#B33B2F22")
        val gold = Color.parseColor(if (darkTheme) "#D3BC8E" else "#8C6A2F")
        val onGold = Color.parseColor(if (darkTheme) "#2A2418" else "#FFFBF3")
        val divider = Color.parseColor(if (darkTheme) "#26D3BC8E" else "#338C6A2F")
        val logBg = Color.parseColor(if (darkTheme) "#26000000" else "#143B2F22")

        binding.rootLayout.setBackgroundColor(bg)
        binding.topBar.setBackgroundColor(surface)
        binding.panel.setBackgroundColor(surface)
        binding.topDivider.setBackgroundColor(divider)
        binding.bottomDivider.setBackgroundColor(divider)
        binding.logScroll.setBackgroundColor(logBg)

        binding.titleText.setTextColor(textPrimary)
        binding.subtitleText.setTextColor(textSecondary)
        binding.statusText.setTextColor(textSecondary)
        binding.logText.setTextColor(textSecondary)

        val iconTint = ColorStateList.valueOf(textPrimary)
        val mutedTint = ColorStateList.valueOf(textSecondary)
        ImageViewCompat.setImageTintList(binding.btnBack, iconTint)
        ImageViewCompat.setImageTintList(binding.btnReload, mutedTint)
        ImageViewCompat.setImageTintList(binding.btnToggleDebug, mutedTint)

        binding.btnExport.backgroundTintList = ColorStateList.valueOf(gold)
        binding.btnExport.setTextColor(onGold)
        binding.btnDiagnose.setTextColor(gold)
        binding.btnExportLog.setTextColor(gold)
        binding.btnCopyLog.setTextColor(gold)
        binding.btnClearLog.setTextColor(textSecondary)
        binding.btnShare.setTextColor(gold)

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !darkTheme
        controller.isAppearanceLightNavigationBars = !darkTheme
    }

    private fun buildCleanUserAgent(): String {
        return try {
            val defaultUa = WebSettings.getDefaultUserAgent(this)
            defaultUa
                .replace("; wv", "")
                .replace(Regex("""Version/\d+(\.\d+)*\s*"""), "")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()
        } catch (e: Exception) {
            uiLog("UA fallback after error: ${e.message}")
            FALLBACK_CHROME_UA
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(webView: WebView, isPopup: Boolean) {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            if (resolvedUserAgent.isNotBlank()) {
                userAgentString = resolvedUserAgent
            }
            uiLog("UA (${if (isPopup) "popup" else "main"}): $userAgentString")
        }

        if (!isPopup) {
            webView.addJavascriptInterface(
                JsBridge(
                    onProgress = { json -> runOnUiThread { handleProgressJson(json) } },
                    onLog = { msg -> runOnUiThread { uiLog("js: $msg") } },
                ),
                BRIDGE_NAME,
            )
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                if (isNoisyConsoleMessage(consoleMessage)) {
                    suppressedConsoleCount.incrementAndGet()
                    return true
                }
                val line =
                    "console.${consoleMessage.messageLevel().name} " +
                        "${consoleMessage.sourceId()}:${consoleMessage.lineNumber()} " +
                        consoleMessage.message()
                uiLog(line)
                return true
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!isPopup && newProgress % 25 == 0) {
                    uiLog("progress $newProgress% url=${view?.url}")
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean {
                uiLog("onCreateWindow dialog=$isDialog gesture=$isUserGesture")
                closePopup()
                val popup = WebView(this@MainActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
                popupWebView = popup
                setupWebView(popup, isPopup = true)
                binding.webContainer.addView(popup)

                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = popup
                resultMsg?.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                val cookieLen = getMapCookieLength()
                uiLog("onCloseWindow mapCookieLen=$cookieLen")
                closePopup()
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                if (request == null || request.isForMainFrame) return null
                val uri = request.url ?: return null
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                if (scheme != "http" && scheme != "https") return null
                val host = uri.host?.lowercase(Locale.ROOT) ?: return null
                if (!isBlockedAdHost(host)) return null

                blockedByHost.computeIfAbsent(host) { AtomicInteger(0) }.incrementAndGet()
                val path = uri.encodedPath?.lowercase(Locale.ROOT).orEmpty()
                val isJs = path.endsWith(".js") || path.endsWith(".mjs")
                val headers = buildMap {
                    val origin = request.requestHeaders?.get("Origin")
                        ?: request.requestHeaders?.get("origin")
                    if (!origin.isNullOrBlank()) {
                        put("Access-Control-Allow-Origin", origin)
                        put("Access-Control-Allow-Credentials", "true")
                    } else {
                        put("Access-Control-Allow-Origin", "*")
                    }
                    put("Cache-Control", "max-age=3600")
                }
                return if (isJs) {
                    WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        200,
                        "OK",
                        headers,
                        ByteArrayInputStream("/* blocked */".toByteArray(StandardCharsets.UTF_8)),
                    )
                } else {
                    WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        200,
                        "OK",
                        headers,
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
                val url = uri.toString()
                if (scheme in ALLOWED_SCHEMES) {
                    uiLog("nav ${if (request.isRedirect) "redirect" else "load"} $url")
                    return false
                }
                uiLog("nav blocked non-http scheme=$scheme url=$url")
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                uiLog("onPageStarted (${if (isPopup) "popup" else "main"}) $url")
                if (!isPopup) {
                    cancelDelayedDomCheck()
                    binding.statusText.text = "Загрузка: ${url?.take(60)}…"
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                uiLog("onPageFinished (${if (isPopup) "popup" else "main"}) $url")
                CookieManager.getInstance().flush()
                if (isPopup) {
                    if (isAppSampleHost(url)) {
                        uiLog("popup returned to appsample → close & reload")
                        cancelPopupClose()
                        val runnable = Runnable {
                            popupCloseRunnable = null
                            if (isFinishing || isDestroyed) return@Runnable
                            closePopup()
                            if (!renderProcessDead) binding.webView.reload()
                        }
                        popupCloseRunnable = runnable
                        mainHandler.postDelayed(runnable, 600)
                    }
                    return
                }

                if (isAppSampleHost(url)) {
                    injectExportLibrary(webView)
                }
                binding.statusText.text = "Страница: ${url?.substringAfter("://")?.take(48)}"
                dumpDom(view, "finish")
                scheduleDelayedDomCheck(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                val reqUrl = request?.url?.toString().orEmpty()
                if (request?.isForMainFrame == true) {
                    uiLog("ERROR main ${error?.errorCode} ${error?.description} $reqUrl")
                    if (!isPopup) {
                        binding.statusText.text = getString(
                            R.string.status_error,
                            "${error?.errorCode} ${error?.description}",
                        )
                    }
                } else {
                    if (isBlockedAdHost(request?.url?.host)) {
                        suppressedErrorCount.incrementAndGet()
                    } else {
                        uiLog("ERROR res ${error?.errorCode} ${error?.description} $reqUrl")
                    }
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                val reqUrl = request?.url?.toString().orEmpty()
                if (request?.isForMainFrame == true) {
                    uiLog("HTTP main ${errorResponse?.statusCode} ${errorResponse?.reasonPhrase} $reqUrl")
                } else if (!isBlockedAdHost(request?.url?.host)) {
                    val code = errorResponse?.statusCode ?: 0
                    if (code >= 400) {
                        uiLog("HTTP res $code $reqUrl")
                    }
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?,
            ) {
                uiLog("SSL ERROR primary=${error?.primaryError} url=${error?.url}")
                handler?.cancel()
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?,
            ): Boolean {
                val crashed = detail?.didCrash() == true
                val priority = detail?.rendererPriorityAtExit()
                uiLog(
                    "RENDER_PROCESS_GONE (${if (view == popupWebView) "popup" else "main"}) " +
                        "crashed=$crashed priority=$priority",
                )
                if (view == popupWebView) {
                    closePopup()
                } else {
                    renderProcessDead = true
                    val reason = if (crashed) "crash" else "killed"
                    binding.statusText.text = getString(R.string.status_render_gone, reason)
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.status_render_gone, reason),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                return true
            }
        }
    }

    private fun dumpDom(view: WebView?, phase: String) {
        if (view == null || isFinishing || isDestroyed || renderProcessDead) return
        view.evaluateJavascript(
            """
            (function(){
              var b = document.body;
              var de = document.documentElement;
              var txtLen = b ? (b.innerText || '').trim().length : -1;
              var out = {
                title: document.title,
                ready: document.readyState,
                url: location.href,
                w: window.innerWidth,
                h: window.innerHeight,
                scrollH: de ? de.scrollHeight : -1,
                bodyLen: txtLen,
                childCount: b ? b.children.length : -1,
                canvas: document.querySelectorAll('canvas').length,
                img: document.querySelectorAll('img').length,
                hasLib: !!window.AppSampleExport
              };
              if (txtLen <= 0) {
                var raw = b ? (b.innerHTML || '') : (de ? (de.innerHTML || '') : '');
                out.html = raw.slice(0, 240);
              }
              return JSON.stringify(out);
            })();
            """.trimIndent(),
        ) { result ->
            uiLog("dom[$phase] $result")
        }
    }

    private fun scheduleDelayedDomCheck(view: WebView?) {
        cancelDelayedDomCheck()
        val runnable = Runnable {
            delayedDomCheckRunnable = null
            dumpDom(view, "2.5s")
        }
        delayedDomCheckRunnable = runnable
        mainHandler.postDelayed(runnable, 2500)
    }

    private fun cancelDelayedDomCheck() {
        delayedDomCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        delayedDomCheckRunnable = null
    }

    private fun cancelPopupClose() {
        popupCloseRunnable?.let { mainHandler.removeCallbacks(it) }
        popupCloseRunnable = null
    }

    private fun closePopup() {
        cancelPopupClose()
        popupWebView?.let { popup ->
            (popup.parent as? ViewGroup)?.removeView(popup)
            popup.destroy()
        }
        popupWebView = null
    }

    private fun injectExportLibrary(webView: WebView = binding.webView) {
        if (renderProcessDead) return
        val js = """
            (function(){
              var B = '$BRIDGE_NAME';
              function decode(b64) {
                var s = atob(b64);
                try {
                  var bytes = new Uint8Array(s.length);
                  for (var i = 0; i < s.length; i++) bytes[i] = s.charCodeAt(i);
                  return new TextDecoder('utf-8').decode(bytes);
                } catch (e) {
                  try { return decodeURIComponent(escape(s)); } catch (e2) { return s; }
                }
              }
              if (!window.AppSampleExport || window.AppSampleExport.VERSION !== '2.0.0') {
                try {
                  eval(decode('$exportScriptB64'));
                  if (window[B] && window[B].log) window[B].log('lib v2 injected ok');
                } catch (e) {
                  if (window[B] && window[B].log) window[B].log('eval error: ' + e);
                }
              }
              if (!window.AppSampleExport || window.__ASE_WIRED_V2) return;
              window.__ASE_WIRED_V2 = true;
              var orig = window.AppSampleExport.exportProgress.bind(window.AppSampleExport);
              window.AppSampleExport.exportProgress = async function(opts) {
                opts = opts || {};
                opts.download = false;
                opts.copy = false;
                opts.postMessage = true;
                var r = await orig(opts);
                try {
                  window[B].onProgressJson(JSON.stringify({
                    type: 'APPSAMPLE_PROGRESS',
                    format: r.format || opts.format || 'collected',
                    payload: r.payload,
                    sources: r.sources || [],
                    total: r.total || 0,
                    meta: r.meta || {}
                  }));
                } catch (e) {
                  window[B].log(String(e));
                }
                return r;
              };
              if (window[B] && window[B].log) window[B].log('bridge v2 wired');
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { uiLog("inject callback=$it") }
    }

    private fun runExport() {
        if (renderProcessDead) {
            Toast.makeText(this, getString(R.string.status_render_gone, "dead"), Toast.LENGTH_SHORT).show()
            return
        }
        binding.statusText.setText(R.string.status_exporting)
        binding.btnExport.isEnabled = false
        uiLog("runExport url=${binding.webView.url} mapCookieLen=${getMapCookieLength()}")
        injectExportLibrary()

        val js = """
            (async function(){
              var B = '$BRIDGE_NAME';
              try {
                if (!window.AppSampleExport) {
                  window[B].onProgressJson(JSON.stringify({
                    type:'APPSAMPLE_PROGRESS', payload:{}, total:0, sources:[],
                    meta:{error:'no_lib'}
                  }));
                  return;
                }
                var r = await window.AppSampleExport.exportProgress({
                  format: 'collected', download: false, copy: false, postMessage: true
                });
                if (!window.__ASE_WIRED_V2) {
                  window[B].onProgressJson(JSON.stringify({
                    type: 'APPSAMPLE_PROGRESS',
                    format: r.format || 'collected',
                    payload: r.payload || [],
                    sources: r.sources || [],
                    total: r.total || 0,
                    meta: r.meta || {}
                  }));
                }
              } catch (e) {
                window[B].onProgressJson(JSON.stringify({
                  type:'APPSAMPLE_PROGRESS', payload:{}, total:0, sources:[],
                  meta:{error: String(e)}
                }));
              }
            })();
        """.trimIndent()

        binding.webView.evaluateJavascript(js, null)
        exportTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val timeout = Runnable {
            exportTimeoutRunnable = null
            if (!isFinishing && !isDestroyed) binding.btnExport.isEnabled = true
        }
        exportTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, 15000)
    }

    private fun handleProgressJson(json: String) {
        exportTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        exportTimeoutRunnable = null
        binding.btnExport.isEnabled = true
        uiLog("progressJson len=${json.length}")
        try {
            val root = JSONObject(json)
            val format = root.optString("format", "collected")
            val total = root.optInt("total", 0)
            val meta = root.optJSONObject("meta")
            val error = meta?.optString("error").orEmpty()
            val sources = root.optJSONArray("sources")?.toString().orEmpty()
            val arrPayload = root.optJSONArray("payload")
            val objPayload = if (arrPayload == null) root.optJSONObject("payload") else null

            uiLog(
                "format=$format total=$total " +
                    "arr=${arrPayload?.length() ?: -1} obj=${objPayload?.length() ?: -1} " +
                    "withCoords=${meta?.optInt("withCoords", -1)} " +
                    "withoutCoords=${meta?.optInt("withoutCoords", -1)} " +
                    "catalog=${meta?.optInt("catalogSize", -1)} " +
                    "signedIn=${meta?.optBoolean("signedIn", false)} " +
                    "sources=$sources error=$error",
            )

            if (error.isNotBlank() && error != "null") {
                val humanError = when (error) {
                    "not_signed_in" -> "сначала войди в аккаунт Google"
                    "cloud_loading" -> "прогресс ещё загружается из облака, повтори через пару секунд"
                    "markers_loading" -> "каталог меток ещё загружается, подожди"
                    "no_app_store" -> "не найден стор AppSample (подожди загрузки карты)"
                    else -> error
                }
                binding.statusText.text = getString(R.string.status_error, humanError)
                if (!autoDiagnosedOnce) {
                    autoDiagnosedOnce = true
                    runDiagnose(source = "auto_error_$error")
                }
                return
            }

            if (arrPayload != null) {
                val count = arrPayload.length()
                if (count <= 0) {
                    binding.statusText.setText(R.string.status_empty)
                    binding.btnShare.isEnabled = false
                    if (!autoDiagnosedOnce) {
                        autoDiagnosedOnce = true
                        runDiagnose(source = "auto_empty")
                    }
                    return
                }
                val labelIds = HashSet<Int>()
                for (i in 0 until count) {
                    val item = arrPayload.optJSONObject(i) ?: continue
                    val lid = item.optInt("label_id", 0)
                    if (lid > 0) labelIds.add(lid)
                }
                val file = saveCollectedExport(arrPayload)
                lastExportFile = file
                binding.btnShare.isEnabled = true
                binding.statusText.text = getString(R.string.status_done, count, labelIds.size)
                if (isModuleMode) {
                    deliverResultToHost(file, count, labelIds.size)
                } else {
                    Toast.makeText(this, "Сохранено: ${file.name}", Toast.LENGTH_SHORT).show()
                }
                return
            }

            val payload = objPayload ?: JSONObject()
            var counted = total
            if (counted <= 0 && payload.length() > 0) {
                val keys = payload.keys()
                counted = 0
                while (keys.hasNext()) {
                    counted += payload.optJSONArray(keys.next())?.length() ?: 0
                }
            }

            if (counted <= 0 && payload.length() == 0) {
                binding.statusText.setText(R.string.status_empty)
                binding.btnShare.isEnabled = false
                if (!autoDiagnosedOnce) {
                    autoDiagnosedOnce = true
                    runDiagnose(source = "auto_empty")
                }
                return
            }

            val outBody = if (payload.length() > 0) payload.toString() else json
            val file = saveExport(outBody)
            lastExportFile = file
            binding.btnShare.isEnabled = true
            binding.statusText.text = getString(R.string.status_done, counted, payload.length())
            if (isModuleMode) {
                deliverResultToHost(file, counted, payload.length())
            } else {
                Toast.makeText(this, "Сохранено: ${file.name}", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "parse", e)
            uiLog("parse error ${e.message}")
            binding.statusText.text = getString(R.string.status_error, e.message ?: "parse")
        }
    }

    private fun saveCollectedExport(array: JSONArray): File {
        val dir = File(filesDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "appsample-collected-$stamp.json")
        val pretty = array.toString(2)
        file.writeText(pretty, StandardCharsets.UTF_8)
        File(dir, "appsample-collected.json").writeText(pretty, StandardCharsets.UTF_8)
        uiLog("saved ${file.absolutePath} bytes=${file.length()} count=${array.length()}")
        return file
    }

    private fun saveExport(jsonBody: String): File {
        val dir = File(filesDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "progress_by_type_$stamp.json")
        val pretty = try {
            JSONObject(jsonBody).toString(2)
        } catch (_: Exception) {
            jsonBody
        }
        file.writeText(pretty, StandardCharsets.UTF_8)
        File(dir, "progress_by_type.json").writeText(pretty, StandardCharsets.UTF_8)
        uiLog("saved ${file.absolutePath} bytes=${file.length()}")
        return file
    }

    private fun deliverResultToHost(file: File, markerCount: Int, labelCount: Int) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val resultIntent = Intent().apply {
            setDataAndType(uri, "application/json")
            clipData = ClipData.newRawUri("appsample-collected", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(LuxinModuleContract.EXTRA_PROTOCOL_VERSION, LuxinModuleContract.PROTOCOL_VERSION)
            putExtra(LuxinModuleContract.EXTRA_MARKER_COUNT, markerCount)
            putExtra(LuxinModuleContract.EXTRA_LABEL_COUNT, labelCount)
            putExtra(LuxinModuleContract.EXTRA_SOURCE_FORMAT, LuxinModuleContract.FORMAT_APPSAMPLE_COLLECTED)
        }
        uiLog("deliverResultToHost count=$markerCount labels=$labelCount uri=$uri")
        setResult(RESULT_OK, resultIntent)
        finish()
    }

    private fun shareLastExport() {
        val file = lastExportFile ?: return
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                getString(R.string.btn_share),
            ),
        )
    }

    private fun buildDiagnosticReport(): String {
        val sb = StringBuilder()
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val pkgInfo = try {
            packageManager.getPackageInfo(packageName, 0)
        } catch (_: Exception) {
            null
        }
        val versionCode = pkgInfo?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode
            else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        val wvPkg = WebView.getCurrentWebViewPackage()
        val cookieLen = getMapCookieLength()
        val currentUrl = if (renderProcessDead) "<render_process_dead>" else redactSensitive(binding.webView.url.orEmpty())
        val currentTitle = if (renderProcessDead) "" else binding.webView.title
        val totalBlocked = blockedByHost.values.sumOf { it.get() }

        sb.appendLine("=== AppSample Export Diagnostic Log ===")
        sb.appendLine("Generated: $now")
        sb.appendLine("App: $packageName ${pkgInfo?.versionName ?: "?"} ($versionCode)")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("WebView: ${wvPkg?.packageName ?: "unknown"} ${wvPkg?.versionName ?: "?"}")
        sb.appendLine("UA: $resolvedUserAgent")
        sb.appendLine("Current URL: $currentUrl")
        sb.appendLine("Current Title: $currentTitle")
        sb.appendLine("Popup open: ${popupWebView != null}")
        sb.appendLine("Render dead: $renderProcessDead")
        sb.appendLine("Map cookie present: ${cookieLen > 0} (len=$cookieLen)")
        sb.appendLine("Blocked ad requests: $totalBlocked")
        if (blockedByHost.isNotEmpty()) {
            blockedByHost.entries
                .sortedByDescending { it.value.get() }
                .forEach { (host, count) ->
                    sb.appendLine("  - $host: ${count.get()}")
                }
        }
        sb.appendLine("Suppressed ad console msgs: ${suppressedConsoleCount.get()}")
        sb.appendLine("Suppressed ad res errors: ${suppressedErrorCount.get()}")
        sb.appendLine()
        sb.appendLine("--- Events ---")
        synchronized(logLock) {
            for (line in fullLogLines) {
                sb.appendLine(line)
            }
        }
        return sb.toString()
    }

    private fun exportLog() {
        try {
            val report = buildDiagnosticReport()
            val dir = File(filesDir, "logs").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "appsample_log_$stamp.txt")
            file.writeText(report, StandardCharsets.UTF_8)
            File(dir, "latest.log").writeText(report, StandardCharsets.UTF_8)

            Toast.makeText(this, getString(R.string.log_exported, file.name), Toast.LENGTH_SHORT).show()
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "AppSample Export log ($stamp)")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    getString(R.string.btn_export_log),
                ),
            )
        } catch (e: Exception) {
            Log.e(TAG, "exportLog", e)
            uiLog("exportLog error: ${e.message}")
            Toast.makeText(this, "Ошибка экспорта лога: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun copyLog() {
        val report = buildDiagnosticReport()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("AppSample Export Log", report))
        Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show()
    }

    private fun clearLogs() {
        synchronized(logLock) {
            uiLogLines.clear()
            fullLogLines.clear()
        }
        blockedByHost.clear()
        suppressedConsoleCount.set(0)
        suppressedErrorCount.set(0)
        binding.logText.setText(R.string.log_placeholder)
    }

    private fun runDiagnose(source: String) {
        if (renderProcessDead) {
            Toast.makeText(this, getString(R.string.status_render_gone, "dead"), Toast.LENGTH_SHORT).show()
            return
        }
        uiLog("runDiagnose source=$source url=${binding.webView.url} mapCookieLen=${getMapCookieLength()}")
        injectExportLibrary()

        val js = """
            (async function(){
              var B = '$BRIDGE_NAME';
              try {
                if (!window.AppSampleExport || typeof window.AppSampleExport.diagnose !== 'function') {
                  window[B].log('DIAG error: diagnose unavailable');
                  return;
                }
                var d = await window.AppSampleExport.diagnose();
                window[B].log('DIAG ' + JSON.stringify(d));
              } catch (e) {
                window[B].log('DIAG error: ' + String(e));
              }
            })();
        """.trimIndent()

        binding.webView.evaluateJavascript(js, null)
    }

    private fun getMapCookieLength(): Int {
        return try {
            CookieManager.getInstance().getCookie(MAP_URL)?.length ?: 0
        } catch (_: Exception) {
            -1
        }
    }

    private fun redactSensitive(input: String): String {
        return SENSITIVE_PARAM_REGEX.replace(input) { match ->
            match.groupValues[1] + "***"
        }
    }

    private fun reloadMap() {
        if (renderProcessDead) {
            recreate()
            return
        }
        closePopup()
        cancelDelayedDomCheck()
        autoDiagnosedOnce = false
        binding.statusText.setText(R.string.status_loading)
        binding.btnShare.isEnabled = false
        uiLog("reload $MAP_URL")
        binding.webView.loadUrl(MAP_URL)
    }

    private fun uiLog(msg: String) {
        val safeMsg = redactSensitive(msg)
        val logcatMsg = if (safeMsg.length > 3000) safeMsg.take(3000) + "…(truncated)" else safeMsg
        Log.i(TAG, logcatMsg)
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val fullLine = "$ts $safeMsg"
        val uiLine = if (fullLine.length > MAX_UI_LINE_LEN) {
            fullLine.take(MAX_UI_LINE_LEN) + "… [полный текст в экспорте]"
        } else {
            fullLine
        }
        synchronized(logLock) {
            if (fullLogLines.size >= MAX_FULL_LOG_LINES) fullLogLines.removeFirst()
            fullLogLines.addLast(fullLine)
            if (uiLogLines.size >= MAX_UI_LOG_LINES) uiLogLines.removeFirst()
            uiLogLines.addLast(uiLine)
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val text = synchronized(logLock) { uiLogLines.joinToString("\n") }
            binding.logText.text = text
            binding.logScroll.post { binding.logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun isAppSampleHost(url: String?): Boolean {
        val host = url?.let { Uri.parse(it).host }?.lowercase(Locale.ROOT) ?: return false
        return host == "appsample.com" || host.endsWith(".appsample.com")
    }

    private fun isBlockedAdHost(host: String?): Boolean {
        val h = host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return BLOCKED_AD_DOMAINS.any { h == it || h.endsWith(".$it") }
    }

    private fun isNoisyConsoleMessage(msg: ConsoleMessage): Boolean {
        val srcHost = msg.sourceId()?.let { Uri.parse(it).host }
        if (isBlockedAdHost(srcHost)) return true
        val text = msg.message()?.lowercase(Locale.ROOT).orEmpty()
        return AD_NOISE_SUBSTRINGS.any { text.contains(it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            popupWebView != null -> closePopup()
            !renderProcessDead && binding.webView.canGoBack() -> binding.webView.goBack()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        closePopup()
        if (!renderProcessDead) {
            binding.webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AppSampleExport"
        private const val MAP_URL = "https://genshin-impact-map.appsample.com/"
        private const val ASSET_JS = "appsample-export.js"
        private const val BRIDGE_NAME = "AppSampleAndroid"
        private const val MAX_UI_LOG_LINES = 120
        private const val MAX_UI_LINE_LEN = 500
        private const val MAX_FULL_LOG_LINES = 5000

        private val SENSITIVE_PARAM_REGEX = Regex(
            """((?:[?&#]|%26)(?:code|state|sidt|rapt|rart|apiKey|apikey|key|part|dsh|as|gsessionid|SID|token|id_token|access_token|refresh_token|auth|sig|signature|client_id)(?:=|%3D))(?:(?!%26)[^&#\s"'])+""",
            RegexOption.IGNORE_CASE,
        )

        private const val FALLBACK_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val ALLOWED_SCHEMES = setOf("http", "https", "about", "data", "blob", "javascript")

        private val BLOCKED_AD_DOMAINS = setOf(
            "nitropay.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "googletagservices.com",
            "adservice.google.com",
            "crwdcntrl.net",
            "ad.gt",
            "id5-sync.com",
            "criteo.com",
            "criteo.net",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "adnxs.com",
            "amazon-adsystem.com",
            "lijit.com",
            "bidswitch.net",
            "scorecardresearch.com",
            "quantserve.com",
            "rlcdn.com",
            "tapad.com",
            "demdex.net",
            "bluekai.com",
            "agkn.com",
            "pippio.com",
            "liadm.com",
            "3lift.com",
            "indexww.com",
            "sharethrough.com",
            "smartadserver.com",
            "yieldmo.com",
            "teads.tv",
            "adsrvr.org",
            "dotomi.com",
            "media.net",
            "33across.com",
            "taboola.com",
            "outbrain.com",
            "prebid.org",
            "prebid.cloud",
            "moatads.com",
            "adsafeprotected.com",
            "doubleverify.com",
            "confiant-integrations.net",
            "trustx.org",
            "sonobi.com",
            "kargo.com",
            "gumgum.com",
            "undertone.com",
            "richaudience.com",
            "improvedigital.com",
            "smilewanted.com",
            "sovrn.com",
            "districtm.io",
            "yieldlab.net",
            "adform.net",
            "smartclip.net",
            "stickyadstv.com",
            "tremorhub.com",
            "spotxchange.com",
            "smaato.net",
            "inmobi.com",
            "hotjar.com",
            "clarity.ms",
        )

        private val AD_NOISE_SUBSTRINGS = listOf(
            "nitroads",
            "nitropay.com",
            "id5-sync.com",
            "hadron.ad.gt",
            "a.ad.gt",
            "crwdcntrl.net",
            "lotame",
            "doubleclick.net",
            "googlesyndication.com",
            "gpt-message",
            "pubadsservice",
            "fun-hooks",
            "prebid",
        )
    }
}
