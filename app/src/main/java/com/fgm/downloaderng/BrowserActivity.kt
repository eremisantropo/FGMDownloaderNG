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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

class BrowserActivity : ComponentActivity() {
    companion object { const val EXTRA_STREAM = "selected_stream" }

    @SuppressLint("SetJavaScriptEnabled")
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requested = intent.getStringExtra("url").orEmpty()
        val startingUrl = if (requested.startsWith("https://")) requested else "https://www.google.com"
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var address by remember { mutableStateOf(startingUrl) }
                var detected by remember { mutableStateOf<List<String>>(emptyList()) }
                var webRef by remember { mutableStateOf<WebView?>(null) }
                var pageStatus by remember { mutableStateOf("Caricamento…") }

                BackHandler(webRef?.canGoBack() == true) { webRef?.goBack() }

                Scaffold(topBar = {
                    TopAppBar(title = { Text("Browser · Cattura flussi") })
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
                                if (address.startsWith("https://")) webRef?.loadUrl(address)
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
                                    webChromeClient = WebChromeClient()
                                    webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                            pageStatus = "Caricamento…"
                                        }
                                        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                                            if (request?.isForMainFrame == true) pageStatus = "Errore pagina: ${error?.description}"
                                        }
                                        override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                                            if (request?.isForMainFrame == true) pageStatus = "Errore HTTP ${errorResponse?.statusCode}"
                                        }
                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            if (!url.isNullOrBlank()) {
                                                if (pageStatus == "Caricamento…") pageStatus = "Pagina caricata"
                                                address = url
                                                CookieManager.getInstance().flush()
                                            }
                                        }
                                        override fun shouldInterceptRequest(
                                            view: WebView?, request: WebResourceRequest?
                                        ): WebResourceResponse? {
                                            val item = request?.url?.toString().orEmpty()
                                            if (item.startsWith("https://") &&
                                                Regex("""\.(m3u8|mp4)(?:[?#]|$)""",
                                                    RegexOption.IGNORE_CASE).containsMatchIn(item)) {
                                                post {
                                                    if (item !in detected) {
                                                        detected = (detected + item).takeLast(40)
                                                    }
                                                }
                                            }
                                            return null
                                        }
                                    }
                                    loadUrl(startingUrl)
                                }
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        Text(
                            "Flussi rilevati: ${detected.size} · Tocca per scegliere",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                            items(detected) { stream ->
                                TextButton(
                                    onClick = {
                                        setResult(Activity.RESULT_OK,
                                            Intent().putExtra(EXTRA_STREAM, stream))
                                        finish()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stream, maxLines = 2)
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
