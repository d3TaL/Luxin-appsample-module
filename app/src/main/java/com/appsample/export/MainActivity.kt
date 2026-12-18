package com.appsample.export

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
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
import com.appsample.export.databinding.ActivityMainBinding
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var lastExportFile: File? = null
    private var exportScriptB64: String = ""
    private val logLines = ArrayDeque<String>(MAX_LOG_LINES)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var popupWebView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WebView.setWebContentsDebuggingEnabled(true)

        val raw = assets.open(ASSET_JS).readBytes()
        exportScriptB64 = Base64.encodeToString(raw, Base64.NO_WRAP)
        uiLog("asset js bytes=${raw.size} b64=${exportScriptB64.length}")

        setupWebView(binding.webView, isPopup = false)
        binding.btnExport.setOnClickListener { runExport() }
        binding.btnReload.setOnClickListener { reloadMap() }
        binding.btnShare.setOnClickListener { shareLastExport() }
        binding.btnClearLog.setOnClickListener {
            logLines.clear()
            binding.logText.text = ""
        }

        binding.statusText.setText(R.string.status_loading)
        uiLog("loadUrl $MAP_URL")
        binding.webView.loadUrl(MAP_URL)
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
            // Google OAuth often rejects default WebView UA → white / blocked page
            userAgentString = CHROME_UA
            uiLog("UA set (${if (isPopup) "popup" else "main"}): ${userAgentString.take(80)}…")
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
                val line = "console.${consoleMessage.messageLevel().name} ${consoleMessage.sourceId()}:${consoleMessage.lineNumber()} ${consoleMessage.message()}"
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
                val popup = WebView(this@MainActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
                popupWebView = popup
                setupWebView(popup, isPopup = true)
                // Overlay popup on top of main webview area
                (binding.webView.parent as? ViewGroup)?.addView(popup)

                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = popup
                resultMsg?.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                uiLog("onCloseWindow")
                closePopup()
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                uiLog("nav ${if (request?.isRedirect == true) "redirect" else "load"} $url")
                // Keep Google / AppSample inside WebView
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                uiLog("onPageStarted $url")
                if (!isPopup) binding.statusText.text = "Загрузка: ${url?.take(60)}…"
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                uiLog("onPageFinished $url")
                CookieManager.getInstance().flush()
                if (isPopup) {
                    // If popup landed back on appsample, close and refresh main
                    if (url?.contains("appsample.com") == true && url.contains("accounts.google.com") != true) {
                        uiLog("popup returned to appsample → close")
                        mainHandler.postDelayed({
                            closePopup()
                            binding.webView.reload()
                        }, 400)
                    }
                    return
                }
                injectExportLibrary(webView)
                binding.statusText.text = "Страница: ${url?.substringAfter("://")?.take(48)}"
                // Diagnose blank page: body size / title
                view?.evaluateJavascript(
                    """
                    (function(){
                      var b = document.body;
                      return JSON.stringify({
                        title: document.title,
                        ready: document.readyState,
                        bodyLen: b ? (b.innerText||'').length : -1,
                        childCount: b ? b.children.length : -1,
                        url: location.href
                      });
                    })();
                    """.trimIndent(),
                ) { result ->
                    uiLog("dom $result")
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    uiLog("ERROR main ${error?.errorCode} ${error?.description} ${request.url}")
                    binding.statusText.text = getString(
                        R.string.status_error,
                        "${error?.errorCode} ${error?.description}",
                    )
                } else {
                    uiLog("ERROR res ${error?.errorCode} ${request?.url}")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                if (request?.isForMainFrame == true) {
                    uiLog("HTTP ${errorResponse?.statusCode} ${request.url}")
                }
            }
        }
    }

    private fun closePopup() {
        popupWebView?.let { popup ->
            (popup.parent as? ViewGroup)?.removeView(popup)
            popup.destroy()
        }
        popupWebView = null
    }

    private fun injectExportLibrary(webView: WebView = binding.webView) {
        val js = """
            (function(){
              var B = '$BRIDGE_NAME';
              function decode(b64) {
                var s = atob(b64);
                try { return decodeURIComponent(escape(s)); } catch (e) { return s; }
              }
              if (!window.AppSampleExport) {
                try {
                  eval(decode('$exportScriptB64'));
                  if (window[B] && window[B].log) window[B].log('lib injected ok');
                } catch (e) {
                  if (window[B] && window[B].log) window[B].log('eval: ' + e);
                }
              }
              if (!window.AppSampleExport || window.__ASE_WIRED) return;
              window.__ASE_WIRED = true;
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
              if (window[B] && window[B].log) window[B].log('bridge wired');
            })();
        """.trimIndent()
            .replace("\$BRIDGE_NAME", BRIDGE_NAME)
            .replace("\$exportScriptB64", exportScriptB64)

        webView.evaluateJavascript(js) { uiLog("inject callback=$it") }
    }

    private fun runExport() {
        binding.statusText.setText(R.string.status_exporting)
        binding.btnExport.isEnabled = false
        uiLog("runExport")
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
                  format: 'by_type', download: false, copy: false, postMessage: true
                });
                window[B].onProgressJson(JSON.stringify({
                  type: 'APPSAMPLE_PROGRESS',
                  payload: r.payload || {},
                  sources: r.sources || [],
                  total: r.total || 0,
                  meta: r.meta || {}
                }));
              } catch (e) {
                window[B].onProgressJson(JSON.stringify({
                  type:'APPSAMPLE_PROGRESS', payload:{}, total:0, sources:[],
                  meta:{error: String(e)}
                }));
              }
            })();
        """.trimIndent().replace("\$BRIDGE_NAME", BRIDGE_NAME)

        binding.webView.evaluateJavascript(js, null)
        binding.btnExport.postDelayed({ binding.btnExport.isEnabled = true }, 10000)
    }

    private fun handleProgressJson(json: String) {
        binding.btnExport.isEnabled = true
        uiLog("progressJson len=${json.length}")
        try {
            val root = JSONObject(json)
            val total = root.optInt("total", 0)
            val payload = root.optJSONObject("payload") ?: JSONObject()
            val error = root.optJSONObject("meta")?.optString("error").orEmpty()
            val sources = root.optJSONArray("sources")?.toString().orEmpty()
            uiLog("total=$total types=${payload.length()} sources=$sources error=$error")

            if (error.isNotBlank() && error != "null") {
                binding.statusText.text = getString(R.string.status_error, error)
                return
            }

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
                return
            }

            val outBody = if (payload.length() > 0) payload.toString() else json
            val file = saveExport(outBody)
            lastExportFile = file
            binding.btnShare.isEnabled = true
            binding.statusText.text = getString(R.string.status_done, counted, payload.length())
            Toast.makeText(this, "Сохранено: ${file.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "parse", e)
            uiLog("parse error ${e.message}")
            binding.statusText.text = getString(R.string.status_error, e.message ?: "parse")
        }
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

    private fun shareLastExport() {
        val file = lastExportFile ?: return
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "AppSample progress_by_type.json")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                getString(R.string.btn_share),
            ),
        )
    }

    private fun reloadMap() {
        closePopup()
        binding.statusText.setText(R.string.status_loading)
        binding.btnShare.isEnabled = false
        uiLog("reload $MAP_URL")
        binding.webView.loadUrl(MAP_URL)
    }

    private fun uiLog(msg: String) {
        Log.i(TAG, msg)
        val line = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + " " + msg
        runOnUiThread {
            if (logLines.size >= MAX_LOG_LINES) logLines.removeFirst()
            logLines.addLast(line)
            binding.logText.text = logLines.joinToString("\n")
            binding.logScroll.post { binding.logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            popupWebView != null -> closePopup()
            binding.webView.canGoBack() -> binding.webView.goBack()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        closePopup()
        binding.webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AppSampleExport"
        private const val MAP_URL = "https://genshin-impact-map.appsample.com/"
        private const val ASSET_JS = "appsample-export.js"
        private const val BRIDGE_NAME = "AppSampleAndroid"
        private const val MAX_LOG_LINES = 80

        /** Desktop Chrome UA — reduces Google "disallowed_useragent" / blank after login */
        private const val CHROME_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
