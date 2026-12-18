package com.appsample.export

import android.webkit.JavascriptInterface

/**
 * Bridge: page JS -> Kotlin.
 * Message format from appsample-export.js:
 *   { type: "APPSAMPLE_PROGRESS", payload, sources, total, meta }
 */
class JsBridge(
    private val onProgress: (json: String) -> Unit,
    private val onLog: (msg: String) -> Unit = {},
) {
    @JavascriptInterface
    fun onProgressJson(json: String) {
        onProgress(json)
    }

    @JavascriptInterface
    fun log(msg: String) {
        onLog(msg)
    }
}
