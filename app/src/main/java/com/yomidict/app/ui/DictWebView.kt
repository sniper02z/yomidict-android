package com.yomidict.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.net.URLDecoder

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DictWebView(
    html: String,
    modifier: Modifier = Modifier,
    onQueryClick: (String) -> Unit,
    onKanjiClick: (String) -> Unit
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.builtInZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val url = request?.url?.toString() ?: return false
                        return handleUrl(url, onQueryClick, onKanjiClick)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        if (url == null) return false
                        return handleUrl(url, onQueryClick, onKanjiClick)
                    }
                }
            }
        },
        update = { webView ->
            if (webView.tag != html) {
                webView.tag = html
                webView.loadDataWithBaseURL("https://yomidict.local/", html, "text/html", "UTF-8", null)
            }
        }
    )
}

private fun handleUrl(
    url: String,
    onQueryClick: (String) -> Unit,
    onKanjiClick: (String) -> Unit
): Boolean {
    if (url.startsWith("yomidict://kanji/")) {
        val ch = URLDecoder.decode(url.removePrefix("yomidict://kanji/"), "UTF-8")
        onKanjiClick(ch)
        return true
    }
    val qIdx = url.indexOf("?query=")
    if (qIdx >= 0) {
        val raw = url.substring(qIdx + 7).substringBefore('&')
        val q = URLDecoder.decode(raw, "UTF-8")
        if (q.isNotEmpty()) {
            onQueryClick(q)
        }
        return true
    }
    return false
}
