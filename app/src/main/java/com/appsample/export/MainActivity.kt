package com.appsample.export

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val raw = assets.open(ASSET_JS).readBytes()
        exportScriptB64 = Base64.encodeToString(raw, Base64.NO_WRAP)

        setupWebView()
        binding.btnExport.setOnClickListener { runExport() }
        binding.btnReload.setOnClickListener { reloadMap() }
        binding.btnShare.setOnClickListener { shareLastExport() }

        binding.statusText.setText(R.string.status_loading)
        binding.webView.loadUrl(MAP_URL)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(binding.webView, true)
        }

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        binding.webView.addJavascriptInterface(
            JsBridge(
                onProgress = { json -> runOnUiThread { handleProgressJson(json) } },
                onLog = { msg -> Log.d(TAG, msg) },
            ),
            BRIDGE_NAME,
        )

        binding.webView.webChromeClient = WebChromeClient()
        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectExportLibrary()
                if (binding.statusText.text == getString(R.string.status_loading)) {
                    binding.statusText.setText(R.string.status_idle)
                }
            }
        }
    }

    /**
     * Inject appsample-export.js via base64 (avoids quote/escaping issues),
     * then wrap exportProgress to call the Android bridge.
     */
    private fun injectExportLibrary() {
        val js = """
            (function(){
              var B = '$BRIDGE_NAME';
              function decode(b64) {
                var s = atob(b64);
                try {
                  return decodeURIComponent(escape(s));
                } catch (e) {
                  return s;
                }
              }
              if (!window.AppSampleExport) {
                try {
                  eval(decode('$exportScriptB64'));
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
                  var msg = JSON.stringify({
                    type: 'APPSAMPLE_PROGRESS',
                    payload: r.payload,
                    sources: r.sources || [],
                    total: r.total || 0,
                    meta: r.meta || {}
                  });
                  window[B].onProgressJson(msg);
                } catch (e) {
                  window[B].log(String(e));
                }
                return r;
              };
            })();
        """.trimIndent()
            .replace("\$BRIDGE_NAME", BRIDGE_NAME)
            .replace("\$exportScriptB64", exportScriptB64)

        binding.webView.evaluateJavascript(js, null)
    }

    private fun runExport() {
        binding.statusText.setText(R.string.status_exporting)
        binding.btnExport.isEnabled = false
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
                  format: 'by_type',
                  download: false,
                  copy: false,
                  postMessage: true
                });
                // If wire already sent, this is a safe second notify for empty results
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
        try {
            val root = JSONObject(json)
            val total = root.optInt("total", 0)
            val payload = root.optJSONObject("payload") ?: JSONObject()
            val error = root.optJSONObject("meta")?.optString("error").orEmpty()

            if (error.isNotBlank() && error != "null") {
                binding.statusText.text = getString(R.string.status_error, error)
                return
            }

            // Count ids if total missing
            var counted = total
            if (counted <= 0 && payload.length() > 0) {
                val keys = payload.keys()
                counted = 0
                while (keys.hasNext()) {
                    val k = keys.next()
                    counted += payload.optJSONArray(k)?.length() ?: 0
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
        return file
    }

    private fun shareLastExport() {
        val file = lastExportFile ?: return
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "AppSample progress_by_type.json")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.btn_share)))
    }

    private fun reloadMap() {
        binding.statusText.setText(R.string.status_loading)
        binding.btnShare.isEnabled = false
        binding.webView.loadUrl(MAP_URL)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.webView.canGoBack()) binding.webView.goBack()
        else super.onBackPressed()
    }

    companion object {
        private const val TAG = "AppSampleExport"
        private const val MAP_URL = "https://genshin-impact-map.appsample.com/"
        private const val ASSET_JS = "appsample-export.js"
        private const val BRIDGE_NAME = "AppSampleAndroid"
    }
}
