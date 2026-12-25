package com.fgm.downloaderng

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

class BrowserActivity : ComponentActivity() {
    companion object {
        const val EXTRA_STREAM = "selected_stream"
        const val EXTRA_DECLARED_PAGE = "declared_page"
        @Volatile internal var pageFixtureForTest: ((String) -> WebResourceResponse?)? = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requested = intent.getStringExtra("url").orEmpty()
        val startingUrl = if (DownloadPolicy.https(requested) != null) requested else "https://www.google.com"
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var address by remember { mutableStateOf(startingUrl) }
                var detected by remember { mutableStateOf<List<WebMediaOffer>>(emptyList()) }
                var webRef by remember { mutableStateOf<WebView?>(null) }
                var pageGeneration by remember { mutableIntStateOf(0) }
                var pageStatus by remember { mutableStateOf("Caricamento…") }

                BackHandler(webRef?.canGoBack() == true) { webRef?.goBack() }

                Scaffold(topBar = {
                    TopAppBar(title = { Text("Browser · Download offerti") })
                }) { inner ->
                    Column(Modifier.fillMaxSize().padding(inner)) {
                        Row(Modifier.fillMaxWidth().padding(8.dp)) {
                            OutlinedTextField(
                                value = address, onValueChange = { address = it },
                                modifier = Modifier.weight(1f), singleLine = true,
                                label = { Text("Indirizzo") }
                            )
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = {
                                DownloadPolicy.https(address.trim())?.let { webRef?.loadUrl(it.toString()) }
                            }) { Text("Vai") }
                            TextButton(onClick = { finish() }) { Text("Chiudi") }
                        }
                        Text(pageStatus, modifier = Modifier.padding(horizontal = 12.dp))
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    webRef = this
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.mediaPlaybackRequiresUserGesture = true
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    webChromeClient = WebChromeClient()
                                    setDownloadListener { url, _, disposition, mime, _ ->
                                        WebMediaPolicy.attachment(url, disposition, mime)?.let { offer ->
                                            // The user still chooses the offered file. Do not fetch it here.
                                            if (detected.none { it.url == offer.url }) detected = (detected + offer).takeLast(40)
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                            val url = request?.url?.toString() ?: return null
                                            if (DownloadPolicy.https(url)?.host != "fixture.invalid") return null
                                            return pageFixtureForTest?.invoke(url)
                                        }
                                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                            detected = emptyList()
                                            pageGeneration++
                                            pageStatus = "Caricamento…"
                                        }
                                        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                                            if (request?.isForMainFrame == true) pageStatus = "Errore pagina: ${error?.description}"
                                        }
                                        override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                                            if (request?.isForMainFrame == true) pageStatus = "Errore HTTP ${errorResponse?.statusCode}"
                                        }
                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            val web = view ?: return
                                            if (!url.isNullOrBlank() && web.url == url) {
                                                val success = pageStatus == "Caricamento…"
                                                address = url
                                                CookieManager.getInstance().flush()
                                                if (!success) return
                                                if (DownloadPolicy.https(url) == null) {
                                                    pageStatus = "Pagina caricata"
                                                    return
                                                }
                                                pageStatus = "Ricerca file offerti…"
                                                val generation = pageGeneration
                                                // Only explicit links offered for download or declared enclosures.
                                                // Never read player blobs, media traffic, cookies or page credentials.
                                                val script = """
                                                    JSON.stringify(Array.from(document.querySelectorAll('a[download][href],link[rel~=enclosure][href]'))
                                                        .slice(0,40).map(e => ({url:e.href,type:e.type||''})))
                                                """.trimIndent()
                                                web.evaluateJavascript(script) { result ->
                                                    if (generation != pageGeneration || web.url != url) return@evaluateJavascript
                                                    pageStatus = "Pagina caricata"
                                                    val entries = runCatching {
                                                        val value = org.json.JSONTokener(result).nextValue() as? String
                                                        org.json.JSONArray(value ?: "[]")
                                                    }.getOrNull() ?: return@evaluateJavascript
                                                    for (index in 0 until minOf(entries.length(), 40)) {
                                                        val item = entries.optJSONObject(index) ?: continue
                                                        val offer = WebMediaPolicy.declared(url, item.optString("url"), item.optString("type"))
                                                            ?: continue
                                                        if (detected.none { it.url == offer.url })
                                                            detected = (detected + offer).takeLast(40)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    loadUrl(startingUrl)
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        Text(
                            "File offerti dal sito: ${detected.size} · Seleziona un file autorizzato",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                            items(detected.size) { index ->
                                val stream = detected[index]
                                TextButton(
                                    onClick = {
                                        setResult(Activity.RESULT_OK,
                                            Intent().putExtra(EXTRA_STREAM, stream.url)
                                                .putExtra(EXTRA_DECLARED_PAGE, stream.declaredByPage))
                                        finish()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("File ${index + 1} · ${WebMediaPolicy.pathKind(stream.url)?.ext?.uppercase().orEmpty()} · ${DownloadPolicy.https(stream.url)?.host.orEmpty()}", maxLines = 2)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        super.onDestroy()
    }
}
